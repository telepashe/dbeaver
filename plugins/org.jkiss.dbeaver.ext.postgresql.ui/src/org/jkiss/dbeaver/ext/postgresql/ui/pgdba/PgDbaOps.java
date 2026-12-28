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
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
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
     * Tab banner with the read-only/change badge on its own line, the summary on the line below it and an
     * optional in-tab load/refresh button on the right.
     */
    @NotNull
    public static Composite createTabBanner(
        @NotNull Composite parent,
        @NotNull String summary,
        boolean includesChanges,
        @NotNull String detail
    ) {
        return createTabBanner(parent, summary, includesChanges, detail, null, null);
    }

    /**
     * Same as {@link #createTabBanner(Composite, String, boolean, String)} with an in-tab manual load/refresh
     * button at the right end of the banner row. Tabs do not load heavy queries automatically when the dashboard
     * opens — the user triggers them with this button (or an explicit header refresh).
     */
    @NotNull
    public static Composite createTabBanner(
        @NotNull Composite parent,
        @NotNull String summary,
        boolean includesChanges,
        @NotNull String detail,
        @Nullable String buttonText,
        @Nullable Runnable buttonAction
    ) {
        Composite banner = new Composite(parent, SWT.NONE);
        banner.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout layout = new GridLayout(buttonText == null ? 1 : 2, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        layout.horizontalSpacing = 8;
        banner.setLayout(layout);

        Composite textBlock = new Composite(banner, SWT.NONE);
        GridData blockData = new GridData(GridData.FILL_HORIZONTAL);
        blockData.horizontalAlignment = GridData.FILL;
        blockData.grabExcessHorizontalSpace = true;
        textBlock.setLayoutData(blockData);
        GridLayout blockLayout = new GridLayout(1, false);
        blockLayout.marginWidth = 0;
        blockLayout.marginHeight = 0;
        blockLayout.verticalSpacing = 2;
        textBlock.setLayout(blockLayout);

        Label badge = new Label(textBlock, SWT.NONE);
        badge.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
        Font base = badge.getFont();
        if (base != null && !base.isDisposed()) {
            FontData[] data = base.getFontData();
            for (FontData fd : data) {
                fd.setStyle(fd.getStyle() | SWT.BOLD);
            }
            Font bold = new Font(badge.getDisplay(), data);
            badge.setFont(bold);
            badge.addListener(SWT.Dispose, e -> bold.dispose());
        }
        badge.setForeground(banner.getDisplay().getSystemColor(includesChanges ? SWT.COLOR_DARK_RED : SWT.COLOR_DARK_BLUE));
        badge.setText(includesChanges ? "[조회 전용 SELECT + 변경 실행 포함]" : "[조회 전용 SELECT]");
        badge.setToolTipText(includesChanges
            ? "기본 조회는 SELECT만 수행하지만, 이 탭에는 실제로 DB를 변경하는 버튼이 포함되어 있습니다. 변경 버튼은 누르기 전에 실행될 SQL과 변경 여부를 확인 창으로 보여 줍니다."
            : "이 탭은 SELECT 조회와 참고용 샘플 SQL 생성만 수행하며 DB를 변경하지 않습니다.");

        // Badge and description are on separate lines (2-row layout) so the long description never runs
        // directly behind the badge.
        Label text = new Label(textBlock, SWT.WRAP);
        GridData textData = new GridData(GridData.FILL_HORIZONTAL);
        textData.widthHint = 820;
        text.setLayoutData(textData);
        text.setText(summary + " — " + detail);

        if (buttonText != null) {
            Button loadButton = new Button(banner, SWT.PUSH);
            loadButton.setLayoutData(new GridData(SWT.RIGHT, SWT.TOP, false, false));
            loadButton.setText(buttonText);
            loadButton.setToolTipText("조회 전용(SELECT) — 이 탭의 데이터를 지금 조회합니다. 대시보드를 열 때는 자동으로 조회하지 않습니다.");
            if (buttonAction != null) {
                loadButton.addListener(SWT.Selection, e -> buttonAction.run());
            }
        }
        return banner;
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
        return confirmAndExecute(shell, target, title, classifySql(sql), sql, extraWarning, queryTimeoutSeconds);
    }

    /**
     * Same as {@link #confirmAndExecute(Shell, PgDbaTarget, String, String, String, int)} but shows an explicit
     * SQL kind (e.g. "DDL 변경 — ALTER ROLE ... VALID UNTIL") so the user can tell whether the statement is a
     * read-only SELECT or a change.
     */
    public static boolean confirmAndExecute(
        @Nullable Shell shell,
        @NotNull PgDbaTarget target,
        @NotNull String title,
        @NotNull String sqlKind,
        @NotNull String sql,
        @Nullable String extraWarning,
        int queryTimeoutSeconds
    ) {
        boolean readOnly = sqlKind.startsWith("조회 전용");
        String targetDesc = target.dataSource.getContainer().getName() + " / " + target.database.getName();
        StringBuilder message = new StringBuilder();
        message.append("══ 실행할 SQL ══\n").append(sql).append("\n\n");
        message.append("• 실행 구분: ").append(sqlKind)
            .append(readOnly ? "" : "  ⚠ (조회 전용 SELECT가 아닌 변경 명령입니다)").append("\n");
        message.append("• 대상 연결: ").append(targetDesc).append("  (별도 세션 · auto-commit")
            .append(queryTimeoutSeconds > 0 ? ", 제한 시간 " + queryTimeoutSeconds + "초" : "")
            .append(")\n");
        if (extraWarning != null && !extraWarning.isEmpty()) {
            message.append("\n⚠ 주의\n").append(extraWarning).append("\n");
        }
        message.append("\n이 SQL을 실행할까요?");
        if (!UIUtils.confirmAction(shell, title, message.toString())) {
            return false;
        }
        return execute(shell, target, title, sql, queryTimeoutSeconds);
    }

    /**
     * Rough classification of a statement to label the confirmation dialog when the caller did not supply one.
     */
    @NotNull
    public static String classifySql(@NotNull String sql) {
        String cleaned = sql.replaceAll("(?s)/\\*.*?\\*/", " ");
        StringBuilder body = new StringBuilder();
        for (String line : cleaned.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                continue;
            }
            body.append(trimmed).append(' ');
        }
        String upper = body.toString().trim().toUpperCase(java.util.Locale.ROOT);
        if (upper.startsWith("SELECT") || upper.startsWith("WITH")) {
            if (upper.matches("(?s).*\\b(PG_CANCEL_BACKEND|PG_TERMINATE_BACKEND|PG_STAT_STATEMENTS_RESET|PG_RELOAD_CONF|PG_ROTATE_LOGFILE|SET_CONFIG|NEXTVAL|SETVAL)\\b.*")) {
                return "SELECT 함수 호출 — 부수 효과 있음 (세션/통계 변경 실행)";
            }
            return "조회 전용 SELECT (변경 없음)";
        }
        if (upper.startsWith("VACUUM") || upper.startsWith("ANALYZE")) {
            return "유지보수 명령 — VACUUM/ANALYZE (변경 실행)";
        }
        if (upper.startsWith("EXPLAIN") && !upper.matches("(?s).*\\bANALYZE\\b.*")) {
            return "조회 전용 EXPLAIN (실제 실행 안 함)";
        }
        return "변경 실행 — DDL/DML (되돌릴 수 없음) · 조회 전용 SELECT가 아님";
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
