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

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreExecutionContext;
import org.jkiss.dbeaver.model.exec.DBCExecutionPurpose;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCResultSet;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCSession;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCStatement;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;

import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Session and query helper for the PG DBA tools.
 * <p>
 * Every dashboard / maintenance operation runs on an isolated execution context (own physical connection)
 * in auto-commit mode, so monitoring queries never hold transactions and maintenance commands
 * (VACUUM, REINDEX CONCURRENTLY, ...) never mix with the user's SQL editor transaction.
 */
public final class PgDbaQueryService {

    private PgDbaQueryService() {
    }

    /**
     * Simple tabular result.
     */
    public static final class Table {
        private final List<String> columns;
        private final List<Object[]> rows;

        public Table(@NotNull List<String> columns, @NotNull List<Object[]> rows) {
            this.columns = columns;
            this.rows = rows;
        }

        @NotNull
        public List<String> getColumns() {
            return columns;
        }

        @NotNull
        public List<Object[]> getRows() {
            return rows;
        }

        public int rowCount() {
            return rows.size();
        }

        public int columnCount() {
            return columns.size();
        }

        @Nullable
        public Object get(int row, int col) {
            Object[] values = rows.get(row);
            if (values == null || col < 0 || col >= values.length) {
                return null;
            }
            return values[col];
        }

        @Nullable
        public Object get(int row, @NotNull String column) {
            int idx = columnIndex(column);
            return idx < 0 ? null : get(row, idx);
        }

        public int columnIndex(@NotNull String column) {
            for (int i = 0; i < columns.size(); i++) {
                if (columns.get(i).equalsIgnoreCase(column)) {
                    return i;
                }
            }
            return -1;
        }

        @NotNull
        public String getString(int row, @NotNull String column) {
            int idx = columnIndex(column);
            Object value = idx < 0 ? null : get(row, idx);
            return value == null ? "" : String.valueOf(value);
        }

        @Nullable
        public String getStringOrNull(int row, @NotNull String column) {
            int idx = columnIndex(column);
            Object value = idx < 0 ? null : get(row, idx);
            return value == null ? null : String.valueOf(value);
        }

        public long getLong(int row, @NotNull String column) {
            return PgDbaSql.parseLong(get(row, column), 0L);
        }

        public double getDouble(int row, @NotNull String column) {
            return PgDbaSql.parseDouble(get(row, column), 0d);
        }

        public boolean getBoolean(int row, @NotNull String column) {
            Object value = get(row, column);
            if (value instanceof Boolean b) {
                return b;
            }
            return value != null && ("t".equalsIgnoreCase(String.valueOf(value)) || "true".equalsIgnoreCase(String.valueOf(value)));
        }
    }

    public static final Table EMPTY = new Table(Collections.emptyList(), Collections.emptyList());

    /**
     * Isolated connection session (auto-commit).
     */
    public static final class DbSession implements AutoCloseable {
        private final PostgreExecutionContext context;
        private final JDBCSession session;
        private boolean closed;

        private DbSession(@NotNull PostgreExecutionContext context, @NotNull JDBCSession session) {
            this.context = context;
            this.session = session;
        }

        @NotNull
        public JDBCSession getSession() {
            return session;
        }

        public boolean isClosed() {
            return closed;
        }

        /**
         * Executes a SELECT with a short server-side statement_timeout.
         */
        @NotNull
        public Table query(@NotNull String sql) throws DBException {
            return query(sql, PgDbaConstants.DEFAULT_QUERY_TIMEOUT_MS);
        }

        @NotNull
        public Table query(@NotNull String sql, int timeoutMs) throws DBException {
            if (timeoutMs > 0) {
                setStatementTimeout(timeoutMs);
            }
            try (JDBCStatement statement = session.createStatement()) {
                if (timeoutMs > 0) {
                    statement.setQueryTimeout(Math.max(1, (timeoutMs + 999) / 1000));
                }
                try (JDBCResultSet resultSet = statement.executeQuery(sql)) {
                    ResultSetMetaData metaData = resultSet.getMetaData();
                    int count = metaData.getColumnCount();
                    List<String> columns = new ArrayList<>(count);
                    for (int i = 1; i <= count; i++) {
                        String label = metaData.getColumnLabel(i);
                        if (label == null || label.isEmpty()) {
                            label = metaData.getColumnName(i);
                        }
                        columns.add(label);
                    }
                    List<Object[]> rows = new ArrayList<>();
                    while (resultSet.next()) {
                        Object[] row = new Object[count];
                        for (int i = 1; i <= count; i++) {
                            row[i - 1] = resultSet.getObject(i);
                        }
                        rows.add(row);
                    }
                    return new Table(columns, rows);
                }
            } catch (SQLException e) {
                throw translate(e);
            } finally {
                if (timeoutMs > 0) {
                    clearStatementTimeout();
                }
            }
        }

        /**
         * Executes a single statement or a multi-statement script (BEGIN ... COMMIT, SET; ...;).
         * Returns the update count (or 0).
         */
        public int execute(@NotNull String sql, int queryTimeoutSeconds) throws DBException {
            try (JDBCStatement statement = session.createStatement()) {
                if (queryTimeoutSeconds > 0) {
                    statement.setQueryTimeout(queryTimeoutSeconds);
                }
                boolean hasResult = statement.execute(sql);
                drainResult(hasResult ? statement.getResultSet() : null);
                while (statement.getMoreResults()) {
                    drainResult(statement.getResultSet());
                }
                return Math.max(0, statement.getUpdateCount());
            } catch (SQLException e) {
                throw translate(e);
            }
        }

        private static void drainResult(@Nullable java.sql.ResultSet resultSet) throws SQLException {
            if (resultSet == null) {
                return;
            }
            try (resultSet) {
                while (resultSet.next()) {
                    // drain remaining rows of multi-statement results
                }
            }
        }

        private void setStatementTimeout(int timeoutMs) {
            try (JDBCStatement statement = session.createStatement()) {
                statement.execute("SET statement_timeout = " + timeoutMs);
            } catch (SQLException ignored) {
                // statement_timeout is a best-effort guard
            }
        }

        private void clearStatementTimeout() {
            try (JDBCStatement statement = session.createStatement()) {
                statement.execute("RESET statement_timeout");
            } catch (SQLException | RuntimeException ignored) {
                // ignore
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                session.close();
            } catch (RuntimeException ignored) {
                // ignore
            }
            try {
                context.close();
            } catch (RuntimeException ignored) {
                // ignore
            }
        }
    }

    @NotNull
    public static DbSession open(@NotNull DBRProgressMonitor monitor, @NotNull PostgreDatabase database, @NotNull String title)
        throws DBException
    {
        PostgreExecutionContext context = database.openIsolatedContext(monitor, "PG DBA: " + title, null);
        try {
            JDBCSession session = context.openSession(monitor, DBCExecutionPurpose.UTIL, "PG DBA: " + title);
            session.enableLogging(false);
            session.setAutoCommit(true);
            return new DbSession(context, session);
        } catch (Throwable e) {
            try {
                context.close();
            } catch (Throwable ignored) {
                // ignore
            }
            if (e instanceof DBException dbException) {
                throw dbException;
            }
            throw new DBException("PG DBA 세션을 열 수 없습니다: " + e.getMessage(), e);
        }
    }

    @NotNull
    public static Table queryOnce(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PostgreDatabase database,
        @NotNull String title,
        @NotNull String sql,
        int timeoutMs
    ) throws DBException {
        try (DbSession dbSession = open(monitor, database, title)) {
            return dbSession.query(sql, timeoutMs);
        }
    }

    public static int executeOnce(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PostgreDatabase database,
        @NotNull String title,
        @NotNull String sql,
        int queryTimeoutSeconds
    ) throws DBException {
        try (DbSession dbSession = open(monitor, database, title)) {
            return dbSession.execute(sql, queryTimeoutSeconds);
        }
    }

    @NotNull
    public static DBException translate(@NotNull SQLException e) {
        String state = e.getSQLState();
        String hint;
        if (state == null) {
            hint = "";
        } else {
            hint = switch (state) {
                case "57014" -> " — statement_timeout 초과 또는 사용자 취소";
                case "55P03" -> " — lock_timeout: 다른 세션이 대상 객체의 락을 잡고 있음";
                case "42501" -> " — 권한 부족 (RDS/Aurora에서는 master user + rds_superuser 권한 필요)";
                case "42P01" -> " — 객체/뷰가 없음 (확장 미설치 또는 버전 차이)";
                case "42703" -> " — 컬럼이 없음 (서버 버전 차이)";
                case "25001" -> " — 트랜잭션 블록 안에서 실행할 수 없는 명령";
                case "40P01" -> " — deadlock detected";
                default -> "";
            };
        }
        String message = e.getMessage() == null ? e.toString() : e.getMessage();
        return new DBException("SQL 오류 [" + (state == null ? "-" : state) + "]" + hint + "\n" + message, e);
    }

    @Nullable
    public static String sqlState(@Nullable Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                return sqlException.getSQLState();
            }
            current = current.getCause();
        }
        return null;
    }
}
