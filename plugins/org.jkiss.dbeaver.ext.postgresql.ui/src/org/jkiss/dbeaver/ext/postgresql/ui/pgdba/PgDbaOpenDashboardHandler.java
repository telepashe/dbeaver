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
package org.jkiss.dbeaver.ext.postgresql.ui.pgdba;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.HandlerUtil;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;

/**
 * Opens (or activates) the PG DBA dashboard editor and selects the requested tab.
 */
public class PgDbaOpenDashboardHandler extends AbstractHandler {

    private static final Log log = Log.getLog(PgDbaOpenDashboardHandler.class);

    @Override
    public Object execute(@NotNull ExecutionEvent event) throws ExecutionException {
        String commandId = event.getCommand() == null ? PgDbaConstants.CMD_OPEN : event.getCommand().getId();
        String tabId = tabIdForCommand(commandId);
        IWorkbenchWindow window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window == null) {
            window = UIUtils.getActiveWorkbenchWindow();
        }
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        if (page == null) {
            DBWorkbench.getPlatformUI().showError("PG DBA", "활성 워크벤치 페이지가 없습니다.");
            return null;
        }
        PgDbaTarget target = PgDbaTarget.resolveActive(HandlerUtil.getActivePart(event), HandlerUtil.getCurrentSelection(event));
        PgDbaDashboardEditor.setPreferredTarget(target);

        PgDbaDashboardEditorInput input = PgDbaDashboardEditorInput.INSTANCE;
        try {
            IEditorPart part = page.findEditor(input);
            PgDbaDashboardEditor editor;
            if (part instanceof PgDbaDashboardEditor existing) {
                editor = existing;
                page.activate(editor);
                if (target != null) {
                    editor.selectTarget(target);
                }
            } else {
                editor = (PgDbaDashboardEditor) page.openEditor(input, PgDbaConstants.EDITOR_ID);
            }
            if (editor != null && tabId != null) {
                final PgDbaDashboardEditor dashboard = editor;
                UIUtils.asyncExec(() -> {
                    try {
                        dashboard.selectTab(tabId);
                    } catch (RuntimeException e) {
                        log.debug("Can't select PG DBA tab " + tabId, e);
                    }
                });
            }
        } catch (PartInitException e) {
            log.error("Can't open PG DBA dashboard", e);
            DBWorkbench.getPlatformUI().showError("PG DBA", "대시보드 에디터를 열지 못했습니다.\n" + e.getMessage());
        }
        return null;
    }

    @Nullable
    private static String tabIdForCommand(@Nullable String commandId) {
        if (commandId == null) {
            return null;
        }
        if (commandId.equals(PgDbaConstants.CMD_OPEN_ACCOUNTS)) {
            return PgDbaConstants.TAB_ACCOUNTS;
        }
        if (commandId.equals(PgDbaConstants.CMD_OPEN_BLOAT)) {
            return PgDbaConstants.TAB_BLOAT;
        }
        if (commandId.equals(PgDbaConstants.CMD_OPEN_LOCKS)) {
            return PgDbaConstants.TAB_LOCKS;
        }
        if (commandId.equals(PgDbaConstants.CMD_OPEN_SQLSTATS)) {
            return PgDbaConstants.TAB_SQLSTATS;
        }
        if (commandId.equals(PgDbaConstants.CMD_OPEN_AUDIT)) {
            return PgDbaConstants.TAB_AUDIT;
        }
        if (commandId.equals(PgDbaConstants.CMD_OPEN_BUFFERCACHE)) {
            return PgDbaConstants.TAB_BUFFERCACHE;
        }
        return null;
    }
}
