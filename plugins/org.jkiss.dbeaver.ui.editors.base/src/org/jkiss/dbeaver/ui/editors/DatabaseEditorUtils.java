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
package org.jkiss.dbeaver.ui.editors;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.jface.action.IContributionManager;
import org.eclipse.jface.action.ToolBarManager;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchCommandConstants;
import org.eclipse.ui.IWorkbenchSite;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.internal.WorkbenchMessages;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.model.DBPContextProvider;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.DBPDataSourceContainerProvider;
import org.jkiss.dbeaver.model.exec.DBCExecutionContext;
import org.jkiss.dbeaver.ui.ActionUtils;
import org.jkiss.dbeaver.ui.DBeaverIcons;
import org.jkiss.dbeaver.ui.UIIcon;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.controls.ToolbarSeparatorContribution;
import org.jkiss.dbeaver.ui.css.CSSUtils;
import org.jkiss.dbeaver.ui.editors.internal.EditorsMessages;

/**
 * DB editor utils
 */
public class DatabaseEditorUtils {

    private static final Log log = Log.getLog(DatabaseEditorUtils.class);
    private static final String FORCE_FULL_REFRESH_COMMAND_ID = "org.jkiss.dbeaver.ext.postgresql.ui.forceFullRefresh";

    // Associates editor with datasource
    public static void setPartBackground(IEditorPart editor, Composite composite) {
        if (composite == null || composite.isDisposed()) {
            return;
        }
        CTabFolder tabFolder = null;
        Composite rootComposite = composite;
        for (Composite c = composite; c != null; c = c.getParent()) {
            if (!c.isDisposed() && c.getParent() instanceof CTabFolder) {
                tabFolder = (CTabFolder) c.getParent();
                //rootComposite = c;
                break;
            }
        }
        if (tabFolder != null) {
            tabFolder.setBorderVisible(false);
        }

        DBPDataSourceContainer dsContainer = null;
        if (editor instanceof DBPDataSourceContainerProvider dscp) {
            dsContainer = dscp.getDataSourceContainer();
        } else if (editor instanceof DBPContextProvider cp) {
            DBCExecutionContext context = cp.getExecutionContext();
            if (context != null) {
                dsContainer = context.getDataSource().getContainer();
            }
        }

        if (dsContainer == null) {
            rootComposite.setData(CSSUtils.DATABASE_EDITOR_COMPOSITE_DATASOURCE, null);
            rootComposite.setBackground(null);
        } else {
            Color bgColor = UIUtils.getConnectionColor(dsContainer.getConnectionConfiguration());

            rootComposite.setData(CSSUtils.DATABASE_EDITOR_COMPOSITE_DATASOURCE, dsContainer);
            rootComposite.setBackground(bgColor);
        }
    }

    public static void contributeStandardEditorActions(IWorkbenchSite workbenchSite, IContributionManager contributionManager) {
        contributeStandardEditorActions(workbenchSite, contributionManager, false);
    }

    /**
     * Contributes the standard Refresh/Save/Revert actions of database editors.
     * <p>
     * For objects implementing {@code DBPForceRefreshable} the regular Refresh (F5) invalidates cached metadata
     * and re-reads the object from the database, i.e. it behaves like the explicit force full refresh command.
     * In that case the refresh action gets a tooltip naming the force refresh shortcut (Ctrl+Shift+F5) instead of
     * the F5 accelerator that CommandContributionItem would append for {@code org.eclipse.ui.file.refresh}.
     */
    public static void contributeStandardEditorActions(
        IWorkbenchSite workbenchSite,
        IContributionManager contributionManager,
        boolean forceRefresh
    ) {
        if (forceRefresh) {
            contributionManager.add(createForceRefreshContribution(workbenchSite));
        } else {
            contributionManager.add(ActionUtils.makeCommandContribution(
                workbenchSite,
                IWorkbenchCommandConstants.FILE_REFRESH,
                EditorsMessages.database_editor_command_refresh_name,
                UIIcon.REFRESH,
                EditorsMessages.database_editor_command_refresh_tip,
                true
            ));
        }
        if (contributionManager instanceof ToolBarManager) {
            contributionManager.add(new ToolbarSeparatorContribution(true));
        }
        contributionManager.add(ActionUtils.makeCommandContribution(
            workbenchSite,
            IWorkbenchCommandConstants.FILE_SAVE,
            WorkbenchMessages.Save,
            UIIcon.SAVE,
            EditorsMessages.database_editor_command_save_tip,
            true
        ));
        contributionManager.add(ActionUtils.makeCommandContribution(
            workbenchSite,
            IWorkbenchCommandConstants.FILE_REVERT,
            WorkbenchMessages.Workbench_revert,
            UIIcon.RESET,
            EditorsMessages.database_editor_command_revert_tip,
            true
        ));
        if (contributionManager instanceof ToolBarManager) {
            contributionManager.add(new ToolbarSeparatorContribution(true));
        }
    }

    @NotNull
    private static IContributionItem createForceRefreshContribution(@NotNull IWorkbenchSite workbenchSite) {
        String shortcut = findForceRefreshShortcut(workbenchSite);
        Action action = new Action(EditorsMessages.database_editor_command_force_refresh_name) {
            @Override
            public void run() {
                // Run the regular refresh command so the editor's existing force-refresh path (confirmation for
                // dirty editors, cache invalidation and property reload) is executed unchanged.
                IHandlerService handlerService = workbenchSite.getService(IHandlerService.class);
                IWorkbenchWindow window = workbenchSite.getWorkbenchWindow();
                if (handlerService == null && window != null) {
                    handlerService = window.getService(IHandlerService.class);
                }
                if (handlerService == null) {
                    handlerService = PlatformUI.getWorkbench().getService(IHandlerService.class);
                }
                if (handlerService == null) {
                    return;
                }
                try {
                    handlerService.executeCommand(IWorkbenchCommandConstants.FILE_REFRESH, null);
                } catch (Exception e) {
                    log.error("Error executing refresh command", e);
                }
            }
        };
        action.setToolTipText(EditorsMessages.database_editor_command_force_refresh_tip + " (" + shortcut + ")");
        action.setImageDescriptor(DBeaverIcons.getImageDescriptor(UIIcon.REFRESH));
        ActionContributionItem item = new ActionContributionItem(action);
        // Keep the same icon+label presentation as the command contribution it replaces (showText = true).
        item.setMode(ActionContributionItem.MODE_FORCE_TEXT);
        return item;
    }

    @NotNull
    private static String findForceRefreshShortcut(@NotNull IWorkbenchSite workbenchSite) {
        String shortcut = ActionUtils.findCommandDescription(FORCE_FULL_REFRESH_COMMAND_ID, workbenchSite, true);
        if (shortcut == null || shortcut.isBlank()) {
            IWorkbenchWindow window = workbenchSite.getWorkbenchWindow();
            if (window != null) {
                shortcut = ActionUtils.findCommandDescription(FORCE_FULL_REFRESH_COMMAND_ID, window, true);
            }
        }
        if (shortcut == null || shortcut.isBlank()) {
            shortcut = "Ctrl+Shift+F5";
        }
        return shortcut;
    }
}
