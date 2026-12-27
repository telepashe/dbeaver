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

import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.model.preferences.DBPPreferenceListener.PreferenceChangeEvent;
import org.jkiss.dbeaver.model.preferences.DBPPreferenceStore;
import org.jkiss.dbeaver.model.sql.SQLQueryResult;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditor;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditorListener;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditorListenerDefault;
import org.jkiss.dbeaver.ui.editors.sql.addins.SQLEditorAddIn;
import org.jkiss.dbeaver.ui.editors.sql.addins.SQLEditorAddInHeaderProvider;

import java.io.PrintWriter;

/**
 * SQL editor add-in that attaches the PG DBA session status bar (Role / timeout) above a SQL editor.
 * <p>
 * Registered through {@code org.jkiss.dbeaver.sql.editorAddIns}. It only refreshes the status bar when
 * the bar is enabled (PG DBA menu toggle) and only for PostgreSQL connections.
 */
public class PgDbaSessionStatusAddIn implements SQLEditorAddIn, SQLEditorAddInHeaderProvider {

    private static final Log log = Log.getLog(PgDbaSessionStatusAddIn.class);

    private SQLEditor editor;
    private PgDbaSessionStatusBar statusBar;
    private SQLEditorListener editorListener;
    private IPartListener2 partListener;

    @Override
    public void init(@NotNull SQLEditor editor) {
        this.editor = editor;
        this.editorListener = new SQLEditorListenerDefault() {
            @Override
            public void onQueryResult(@NotNull DBPPreferenceStore contextPrefStore, @NotNull SQLQueryResult result) {
                PgDbaSessionStatusBar bar = statusBar;
                if (bar != null) {
                    bar.onQueryExecuted();
                }
            }

            @Override
            public void onDataSourceChanged(PreferenceChangeEvent event) {
                PgDbaSessionStatusBar bar = statusBar;
                if (bar != null) {
                    bar.updateVisibility();
                }
            }
        };
        editor.addListener(editorListener);
        try {
            IWorkbenchWindow window = editor.getSite() == null ? null : editor.getSite().getWorkbenchWindow();
            if (window != null) {
                partListener = new IPartListener2() {
                    @Override
                    public void partActivated(IWorkbenchPartReference partRef) {
                        if (partRef != null && partRef.getPart(false) == editor) {
                            PgDbaSessionStatusBar bar = statusBar;
                            if (bar != null) {
                                bar.onEditorActivated();
                            }
                        }
                    }

                    @Override
                    public void partBroughtToTop(IWorkbenchPartReference partRef) {
                        // do nothing
                    }

                    @Override
                    public void partClosed(IWorkbenchPartReference partRef) {
                        // do nothing
                    }

                    @Override
                    public void partDeactivated(IWorkbenchPartReference partRef) {
                        // do nothing
                    }

                    @Override
                    public void partOpened(IWorkbenchPartReference partRef) {
                        // do nothing
                    }

                    @Override
                    public void partHidden(IWorkbenchPartReference partRef) {
                        // do nothing
                    }

                    @Override
                    public void partVisible(IWorkbenchPartReference partRef) {
                        // do nothing
                    }

                    @Override
                    public void partInputChanged(IWorkbenchPartReference partRef) {
                        // do nothing
                    }
                };
                window.getPartService().addPartListener(partListener);
            }
        } catch (Throwable e) {
            log.debug("Can't register SQL editor part listener for PG DBA session status bar", e);
        }
        PgDbaSessionStatus.register(this);
    }

    @Override
    public void cleanup(@NotNull SQLEditor editor) {
        PgDbaSessionStatus.unregister(this);
        if (editorListener != null) {
            try {
                editor.removeListener(editorListener);
            } catch (Throwable e) {
                log.debug(e);
            }
            editorListener = null;
        }
        if (partListener != null) {
            try {
                IWorkbenchWindow window = editor.getSite() == null ? null : editor.getSite().getWorkbenchWindow();
                if (window != null) {
                    window.getPartService().removePartListener(partListener);
                }
            } catch (Throwable e) {
                log.debug(e);
            }
            partListener = null;
        }
        if (statusBar != null) {
            statusBar.dispose();
        }
        this.editor = null;
    }

    @Nullable
    @Override
    public PrintWriter getServerOutputConsumer() {
        return null;
    }

    @Nullable
    @Override
    public Control createEditorHeader(@NotNull SQLEditor editor, @NotNull Composite parent) {
        statusBar = new PgDbaSessionStatusBar(editor, parent);
        final Control headerControl = statusBar.getControl();
        // The editor is still being built here: check visibility once the part control is ready.
        UIUtils.asyncExec(() -> {
            PgDbaSessionStatusBar bar = statusBar;
            if (bar != null && !headerControl.isDisposed()) {
                bar.updateVisibility();
            }
        });
        return headerControl;
    }

    /**
     * Called from {@link PgDbaSessionStatus#setEnabled(boolean)} when the menu toggle changes.
     */
    void onEnabledStateChanged() {
        PgDbaSessionStatusBar bar = statusBar;
        if (bar != null) {
            bar.updateVisibility();
        }
    }
}
