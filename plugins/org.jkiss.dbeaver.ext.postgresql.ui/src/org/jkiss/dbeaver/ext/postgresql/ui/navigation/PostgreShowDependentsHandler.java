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
package org.jkiss.dbeaver.ext.postgresql.ui.navigation;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;
import org.eclipse.ui.texteditor.ITextEditor;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreObject;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedure;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSequence;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTableBase;
import org.jkiss.dbeaver.ext.postgresql.ui.navigation.PostgreDependentsSupport.DependentItem;
import org.jkiss.dbeaver.model.DBUtils;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.editors.IDatabaseEditorInput;
import org.jkiss.dbeaver.ui.navigator.NavigatorUtils;

import java.util.Collections;
import java.util.List;

/**
 * "참조하는 객체 보기 (pg_depend)" handler.
 * <p>
 * Works for the selected navigator/editor object (table, view, materialized view, function/procedure) and for
 * the PostgreSQL object name under the caret in a SQL editor. Shows referencing views, materialized views,
 * functions, triggers and foreign keys in a popup table; double-click/Enter opens the referencing object editor.
 */
public class PostgreShowDependentsHandler extends AbstractHandler {

    private static final Log log = Log.getLog(PostgreShowDependentsHandler.class);

    @Override
    public Object execute(@NotNull ExecutionEvent event) throws ExecutionException {
        IWorkbenchPart activePart = HandlerUtil.getActivePart(event);
        Shell shell = HandlerUtil.getActiveShell(event);
        DBSObject target = resolveTarget(event, activePart, shell);
        if (!(target instanceof PostgreObject postgreObject)) {
            return null;
        }
        PostgreDatabase database = postgreObject.getDatabase();
        List<DependentItem> items;
        try {
            items = UIUtils.runWithDialog(monitor -> PostgreDependentsSupport.loadDependents(monitor, postgreObject));
        } catch (DBException e) {
            log.error("Error loading dependents of '" + target.getName() + "'", e);
            DBWorkbench.getPlatformUI().showError("참조하는 객체 보기", "pg_depend 조회 중 오류가 발생했습니다.", e);
            return null;
        }
        if (items == null) {
            items = Collections.emptyList();
        }
        PostgreDependentsDialog dialog = new PostgreDependentsDialog(
            shell != null ? shell : UIUtils.getActiveWorkbenchShell(), target, items);
        if (dialog.open() == Window.OK) {
            DependentItem selected = dialog.getSelectedItem();
            if (selected != null) {
                openDependent(shell, database, selected);
            }
        }
        return null;
    }

    @Nullable
    private static DBSObject resolveTarget(
        @NotNull ExecutionEvent event,
        @Nullable IWorkbenchPart activePart,
        @Nullable Shell shell
    ) {
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (selection != null && !selection.isEmpty()) {
            List<DBSObject> selectedObjects = NavigatorUtils.getSelectedObjects(selection);
            if (!selectedObjects.isEmpty()) {
                for (DBSObject object : selectedObjects) {
                    DBSObject normalized = normalizeTarget(object);
                    if (normalized != null) {
                        return normalized;
                    }
                }
                PostgreGoToDefinitionSupport.showStatus(
                    null, shell, "테이블·뷰·머티리얼라이즈드 뷰·함수만 참조 역추적할 수 있습니다.", true);
                return null;
            }
        }

        IEditorPart editor = HandlerUtil.getActiveEditor(event);
        if (editor == null && activePart instanceof IEditorPart editorPart) {
            editor = editorPart;
        }
        if (editor == null) {
            PostgreGoToDefinitionSupport.showStatus(
                null, shell, "테이블·뷰·함수를 선택하거나 SQL 에디터에서 객체 이름에 커서를 두고 실행해 주세요.", true);
            return null;
        }
        IEditorInput input = editor.getEditorInput();
        if (input instanceof IDatabaseEditorInput databaseEditorInput) {
            DBSObject normalized = normalizeTarget(databaseEditorInput.getDatabaseObject());
            if (normalized != null) {
                return normalized;
            }
        }
        ITextEditor textEditor = DBUtils.getAdapter(ITextEditor.class, editor);
        if (textEditor != null) {
            ITextSelection textSelection = PostgreGoToDefinitionSupport.getTextSelection(textEditor);
            IDocument document = PostgreGoToDefinitionSupport.getDocument(textEditor);
            if (textSelection != null && document != null) {
                DBSObject object = PostgreGoToDefinitionSupport.resolveTargetObject(
                    editor,
                    textEditor,
                    document,
                    textSelection.getOffset(),
                    textSelection.getLength(),
                    textSelection.getText(),
                    shell);
                if (object != null) {
                    DBSObject normalized = normalizeTarget(object);
                    if (normalized != null) {
                        return normalized;
                    }
                    PostgreGoToDefinitionSupport.showStatus(
                        textEditor, shell, "테이블·뷰·머티리얼라이즈드 뷰·함수만 참조 역추적할 수 있습니다.", true);
                }
                return null;
            }
        }
        PostgreGoToDefinitionSupport.showStatus(
            null, shell, "참조를 조회할 테이블·뷰·함수를 선택해 주세요.", true);
        return null;
    }

    @Nullable
    private static DBSObject normalizeTarget(@Nullable DBSObject object) {
        DBSObject current = object;
        while (current != null) {
            if (current instanceof PostgreSequence) {
                return null;
            }
            if (current instanceof PostgreTableBase || current instanceof PostgreProcedure) {
                return current;
            }
            current = current.getParentObject();
        }
        return null;
    }

    private static void openDependent(
        @Nullable Shell shell,
        @NotNull PostgreDatabase database,
        @NotNull DependentItem item
    ) {
        DBSObject object;
        try {
            object = UIUtils.runWithDialog(
                monitor -> PostgreDependentsSupport.resolveDependentObject(monitor, database, item));
        } catch (DBException e) {
            log.error("Error resolving dependent object '" + item.getSchemaName() + "." + item.getObjectName() + "'", e);
            DBWorkbench.getPlatformUI().showError(
                "참조하는 객체 보기",
                "객체 '" + item.getSchemaName() + "." + item.getObjectName() + "'을(를) 여는 중 오류가 발생했습니다.",
                e);
            return;
        }
        if (object != null) {
            PostgreSqlObjectLocator.openObject(object);
        } else {
            DBWorkbench.getPlatformUI().showError(
                "참조하는 객체 보기",
                "객체 '" + item.getSchemaName() + "." + item.getObjectName() + "'을(를) 찾을 수 없습니다.");
        }
    }
}
