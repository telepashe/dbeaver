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
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.model.DBPDataSource;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.exec.DBCExecutionContext;
import org.jkiss.dbeaver.model.exec.DBCExecutionPurpose;
import org.jkiss.dbeaver.model.exec.DBCSession;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCSession;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCStatement;
import org.jkiss.dbeaver.model.runtime.AbstractJob;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.UIStyles;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditor;
import org.jkiss.utils.CommonUtils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Thin PostgreSQL session status strip shown above a SQL editor text area.
 * <p>
 * It reads {@code session_user}, {@code current_user} (SET ROLE) and the session timeouts
 * from the <b>same</b> execution context (connection session) the SQL editor uses, so
 * {@code SET ROLE} / {@code SET lock_timeout} applied in that editor are reflected immediately.
 * <p>
 * Safety rules:
 * <ul>
 *     <li>Never runs any query while the status bar is hidden/disabled.</li>
 *     <li>Never commits or rolls back the user's transaction. When the connection's transaction is
 *     aborted (25P02) it only displays a warning that ROLLBACK is required.</li>
 *     <li>When the JDBC driver supports it (pgjdbc), the lookup query is executed without an implicit
 *     BEGIN so an autocommit-off session is not put into "idle in transaction" state.</li>
 * </ul>
 */
public final class PgDbaSessionStatusBar {

    private static final Log log = Log.getLog(PgDbaSessionStatusBar.class);

    private static final String STATUS_SQL =
        "SELECT session_user, current_user,"
            + " current_setting('lock_timeout', true) AS lock_timeout,"
            + " current_setting('statement_timeout', true) AS statement_timeout,"
            + " current_setting('idle_in_transaction_session_timeout', true) AS idle_in_tx_timeout";

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final int QUERY_TIMEOUT_SECONDS = 5;
    private static final int REFRESH_DEBOUNCE_MS = 200;
    private static final String TRANSACTION_ABORTED_TEXT = "트랜잭션 오류 상태 — ROLLBACK 필요";

    private final SQLEditor editor;
    private final Composite control;
    private final Label connectionLabel;
    private final Label roleLabel;
    private final Label roleBadgeLabel;
    private final Label lockLabel;
    private final Label statementLabel;
    private final Label idleLabel;
    private final Label messageLabel;
    private final Button refreshButton;
    private final Button hideButton;
    private final Font boldFont;
    private final Color defaultForeground;

    /** Guarded by the UI thread. */
    private volatile boolean shown;
    /** Guarded by the UI thread. */
    private boolean timerScheduled;
    private volatile boolean refreshRunning;
    private volatile boolean refreshRequestedAgain;
    private volatile int generation;
    private volatile boolean disposed;

    private final Runnable pendingRefresh = this::onPendingRefresh;

    private void onPendingRefresh() {
        timerScheduled = false;
        if (control.isDisposed()) {
            return;
        }
        startRefreshJob();
    }

    PgDbaSessionStatusBar(@NotNull SQLEditor editor, @NotNull Composite parent) {
        this.editor = editor;
        this.control = new Composite(parent, SWT.NONE);
        GridData barData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        barData.exclude = true;
        control.setLayoutData(barData);
        control.setVisible(false);

        GridLayout layout = new GridLayout(9, false);
        layout.marginWidth = 6;
        layout.marginHeight = 2;
        layout.horizontalSpacing = 10;
        layout.verticalSpacing = 0;
        control.setLayout(layout);

        FontData[] fontData = control.getFont().getFontData();
        for (FontData fd : fontData) {
            fd.setStyle(SWT.BOLD);
        }
        boldFont = new Font(control.getDisplay(), fontData);
        control.addListener(SWT.Dispose, e -> boldFont.dispose());

        connectionLabel = new Label(control, SWT.NONE);
        connectionLabel.setText("접속: -");
        connectionLabel.setToolTipText("현재 SQL 에디터 세션의 session_user");
        connectionLabel.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
        defaultForeground = connectionLabel.getForeground();

        roleLabel = new Label(control, SWT.NONE);
        roleLabel.setText("현재 Role: -");
        roleLabel.setToolTipText("현재 SQL 에디터 세션의 current_user (SET ROLE 적용 시 표시)");
        roleLabel.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));

        roleBadgeLabel = new Label(control, SWT.NONE);
        roleBadgeLabel.setText("SET ROLE 적용중");
        roleBadgeLabel.setFont(boldFont);
        roleBadgeLabel.setToolTipText("session_user와 current_user가 달라 SET ROLE이 적용된 상태입니다.");
        GridData badgeData = new GridData(SWT.BEGINNING, SWT.CENTER, false, false);
        badgeData.exclude = true;
        roleBadgeLabel.setLayoutData(badgeData);
        roleBadgeLabel.setVisible(false);

        lockLabel = new Label(control, SWT.NONE);
        lockLabel.setText("lock_timeout: -");
        lockLabel.setToolTipText("현재 세션의 lock_timeout (0이 아니면 강조 표시)");
        lockLabel.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));

        statementLabel = new Label(control, SWT.NONE);
        statementLabel.setText("statement_timeout: -");
        statementLabel.setToolTipText("현재 세션의 statement_timeout (0이 아니면 강조 표시)");
        statementLabel.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));

        idleLabel = new Label(control, SWT.NONE);
        idleLabel.setText("idle_in_tx: -");
        idleLabel.setToolTipText("현재 세션의 idle_in_transaction_session_timeout (0이 아니면 강조 표시)");
        idleLabel.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));

        messageLabel = new Label(control, SWT.NONE);
        messageLabel.setText("");
        messageLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        refreshButton = new Button(control, SWT.PUSH | SWT.FLAT);
        refreshButton.setText("새로고침");
        refreshButton.setToolTipText("이 SQL 에디터 세션의 Role·timeout 값을 다시 읽습니다");
        refreshButton.addListener(SWT.Selection, e -> scheduleRefreshOnUi(0));

        hideButton = new Button(control, SWT.PUSH | SWT.FLAT);
        hideButton.setText("숨기기 ×");
        hideButton.setToolTipText("세션 상태 바를 끕니다 (PG DBA 메뉴에서 다시 켤 수 있습니다)");
        hideButton.addListener(SWT.Selection, e -> PgDbaSessionStatus.setEnabled(false));
    }

    @NotNull
    public Control getControl() {
        return control;
    }

    public void dispose() {
        disposed = true;
        generation++;
        if (control.isDisposed()) {
            return;
        }
        Display display = control.getDisplay();
        if (timerScheduled) {
            timerScheduled = false;
            try {
                display.timerExec(-1, pendingRefresh);
            } catch (Throwable ignored) {
                // ignore
            }
        }
    }

    /**
     * Called when the PG DBA menu toggle is switched on/off (any thread).
     */
    void onEnabledStateChanged() {
        updateVisibility();
    }

    /**
     * Called when the SQL editor part is activated (switched to).
     */
    void onEditorActivated() {
        updateVisibility();
    }

    /**
     * Called when a query execution in this editor produced a result (any thread).
     * Kept cheap: only schedules a refresh when the bar is currently visible.
     */
    void onQueryExecuted() {
        if (!shown || !PgDbaSessionStatus.isEnabled()) {
            return;
        }
        UIUtils.asyncExec(() -> {
            if (control.isDisposed() || !shown) {
                return;
            }
            scheduleRefreshOnUi(REFRESH_DEBOUNCE_MS);
        });
    }

    /**
     * Shows the bar when it is enabled and this editor is bound to a PostgreSQL connection,
     * hides it otherwise. May be called from any thread.
     */
    void updateVisibility() {
        UIUtils.runInUIThread(this::updateVisibilityUi);
    }

    private void updateVisibilityUi() {
        if (control.isDisposed() || disposed) {
            return;
        }
        boolean show = PgDbaSessionStatus.isEnabled() && isPostgreEditor();
        setShown(show);
        if (show) {
            scheduleRefreshOnUi(0);
        } else {
            cancelPendingRefresh();
        }
    }

    private boolean isPostgreEditor() {
        try {
            DBPDataSource dataSource = editor.getDataSource();
            if (dataSource instanceof PostgreDataSource) {
                return true;
            }
            DBPDataSourceContainer container = editor.getDataSourceContainer();
            return container != null
                && container.getDriver() != null
                && PgDbaTarget.POSTGRES_PROVIDER_ID.equals(container.getDriver().getProviderId());
        } catch (Throwable e) {
            log.debug("Can't determine SQL editor data source type", e);
            return false;
        }
    }

    private void setShown(boolean show) {
        if (control.isDisposed()) {
            return;
        }
        GridData gd = control.getLayoutData() instanceof GridData gridData ? gridData : null;
        if (shown == show && control.getVisible() == show && (gd == null || gd.exclude == !show)) {
            return;
        }
        shown = show;
        if (gd != null) {
            gd.exclude = !show;
        }
        control.setVisible(show);
        Composite parent = control.getParent();
        if (parent != null && !parent.isDisposed()) {
            parent.layout(true, true);
        }
        if (show) {
            applyLoadingState();
        }
    }

    private void cancelPendingRefresh() {
        if (control.isDisposed()) {
            return;
        }
        generation++;
        if (timerScheduled) {
            timerScheduled = false;
            try {
                control.getDisplay().timerExec(-1, pendingRefresh);
            } catch (Throwable ignored) {
                // ignore
            }
        }
    }

    // UI thread only
    private void scheduleRefreshOnUi(int delayMs) {
        if (control.isDisposed() || disposed) {
            return;
        }
        if (!shown || !PgDbaSessionStatus.isEnabled()) {
            return;
        }
        Display display = control.getDisplay();
        if (timerScheduled) {
            timerScheduled = false;
            display.timerExec(-1, pendingRefresh);
        }
        if (delayMs <= 0) {
            startRefreshJob();
        } else {
            display.timerExec(delayMs, pendingRefresh);
            timerScheduled = true;
        }
    }

    // UI thread only
    private void startRefreshJob() {
        if (control.isDisposed() || disposed || !shown || !PgDbaSessionStatus.isEnabled()) {
            return;
        }
        if (refreshRunning) {
            refreshRequestedAgain = true;
            return;
        }
        if (editor.isActiveQueryRunning()) {
            // Never run our lookup while a user query is executing on the same connection.
            // The query result listener will schedule another refresh when it finishes.
            return;
        }
        final int requestGeneration = ++generation;
        refreshRunning = true;
        AbstractJob job = new AbstractJob("PG DBA 세션 상태 조회") {
            @NotNull
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                SessionStatusData queried;
                try {
                    queried = querySessionStatus(monitor);
                } catch (Throwable e) {
                    queried = SessionStatusData.unavailable(safeMessage(e));
                }
                final SessionStatusData data = queried;
                try {
                    if (requestGeneration == generation && !control.isDisposed() && !disposed) {
                        UIUtils.syncExec(() -> applyData(data));
                    }
                } finally {
                    refreshRunning = false;
                    if (refreshRequestedAgain && !disposed) {
                        refreshRequestedAgain = false;
                        UIUtils.asyncExec(() -> {
                            if (!control.isDisposed()) {
                                scheduleRefreshOnUi(50);
                            }
                        });
                    }
                }
                return Status.OK_STATUS;
            }
        };
        job.setUser(false);
        job.setSystem(true);
        job.schedule();
    }

    @NotNull
    private SessionStatusData querySessionStatus(@NotNull DBRProgressMonitor monitor) {
        DBCExecutionContext context;
        try {
            context = editor.getExecutionContext();
        } catch (Throwable e) {
            return SessionStatusData.unavailable("연결 정보를 읽을 수 없음");
        }
        if (context == null) {
            return SessionStatusData.unavailable("연결 없음");
        }
        if (!context.isConnected()) {
            return SessionStatusData.unavailable("미연결 — SQL 에디터를 연결하면 갱신됩니다");
        }
        try (DBCSession dbcSession = context.openSession(monitor, DBCExecutionPurpose.UTIL, "PG DBA 세션 상태")) {
            dbcSession.enableLogging(false);
            if (!(dbcSession instanceof JDBCSession jdbcSession)) {
                return SessionStatusData.unavailable("JDBC 세션이 아님");
            }
            Connection connection = jdbcSession.getOriginal();
            if (connection == null) {
                return SessionStatusData.unavailable("연결 없음");
            }
            PgConnectionAccess pgAccess = PgConnectionAccess.open(connection);
            if (pgAccess != null) {
                String txState = pgAccess.getTransactionState();
                if ("FAILED".equalsIgnoreCase(txState)) {
                    // Aborted transaction (25P02): do not touch it, just tell the user.
                    return SessionStatusData.transactionAborted();
                }
                try (ResultSet rs = pgAccess.execQuery(STATUS_SQL)) {
                    return readStatusRow(rs);
                }
            }
            // Fallback for drivers without the pgjdbc extension API
            try (JDBCStatement statement = jdbcSession.createStatement()) {
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                try (ResultSet rs = statement.executeQuery(STATUS_SQL)) {
                    return readStatusRow(rs);
                }
            }
        } catch (SQLException e) {
            if ("25P02".equals(e.getSQLState())) {
                return SessionStatusData.transactionAborted();
            }
            return SessionStatusData.unavailable(sqlErrorMessage(e));
        } catch (Throwable e) {
            return SessionStatusData.unavailable(safeMessage(e));
        }
    }

    @NotNull
    private static SessionStatusData readStatusRow(@Nullable ResultSet rs) throws SQLException {
        if (rs == null || !rs.next()) {
            return SessionStatusData.unavailable("결과 없음");
        }
        return SessionStatusData.values(
            rs.getString("session_user"),
            rs.getString("current_user"),
            rs.getString("lock_timeout"),
            rs.getString("statement_timeout"),
            rs.getString("idle_in_tx_timeout")
        );
    }

    @NotNull
    private static String sqlErrorMessage(@NotNull SQLException e) {
        String state = e.getSQLState();
        String message = safeMessage(e);
        return state == null || state.isEmpty()
            ? "SQLState - : " + message
            : "SQLState " + state + " : " + message;
    }

    @NotNull
    private static String safeMessage(@Nullable Throwable e) {
        if (e == null) {
            return "알 수 없는 오류";
        }
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }

    // UI thread only
    private void applyLoadingState() {
        if (control.isDisposed()) {
            return;
        }
        messageLabel.setText("조회 중…");
        messageLabel.setForeground(defaultForeground);
        messageLabel.setToolTipText(null);
    }

    // UI thread only
    private void applyData(@NotNull SessionStatusData data) {
        if (control.isDisposed() || disposed) {
            return;
        }
        Display display = control.getDisplay();
        boolean dark = UIStyles.isDarkTheme();
        Color highlight = display.getSystemColor(dark ? SWT.COLOR_RED : SWT.COLOR_DARK_RED);
        Color accent = display.getSystemColor(dark ? SWT.COLOR_YELLOW : SWT.COLOR_DARK_MAGENTA);

        switch (data.kind) {
            case VALUES -> {
                boolean roleChanged = data.sessionUser != null
                    && !CommonUtils.equalObjects(data.sessionUser, data.currentUser);
                connectionLabel.setText("접속: " + orDash(data.sessionUser));
                roleLabel.setText("현재 Role: " + orDash(data.currentUser));
                roleLabel.setFont(roleChanged ? boldFont : null);
                roleLabel.setForeground(roleChanged ? accent : defaultForeground);
                setLabelVisible(roleBadgeLabel, roleChanged);
                applyTimeoutLabel(lockLabel, "lock_timeout: ", data.lockTimeout, highlight);
                applyTimeoutLabel(statementLabel, "statement_timeout: ", data.statementTimeout, highlight);
                applyTimeoutLabel(idleLabel, "idle_in_tx: ", data.idleTimeout, highlight);
                messageLabel.setText("");
                messageLabel.setForeground(defaultForeground);
                messageLabel.setToolTipText(null);
                refreshButton.setToolTipText(
                    "이 SQL 에디터 세션의 Role·timeout 값을 다시 읽습니다 (마지막 갱신 "
                        + LocalTime.now().format(TIME_FORMAT) + ")"
                );
            }
            case TRANSACTION_ABORTED -> {
                clearValues();
                messageLabel.setText("[" + TRANSACTION_ABORTED_TEXT + "]");
                messageLabel.setForeground(highlight);
                messageLabel.setToolTipText(
                    "현재 트랜잭션이 aborted 상태(25P02)라 세션 설정을 조회할 수 없습니다. "
                        + "DBeaver의 롤백 버튼으로 직접 ROLLBACK 하세요. "
                        + "(상태 바는 임의로 ROLLBACK/COMMIT 하지 않습니다)"
                );
            }
            case UNAVAILABLE -> {
                clearValues();
                messageLabel.setText("[조회 불가] " + data.message);
                messageLabel.setForeground(highlight);
                messageLabel.setToolTipText(data.message);
            }
        }
        control.layout(true, true);
    }

    // UI thread only
    private void clearValues() {
        connectionLabel.setText("접속: -");
        roleLabel.setText("현재 Role: -");
        roleLabel.setFont(null);
        roleLabel.setForeground(defaultForeground);
        setLabelVisible(roleBadgeLabel, false);
        resetTimeoutLabel(lockLabel, "lock_timeout: ");
        resetTimeoutLabel(statementLabel, "statement_timeout: ");
        resetTimeoutLabel(idleLabel, "idle_in_tx: ");
        messageLabel.setForeground(defaultForeground);
        messageLabel.setToolTipText(null);
    }

    // UI thread only
    private void resetTimeoutLabel(@NotNull Label label, @NotNull String prefix) {
        label.setText(prefix + "-");
        label.setFont(null);
        label.setForeground(defaultForeground);
    }

    // UI thread only
    private void applyTimeoutLabel(@NotNull Label label, @NotNull String prefix, @Nullable String value, @NotNull Color highlight) {
        label.setText(prefix + orDash(value));
        if (isNonZeroTimeout(value)) {
            label.setFont(boldFont);
            label.setForeground(highlight);
        } else {
            label.setFont(null);
            label.setForeground(defaultForeground);
        }
    }

    // UI thread only
    private void setLabelVisible(@NotNull Label label, boolean visible) {
        if (label.getVisible() != visible) {
            label.setVisible(visible);
            GridData gd = label.getLayoutData() instanceof GridData gridData ? gridData : null;
            if (gd != null) {
                gd.exclude = !visible;
            }
        }
    }

    @NotNull
    private static String orDash(@Nullable String value) {
        return value == null || value.isEmpty() ? "-" : value;
    }

    /**
     * PostgreSQL timeout GUC text (e.g. "0", "0ms", "5s", "1min 30s") - true only when it is a positive value.
     */
    static boolean isNonZeroTimeout(@Nullable String value) {
        if (value == null) {
            return false;
        }
        String text = value.trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return false;
        }
        StringBuilder number = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '.' || (c >= '0' && c <= '9')) {
                number.append(c);
            } else {
                break;
            }
        }
        if (number.length() == 0) {
            return true;
        }
        try {
            return Double.parseDouble(number.toString()) > 0d;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /**
     * Reflective access to pgjdbc's BaseConnection extension API
     * (no compile-time dependency on the PostgreSQL JDBC driver bundle).
     */
    private static final class PgConnectionAccess {
        private static final String BASE_CONNECTION_CLASS = "org.postgresql.core.BaseConnection";

        private final Object baseConnection;
        private final Method getTransactionStateMethod;
        private final Method execSqlQueryMethod;

        private PgConnectionAccess(@NotNull Object baseConnection, @NotNull Method getTransactionStateMethod, @NotNull Method execSqlQueryMethod) {
            this.baseConnection = baseConnection;
            this.getTransactionStateMethod = getTransactionStateMethod;
            this.execSqlQueryMethod = execSqlQueryMethod;
        }

        @Nullable
        static PgConnectionAccess open(@NotNull Connection connection) {
            try {
                Class<?> baseConnectionClass = Class.forName(BASE_CONNECTION_CLASS);
                Object base = null;
                if (baseConnectionClass.isInstance(connection)) {
                    base = connection;
                } else if (connection.isWrapperFor(baseConnectionClass)) {
                    base = connection.unwrap(baseConnectionClass);
                }
                if (base == null) {
                    return null;
                }
                Method stateMethod = baseConnectionClass.getMethod("getTransactionState");
                Method queryMethod = baseConnectionClass.getMethod("execSQLQuery", String.class);
                return new PgConnectionAccess(base, stateMethod, queryMethod);
            } catch (Throwable e) {
                log.debug("pgjdbc BaseConnection API is not available, using standard JDBC", e);
                return null;
            }
        }

        @Nullable
        String getTransactionState() {
            try {
                Object state = getTransactionStateMethod.invoke(baseConnection);
                return state == null ? null : state.toString();
            } catch (Throwable e) {
                return null;
            }
        }

        @NotNull
        ResultSet execQuery(@NotNull String sql) throws SQLException {
            try {
                Object result = execSqlQueryMethod.invoke(baseConnection, sql);
                if (result instanceof ResultSet resultSet) {
                    return resultSet;
                }
                throw new SQLException("execSQLQuery returned no result set");
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof SQLException sqlException) {
                    throw sqlException;
                }
                throw new SQLException(cause == null ? e.toString() : cause.getMessage(), cause);
            } catch (IllegalAccessException e) {
                throw new SQLException(e);
            }
        }
    }

    /**
     * Value object with one snapshot of the session status.
     */
    private static final class SessionStatusData {
        enum Kind { VALUES, TRANSACTION_ABORTED, UNAVAILABLE }

        final Kind kind;
        @Nullable final String sessionUser;
        @Nullable final String currentUser;
        @Nullable final String lockTimeout;
        @Nullable final String statementTimeout;
        @Nullable final String idleTimeout;
        final String message;

        private SessionStatusData(
            @NotNull Kind kind,
            @Nullable String sessionUser,
            @Nullable String currentUser,
            @Nullable String lockTimeout,
            @Nullable String statementTimeout,
            @Nullable String idleTimeout,
            @NotNull String message
        ) {
            this.kind = kind;
            this.sessionUser = sessionUser;
            this.currentUser = currentUser;
            this.lockTimeout = lockTimeout;
            this.statementTimeout = statementTimeout;
            this.idleTimeout = idleTimeout;
            this.message = message;
        }

        static SessionStatusData values(
            @Nullable String sessionUser,
            @Nullable String currentUser,
            @Nullable String lockTimeout,
            @Nullable String statementTimeout,
            @Nullable String idleTimeout
        ) {
            return new SessionStatusData(Kind.VALUES, sessionUser, currentUser, lockTimeout, statementTimeout, idleTimeout, "");
        }

        static SessionStatusData transactionAborted() {
            return new SessionStatusData(Kind.TRANSACTION_ABORTED, null, null, null, null, null, TRANSACTION_ABORTED_TEXT);
        }

        static SessionStatusData unavailable(@NotNull String message) {
            return new SessionStatusData(Kind.UNAVAILABLE, null, null, null, null, null, message);
        }
    }
}
