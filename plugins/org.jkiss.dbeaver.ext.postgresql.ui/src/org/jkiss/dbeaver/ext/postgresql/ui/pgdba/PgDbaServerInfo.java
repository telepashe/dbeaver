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
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCResultSet;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCSession;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCStatement;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

/**
 * Server capability probe for RDS for PostgreSQL / Aurora PostgreSQL (master user + rds_superuser).
 */
public final class PgDbaServerInfo {

    public PostgreDataSource dataSource;
    public PostgreDatabase database;
    public String databaseName = "";
    public String userName = "";
    public String serverAddr = "";
    public String serverVersion = "";
    /** Local time when this snapshot was probed (so the header can show how fresh the numbers are). */
    public String probedAt = "";
    public int versionNum;
    public boolean inRecovery;
    public boolean txReadOnly;
    public boolean defaultReadOnly;
    public boolean aurora;
    public boolean rds;
    public String auroraVersion = "";
    public int maxConnections;
    public int reservedConnections;
    public int currentConnections;
    public int activeCount;
    public int idleCount;
    public int idleInTxCount;
    public int waitingCount;
    public String trackFunctions = "none";
    public Timestamp statsReset;
    public double observedDays;
    public boolean hasPgStatStatements;
    public boolean hasAuroraStatStatements;
    public boolean hasPgStatStatementsInfo;
    public boolean hasPgstattuple;
    public boolean hasProgressCreateIndex;
    public boolean hasWaitStart;
    public int freezeMaxAge = 200000000;
    public long datfrozenxidAge;
    public String logicalReplication = "";

    public boolean isWriter() {
        return !inRecovery;
    }

    public boolean isLastScanColumnsSupported() {
        return versionNum >= 160000;
    }

    @NotNull
    public String getPlatformLabel() {
        if (aurora) {
            return auroraVersion.isEmpty() ? "Aurora" : "Aurora " + auroraVersion;
        }
        if (rds) {
            return "RDS";
        }
        return "PostgreSQL";
    }

    @NotNull
    public String getRoleLabel() {
        return inRecovery ? "Reader (recovery)" : "Writer";
    }

    @NotNull
    public String getConnectionSaturationLabel() {
        if (maxConnections <= 0) {
            return String.format("세션 연결 ? / ? · active %d / idle %d", activeCount, idleCount);
        }
        double pct = 100.0 * currentConnections / maxConnections;
        return String.format("세션 연결 %d / %d (%.1f%%) · active %d / idle %d",
            currentConnections, maxConnections, pct, activeCount, idleCount);
    }

    @NotNull
    public String getStatsObservationLabel() {
        if (statsReset == null) {
            return "stats_reset 없음 (통계 기간 불명)";
        }
        return "stats_reset " + PgDbaSql.formatTimestamp(statsReset) + " · 관측 " + String.format("%.1f일", observedDays);
    }

    public double getXidAgePercent() {
        return freezeMaxAge <= 0 ? 0 : 100.0 * datfrozenxidAge / freezeMaxAge;
    }

    @NotNull
    public static PgDbaServerInfo probe(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PostgreDataSource dataSource,
        @NotNull PostgreDatabase database,
        @NotNull PgDbaQueryService.DbSession dbSession
    ) throws DBException {
        PgDbaServerInfo info = new PgDbaServerInfo();
        info.dataSource = dataSource;
        info.database = database;
        info.probedAt = PgDbaSql.nowText();

        String mainSql = "SELECT current_database() AS db_name,\n"
            + "       current_user AS db_user,\n"
            + "       coalesce(inet_server_addr()::text, 'local') AS server_addr,\n"
            + "       current_setting('server_version') AS server_version,\n"
            + "       current_setting('server_version_num')::int AS version_num,\n"
            + "       pg_is_in_recovery() AS in_recovery,\n"
            + "       current_setting('transaction_read_only') AS tx_ro,\n"
            + "       current_setting('default_transaction_read_only') AS def_ro,\n"
            + "       (SELECT setting FROM pg_settings WHERE name = 'max_connections')::int AS max_conn,\n"
            + "       (SELECT setting FROM pg_settings WHERE name = 'superuser_reserved_connections')::int AS reserved_conn,\n"
            + "       (SELECT setting FROM pg_settings WHERE name = 'autovacuum_freeze_max_age')::int AS freeze_max_age,\n"
            + "       (SELECT setting FROM pg_settings WHERE name = 'track_functions') AS track_functions,\n"
            + "       (SELECT setting FROM pg_settings WHERE name = 'rds.logical_replication') AS logical_replication,\n"
            + "       to_regprocedure('aurora_version()') IS NOT NULL AS is_aurora,\n"
            + "       to_regprocedure('aurora_stat_statements(boolean)') IS NOT NULL AS has_aurora_stat_statements,\n"
            + "       to_regclass('pg_stat_statements') IS NOT NULL AS has_pg_stat_statements,\n"
            + "       to_regclass('pg_stat_statements_info') IS NOT NULL AS has_pgss_info,\n"
            + "       to_regprocedure('pgstattuple_approx(regclass)') IS NOT NULL AS has_pgstattuple,\n"
            + "       to_regclass('pg_stat_progress_create_index') IS NOT NULL AS has_progress_ci,\n"
            + "       EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid = 'pg_locks'::regclass AND attname = 'waitstart' AND NOT attisdropped) AS has_waitstart,\n"
            + "       EXISTS (SELECT 1 FROM pg_settings WHERE name LIKE 'rds.%') AS is_rds,\n"
            + "       age((SELECT datfrozenxid FROM pg_database WHERE datname = current_database())) AS datfrozenxid_age\n"
            + "FROM pg_catalog.pg_settings LIMIT 1";

        PgDbaQueryService.Table table = dbSession.query(mainSql, PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
        if (table.rowCount() == 0) {
            throw new DBException("서버 정보를 읽지 못했습니다.");
        }
        info.databaseName = table.getString(0, "db_name");
        info.userName = table.getString(0, "db_user");
        info.serverAddr = table.getString(0, "server_addr");
        info.serverVersion = table.getString(0, "server_version");
        info.versionNum = (int) table.getLong(0, "version_num");
        info.inRecovery = table.getBoolean(0, "in_recovery");
        info.txReadOnly = "on".equalsIgnoreCase(table.getString(0, "tx_ro"));
        info.defaultReadOnly = "on".equalsIgnoreCase(table.getString(0, "def_ro"));
        info.maxConnections = (int) table.getLong(0, "max_conn");
        info.reservedConnections = (int) table.getLong(0, "reserved_conn");
        info.freezeMaxAge = (int) table.getLong(0, "freeze_max_age");
        info.trackFunctions = table.getString(0, "track_functions");
        info.logicalReplication = table.getStringOrNull(0, "logical_replication") == null ? "" : table.getString(0, "logical_replication");
        info.aurora = table.getBoolean(0, "is_aurora");
        info.hasAuroraStatStatements = table.getBoolean(0, "has_aurora_stat_statements");
        info.hasPgStatStatements = table.getBoolean(0, "has_pg_stat_statements");
        info.hasPgStatStatementsInfo = table.getBoolean(0, "has_pgss_info");
        info.hasPgstattuple = table.getBoolean(0, "has_pgstattuple");
        info.hasProgressCreateIndex = table.getBoolean(0, "has_progress_ci");
        info.hasWaitStart = table.getBoolean(0, "has_waitstart");
        info.rds = table.getBoolean(0, "is_rds") || info.aurora;
        info.datfrozenxidAge = table.getLong(0, "datfrozenxid_age");
        if (info.freezeMaxAge <= 0) {
            info.freezeMaxAge = 200000000;
        }

        // optional probes (ignore errors)
        try {
            PgDbaQueryService.Table conn = dbSession.query(
                "SELECT count(*) AS total,\n"
                    + "       count(*) FILTER (WHERE state = 'active') AS active,\n"
                    + "       count(*) FILTER (WHERE state = 'idle') AS idle,\n"
                    + "       count(*) FILTER (WHERE state LIKE 'idle in transaction%') AS idle_tx,\n"
                    + "       count(*) FILTER (WHERE wait_event_type = 'Lock') AS waiting\n"
                    + "FROM pg_catalog.pg_stat_activity",
                PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
            if (conn.rowCount() > 0) {
                info.currentConnections = (int) conn.getLong(0, "total");
                info.activeCount = (int) conn.getLong(0, "active");
                info.idleCount = (int) conn.getLong(0, "idle");
                info.idleInTxCount = (int) conn.getLong(0, "idle_tx");
                info.waitingCount = (int) conn.getLong(0, "waiting");
            }
        } catch (DBException ignored) {
            // keep defaults
        }
        try {
            PgDbaQueryService.Table dbStat = dbSession.query(
                "SELECT stats_reset FROM pg_catalog.pg_stat_database WHERE datname = current_database()",
                PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
            if (dbStat.rowCount() > 0) {
                Object value = dbStat.get(0, "stats_reset");
                if (value instanceof Timestamp ts) {
                    info.statsReset = ts;
                    Instant reset = ts.toInstant();
                    info.observedDays = Math.max(0, (System.currentTimeMillis() - reset.toEpochMilli()) / 86400000.0);
                }
            }
        } catch (DBException ignored) {
            // keep defaults
        }
        if (info.aurora && info.hasAuroraStatStatements) {
            try {
                PgDbaQueryService.Table ver = dbSession.query("SELECT aurora_version() AS v", PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                if (ver.rowCount() > 0) {
                    info.auroraVersion = ver.getString(0, "v");
                }
            } catch (DBException ignored) {
                // keep defaults
            }
        }
        return info;
    }

    /**
     * Minimal probe for contexts that only need a couple of flags (used by dialogs).
     */
    @Nullable
    public static String queryString(@NotNull PgDbaQueryService.DbSession session, @NotNull String sql) {
        try {
            PgDbaQueryService.Table table = session.query(sql, PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
            if (table.rowCount() > 0) {
                Object value = table.get(0, 0);
                return value == null ? null : String.valueOf(value);
            }
        } catch (DBException ignored) {
            // ignore
        }
        return null;
    }

    @NotNull
    public static String currentDateTimeSql(@NotNull PgDbaQueryService.DbSession session) {
        try (JDBCStatement statement = session.getSession().createStatement();
             JDBCResultSet rs = statement.executeQuery("SELECT to_char(now(), 'YYYY-MM-DD HH24:MI:SS TZ')")) {
            if (rs.next()) {
                return rs.getString(1);
            }
        } catch (SQLException | RuntimeException ignored) {
            // ignore
        }
        return PgDbaSql.nowText();
    }

    @NotNull
    public static String serverTimeLabel(@NotNull PgDbaQueryService.DbSession session) {
        return currentDateTimeSql(session);
    }
}
