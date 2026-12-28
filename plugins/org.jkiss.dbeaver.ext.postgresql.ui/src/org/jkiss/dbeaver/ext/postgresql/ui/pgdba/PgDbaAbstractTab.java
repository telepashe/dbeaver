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

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.model.runtime.AbstractJob;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.ui.UIUtils;

/**
 * Base class of the five PG DBA dashboard tabs.
 * <p>
 * {@link #loadData} runs on a background job (monitor only, no UI access); {@link #applyData} runs on the UI thread.
 */
public abstract class PgDbaAbstractTab {

    /** Initial / reset status of every tab: data is loaded only when the user asks for it. */
    public static final String IDLE_STATUS = "아직 조회하지 않았습니다. [불러오기 / 새로고침] 버튼을 눌러 조회하세요.";

    protected final Log log = Log.getLog(getClass());
    protected final PgDbaDashboardEditor editor;
    protected final String tabId;
    protected final String title;

    protected Composite root;
    protected Label statusLabel;

    protected volatile boolean loaded;
    protected volatile boolean loading;
    protected volatile PgDbaServerInfo serverInfo;
    protected volatile PgDbaLocalStore.IssuerConfig config;

    protected PgDbaAbstractTab(@NotNull PgDbaDashboardEditor editor, @NotNull String tabId, @NotNull String title) {
        this.editor = editor;
        this.tabId = tabId;
        this.title = title;
    }

    @NotNull
    public String getTabId() {
        return tabId;
    }

    @NotNull
    public String getTitle() {
        return title;
    }

    @Nullable
    public Control getControl() {
        return root;
    }

    public final Control createControl(@NotNull Composite parent) {
        root = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 6;
        layout.marginHeight = 6;
        root.setLayout(layout);
        root.setLayoutData(new GridData(GridData.FILL_BOTH));
        createContent(root);
        statusLabel = new Label(root, SWT.NONE);
        statusLabel.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        statusLabel.setText(IDLE_STATUS);
        return root;
    }

    protected abstract void createContent(@NotNull Composite parent);

    /**
     * Background data loading. Must not touch widgets.
     */
    protected abstract void loadData(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PgDbaServerInfo info,
        @NotNull PgDbaLocalStore.IssuerConfig cfg
    ) throws Exception;

    /**
     * UI thread: apply loaded data to widgets.
     */
    protected abstract void applyData();

    protected void onBeforeLoad(boolean userTriggered) {
        // optional
    }

    public void dispose() {
        // optional
    }

    public void reload(boolean userTriggered) {
        if (!isAlive() || loading) {
            return;
        }
        PgDbaServerInfo info = editor.getServerInfo();
        if (info == null) {
            setStatus("연결 정보를 불러오는 중입니다. 잠시 후 다시 시도해 주세요.", false);
            return;
        }
        loading = true;
        serverInfo = info;
        config = editor.getConfig();
        onBeforeLoad(userTriggered);
        setStatus("불러오는 중...", false);
        AbstractJob job = new AbstractJob("PG DBA: " + title) {
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                Throwable error = null;
                try {
                    loadData(monitor, info, config);
                } catch (Throwable e) {
                    error = e;
                }
                final Throwable loadError = error;
                UIUtils.asyncExec(() -> {
                    loading = false;
                    if (!isAlive()) {
                        return;
                    }
                    loaded = true;
                    if (loadError != null) {
                        setStatus("오류: " + message(loadError), true);
                        log.debug("PG DBA tab load failed: " + title, loadError);
                        onLoadError(loadError);
                    } else {
                        applyData();
                        if (statusLabel != null && !statusLabel.isDisposed() && statusLabel.getText().isEmpty()) {
                            setStatus("갱신 " + PgDbaSql.nowText(), false);
                        }
                    }
                });
                return Status.OK_STATUS;
            }
        };
        job.setUser(false);
        job.schedule();
    }

    protected void onLoadError(@NotNull Throwable error) {
        // optional
    }

    /**
     * Called when the dashboard target (connection / database) changes. The tab goes back to the initial
     * "not loaded yet" state so stale rows of the previous connection are never shown.
     */
    public void resetState() {
        loaded = false;
        setStatus(IDLE_STATUS, false);
        onTargetReset();
    }

    /**
     * UI thread: clear loaded data/widgets after the target changed. Optional.
     */
    protected void onTargetReset() {
        // optional
    }

    public void refreshIfLoaded(boolean userTriggered) {
        if (loaded || userTriggered) {
            reload(userTriggered);
        }
    }

    protected boolean isAlive() {
        return root != null && !root.isDisposed();
    }

    @NotNull
    protected PgDbaTarget requireTarget() {
        PgDbaTarget target = editor.getTarget();
        if (target == null) {
            throw new IllegalStateException("PostgreSQL 연결이 선택되지 않았습니다.");
        }
        return target;
    }

    protected void setStatus(@NotNull String text, boolean error) {
        if (statusLabel == null || statusLabel.isDisposed()) {
            return;
        }
        statusLabel.setText(text);
        Color color = error ? statusLabel.getDisplay().getSystemColor(SWT.COLOR_DARK_RED) : null;
        statusLabel.setForeground(color);
    }

    protected interface DbTask {
        void run(@NotNull DBRProgressMonitor monitor) throws Exception;
    }

    /**
     * Runs a user-triggered background task and then its UI callback.
     */
    protected void runTask(@NotNull String jobName, @NotNull DbTask task, @Nullable Runnable onUi) {
        AbstractJob job = new AbstractJob(jobName) {
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                Throwable error = null;
                try {
                    task.run(monitor);
                } catch (Throwable e) {
                    error = e;
                }
                final Throwable taskError = error;
                UIUtils.asyncExec(() -> {
                    if (!isAlive()) {
                        return;
                    }
                    if (taskError != null) {
                        log.error(jobName, taskError);
                        setStatus("오류: " + message(taskError), true);
                        MessageDialog.openError(root.getShell(), jobName, message(taskError));
                    }
                    if (onUi != null) {
                        onUi.run();
                    }
                });
                return Status.OK_STATUS;
            }
        };
        job.setUser(false);
        job.schedule();
    }

    @NotNull
    protected static String message(@NotNull Throwable error) {
        String msg = error.getMessage();
        if (msg == null || msg.isBlank()) {
            msg = error.toString();
        }
        return msg;
    }
}
