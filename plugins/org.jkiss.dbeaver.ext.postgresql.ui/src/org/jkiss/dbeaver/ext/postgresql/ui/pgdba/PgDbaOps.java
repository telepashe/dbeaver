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

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.runtime.ui.UIServiceSQL;
import org.jkiss.dbeaver.ui.UIUtils;

/**
 * Shared UI actions for PG DBA tools: confirm + maintenance execution, clipboard, SQL console.
 */
public final class PgDbaOps {

    private static final Log log = Log.getLog(PgDbaOps.class);

    private PgDbaOps() {
    }

    public static void copyToClipboard(@Nullable Shell shell, @NotNull String text) {
        Display display = shell == null ? Display.getCurrent() : shell.getDisplay();
        if (display == null) {
            display = Display.getDefault();
        }
        UIUtils.setClipboardContents(display, TextTransfer.getInstance(), text);
    }

    /**
     * Asks for confirmation and executes the SQL on an isolated auto-commit connection.
     *
     * @return true when the statement finished without error
     */
    public static boolean confirmAndExecute(
        @Nullable Shell shell,
        @NotNull PgDbaTarget target,
        @NotNull String title,
        @NotNull String sql,
        @Nullable String extraWarning,
        int queryTimeoutSeconds
    ) {
        String message = "다음 SQL을 별도 세션(auto-commit)에서 실행합니다.\n\n" + sql
            + (extraWarning == null || extraWarning.isEmpty() ? "" : "\n\n⚠ " + extraWarning)
            + "\n\n계속할까요?";
        if (!UIUtils.confirmAction(shell, title, message)) {
            return false;
        }
        return execute(shell, target, title, sql, queryTimeoutSeconds);
    }

    public static boolean execute(
        @Nullable Shell shell,
        @NotNull PgDbaTarget target,
        @NotNull String title,
        @NotNull String sql,
        int queryTimeoutSeconds
    ) {
        long start = System.currentTimeMillis();
        try {
            UIUtils.runWithDialog(monitor -> {
                PgDbaQueryService.executeOnce(monitor, target.database, title, sql, queryTimeoutSeconds);
                return Boolean.TRUE;
            });
            long elapsed = System.currentTimeMillis() - start;
            String done = "완료 (" + elapsed + " ms)";
            if (shell != null && !shell.isDisposed()) {
                MessageDialog.openInformation(shell, title, done + "\n\n" + PgDbaSql.truncate(sql, 4000));
            }
            return true;
        } catch (DBException e) {
            log.error(title, e);
            if (shell != null && !shell.isDisposed()) {
                MessageDialog.openError(shell, title, e.getMessage());
            }
            return false;
        } catch (RuntimeException e) {
            log.error(title, e);
            if (shell != null && !shell.isDisposed()) {
                MessageDialog.openError(shell, title, String.valueOf(e.getMessage()));
            }
            return false;
        }
    }

    /**
     * Runs a read-only query and returns a simple table (blocking, shows a progress dialog).
     */
    @NotNull
    public static PgDbaQueryService.Table queryWithDialog(@NotNull PgDbaTarget target, @NotNull String title, @NotNull String sql, int timeoutMs)
        throws DBException
    {
        return UIUtils.runWithDialog(monitor -> PgDbaQueryService.queryOnce(monitor, target.database, title, sql, timeoutMs));
    }

    @Nullable
    public static PgDbaQueryService.Table queryQuietly(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaTarget target, @NotNull String sql, int timeoutMs) {
        try {
            return PgDbaQueryService.queryOnce(monitor, target.database, "PG DBA", sql, timeoutMs);
        } catch (DBException | RuntimeException e) {
            log.debug("PG DBA query failed: " + PgDbaSql.oneLine(e.getMessage()));
            return null;
        }
    }

    /**
     * Opens a new SQL console with the given text.
     */
    public static void openSqlConsole(@NotNull PgDbaTarget target, @NotNull String name, @NotNull String sql) {
        UIServiceSQL service = DBWorkbench.getService(UIServiceSQL.class);
        if (service == null) {
            copyToClipboard(null, sql);
            return;
        }
        try {
            service.openSQLConsole(target.dataSource.getContainer(), null, null, name, sql);
        } catch (RuntimeException e) {
            log.error("Can't open SQL console", e);
            copyToClipboard(null, sql);
        }
    }

    @NotNull
    public static String yesNo(boolean value) {
        return value ? "예" : "아니오";
    }

    public static void setErrorText(@Nullable org.eclipse.swt.widgets.Label label, @Nullable String text) {
        if (label == null || label.isDisposed()) {
            return;
        }
        label.setText(text == null ? "" : text);
        if (text == null || text.isEmpty()) {
            label.setForeground(null);
        } else {
            label.setForeground(label.getDisplay().getSystemColor(SWT.COLOR_DARK_RED));
        }
    }
}
