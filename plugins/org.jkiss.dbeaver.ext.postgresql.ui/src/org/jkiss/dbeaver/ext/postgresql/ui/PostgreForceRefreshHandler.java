/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp and others
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jkiss.dbeaver.ext.postgresql.ui;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.handlers.HandlerUtil;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedure;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSchema;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTableBase;
import org.jkiss.dbeaver.model.DBPRefreshableObject;
import org.jkiss.dbeaver.model.navigator.DBNEvent;
import org.jkiss.dbeaver.model.navigator.DBNModel;
import org.jkiss.dbeaver.model.navigator.DBNDatabaseNode;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.IRefreshablePart;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.editors.IDatabaseEditorInput;
import org.jkiss.dbeaver.ui.navigator.NavigatorUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * "Force full refresh" handler for PostgreSQL objects (Ctrl+Shift+F5 and navigator/editor context menu).
 * <p>
 * Force-invalidates the cached metadata of the selected object (ACL/relacl, DDL source, columns, constraints,
 * indexes, triggers, rules, policies) and of the owning schema, re-reads it from the database without
 * reconnecting and refreshes navigator nodes and open entity editors immediately.
 */
public class PostgreForceRefreshHandler extends AbstractHandler {

    private static final Log log = Log.getLog(PostgreForceRefreshHandler.class);

    @Override
    public Object execute(@NotNull ExecutionEvent event) throws ExecutionException {
        List<DBSObject> targets = collectTargets(event);
        if (targets.isEmpty()) {
            return null;
        }
        boolean[] nodeRefreshed = new boolean[targets.size()];
        List<String> errors = new ArrayList<>();
        try {
            UIUtils.runWithDialog(monitor -> {
                for (int i = 0; i < targets.size(); i++) {
                    if (monitor.isCanceled()) {
                        break;
                    }
                    DBSObject target = targets.get(i);
                    try {
                        monitor.subTask("Reloading '" + target.getName() + "' metadata");
                        nodeRefreshed[i] = forceRefresh(monitor, target);
                    } catch (DBException | RuntimeException e) {
                        log.error("Error force refreshing object '" + target.getName() + "'", e);
                        errors.add(target.getName() + ": " + e.getMessage());
                    }
                    monitor.worked(1);
                }
                return true;
            });
        } catch (DBException e) {
            DBWorkbench.getPlatformUI().showError("강제 완전 새로 고침", "객체 메타데이터를 다시 읽는 중 오류가 발생했습니다.", e);
            return null;
        }
        refreshOpenEditors(targets, nodeRefreshed);
        if (!errors.isEmpty()) {
            DBWorkbench.getPlatformUI().showMessageBox(
                "강제 완전 새로 고침",
                "일부 객체를 새로 고치지 못했습니다.\n" + String.join("\n", errors),
                true);
        }
        return null;
    }

    @NotNull
    private static List<DBSObject> collectTargets(@NotNull ExecutionEvent event) {
        List<DBSObject> targets = new ArrayList<>();
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (selection != null && !selection.isEmpty()) {
            for (DBSObject object : NavigatorUtils.getSelectedObjects(selection)) {
                addTarget(targets, normalizeTarget(object));
            }
        }
        if (targets.isEmpty()) {
            IEditorPart activeEditor = HandlerUtil.getActiveEditor(event);
            if (activeEditor != null) {
                DBSObject editorObject = getEditorObject(activeEditor);
                addTarget(targets, normalizeTarget(editorObject));
            }
        }
        return targets;
    }

    private static void addTarget(@NotNull List<DBSObject> targets, @Nullable DBSObject object) {
        if (object == null) {
            return;
        }
        for (DBSObject target : targets) {
            if (target == object) {
                return;
            }
        }
        targets.add(object);
    }

    @Nullable
    private static DBSObject normalizeTarget(@Nullable DBSObject object) {
        DBSObject current = object;
        while (current != null) {
            if (current instanceof PostgreDatabase
                || current instanceof PostgreSchema
                || current instanceof PostgreTableBase
                || current instanceof PostgreProcedure) {
                return current;
            }
            current = current.getParentObject();
        }
        return null;
    }

    @Nullable
    private static DBSObject getEditorObject(@NotNull IEditorPart editor) {
        IEditorInput input = editor.getEditorInput();
        if (input instanceof IDatabaseEditorInput databaseEditorInput) {
            return databaseEditorInput.getDatabaseObject();
        }
        return null;
    }

    /**
     * Invalidates all cached metadata related to the target object and reloads it.
     *
     * @return true if the navigator node refresh was performed (it also triggers the navigator update event
     * which refreshes open editors of the same object)
     */
    private static boolean forceRefresh(@NotNull DBRProgressMonitor monitor, @NotNull DBSObject target) throws DBException {
        // 1. Force-invalidate object metadata caches and related schema caches
        if (target instanceof PostgreSchema schema) {
            schema.invalidateAllCaches();
        } else if (target instanceof PostgreTableBase table) {
            table.invalidateRelatedCaches();
            table.getSchema().invalidatePrivilegeCache();
        } else if (target instanceof PostgreProcedure procedure) {
            procedure.invalidateCachedMetadata();
            procedure.getSchema().invalidatePrivilegeCache();
        }

        // 2. Re-read metadata and refresh the navigator node
        DBNModel navigatorModel = DBWorkbench.getPlatform().getNavigatorModel();
        DBNDatabaseNode node = navigatorModel == null ? null : navigatorModel.findNode(target);
        if (node != null && !node.isDisposed() && !node.isLocked()) {
            node.refreshNode(monitor, DBNEvent.FORCE_REFRESH);
            return true;
        }
        if (target instanceof DBPRefreshableObject refreshable) {
            refreshable.refreshObject(monitor);
        }
        return false;
    }

    /**
     * Refreshes open entity editors of the target objects (and of their child objects, e.g. columns or indexes
     * of a refreshed table) that were not refreshed by the navigator update event.
     */
    private static void refreshOpenEditors(@NotNull List<DBSObject> targets, boolean[] nodeRefreshed) {
        IWorkbenchWindow window = UIUtils.getActiveWorkbenchWindow();
        if (window == null) {
            return;
        }
        for (IWorkbenchPage page : window.getPages()) {
            if (page == null) {
                continue;
            }
            refreshPageEditors(page, targets, nodeRefreshed);
        }
    }

    private static void refreshPageEditors(@NotNull IWorkbenchPage page, @NotNull List<DBSObject> targets, boolean[] nodeRefreshed) {
        for (IEditorReference ref : page.getEditorReferences()) {
            IEditorPart editor = ref.getEditor(false);
            if (!(editor instanceof IRefreshablePart refreshable)) {
                continue;
            }
            DBSObject editorObject = getEditorObject(editor);
            if (editorObject == null) {
                continue;
            }
            for (int i = 0; i < targets.size(); i++) {
                DBSObject target = targets.get(i);
                if (editorObject == target) {
                    if (!nodeRefreshed[i]) {
                        refreshable.refreshPart(DBNEvent.FORCE_REFRESH, true);
                    }
                    break;
                }
                if (isDescendantOf(editorObject, target)) {
                    refreshable.refreshPart(DBNEvent.FORCE_REFRESH, true);
                    break;
                }
            }
        }
    }

    private static boolean isDescendantOf(@NotNull DBSObject object, @NotNull DBSObject ancestor) {
        DBSObject current = object.getParentObject();
        while (current != null) {
            if (current == ancestor) {
                return true;
            }
            current = current.getParentObject();
        }
        return false;
    }
}
