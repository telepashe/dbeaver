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
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Local JSON snapshot of cumulative statistics (tables / functions / roles) used for delta based
 * "unused object" audit without installing anything into the database.
 */
public final class PgDbaSnapshot {

    public int schemaVersion = 1;
    public String capturedAt = "";
    public String connId = "";
    public String connectionName = "";
    public String database = "";
    public String userName = "";
    public int versionNum;
    public boolean aurora;
    public boolean inRecovery;
    public String statsReset = "";
    public double observedForDays;
    public String trackFunctions = "";
    public boolean hasLastScanCols;
    public List<TableStat> tables = new ArrayList<>();
    public List<FunctionStat> functions = new ArrayList<>();
    public List<RoleStat> roles = new ArrayList<>();
    public List<String> activeUsers = new ArrayList<>();

    public static final class TableStat {
        public long oid;
        public String schema = "";
        public String name = "";
        public String relkind = "";
        public String owner = "";
        public long sizeBytes;
        public boolean isExtension;
        public long seqScan;
        public long idxScan;
        public long ins;
        public long upd;
        public long del;
        public long nLiveTup;
        public long nDeadTup;
        public String lastSeqScan = "";
        public String lastIdxScan = "";
        public String lastAutovacuum = "";
        public String lastAutoanalyze = "";
        public String acl = "";

        public long totalAccess() {
            return seqScan + idxScan + ins + upd + del;
        }

        public String qualifiedName() {
            return schema + "." + name;
        }
    }

    public static final class FunctionStat {
        public long oid;
        public String schema = "";
        public String name = "";
        public String identityArgs = "";
        public String language = "";
        public String kind = "f";
        public String owner = "";
        public boolean hasStats;
        public long calls;
        public double totalTimeMs;
        public double selfTimeMs;
        public boolean isExtension;
        public boolean securityDefiner;
        public String acl = "";

        public String qualifiedName() {
            return schema + "." + name + "(" + identityArgs + ")";
        }
    }

    public static final class RoleStat {
        public String name = "";
        public String validUntil = "";
        public boolean canLogin;
    }

    /**
     * Captures the current statistics via the given (isolated) session.
     */
    @NotNull
    public static PgDbaSnapshot capture(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PgDbaServerInfo info,
        @NotNull PgDbaQueryService.DbSession session,
        @NotNull String connId,
        @NotNull String connName,
        int timeoutMs
    ) throws DBException {
        PgDbaSnapshot snapshot = new PgDbaSnapshot();
        snapshot.capturedAt = PgDbaSql.nowIso();
        snapshot.connId = connId;
        snapshot.connectionName = connName;
        snapshot.database = info.databaseName;
        snapshot.userName = info.userName;
        snapshot.versionNum = info.versionNum;
        snapshot.aurora = info.aurora;
        snapshot.inRecovery = info.inRecovery;
        snapshot.statsReset = PgDbaSql.formatTimestamp(info.statsReset);
        snapshot.observedForDays = info.observedDays;
        snapshot.trackFunctions = info.trackFunctions == null ? "" : info.trackFunctions;
        snapshot.hasLastScanCols = info.isLastScanColumnsSupported();

        String lastScanCols = info.isLastScanColumnsSupported()
            ? "st.last_seq_scan, st.last_idx_scan"
            : "NULL::timestamptz AS last_seq_scan, NULL::timestamptz AS last_idx_scan";
        PgDbaQueryService.Table tables = session.query(
            "SELECT c.oid::bigint AS oid, n.nspname AS schema_name, c.relname AS name, c.relkind::text AS relkind,\n"
                + "       pg_get_userbyid(c.relowner) AS owner, pg_total_relation_size(c.oid) AS size_bytes,\n"
                + "       EXISTS (SELECT 1 FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e') AS is_extension,\n"
                + "       coalesce(st.seq_scan, 0) AS seq_scan, coalesce(st.idx_scan, 0) AS idx_scan,\n"
                + "       coalesce(st.n_tup_ins, 0) AS ins, coalesce(st.n_tup_upd, 0) AS upd, coalesce(st.n_tup_del, 0) AS del,\n"
                + "       coalesce(st.n_live_tup, 0) AS n_live_tup, coalesce(st.n_dead_tup, 0) AS n_dead_tup,\n"
                + "       " + lastScanCols + ", st.last_autovacuum, st.last_autoanalyze, coalesce(c.relacl::text, '') AS acl\n"
                + "FROM pg_catalog.pg_class c\n"
                + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                + "LEFT JOIN pg_catalog.pg_stat_user_tables st ON st.relid = c.oid\n"
                + "WHERE c.relkind IN ('r', 'm', 'p')\n"
                + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema')\n"
                + "  AND n.nspname !~ '^pg_toast'\n"
                + "  AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e')\n"
                + "ORDER BY pg_total_relation_size(c.oid) DESC",
            timeoutMs);
        for (int r = 0; r < tables.rowCount(); r++) {
            TableStat stat = new TableStat();
            stat.oid = tables.getLong(r, "oid");
            stat.schema = tables.getString(r, "schema_name");
            stat.name = tables.getString(r, "name");
            stat.relkind = tables.getString(r, "relkind");
            stat.owner = tables.getString(r, "owner");
            stat.sizeBytes = tables.getLong(r, "size_bytes");
            stat.isExtension = tables.getBoolean(r, "is_extension");
            stat.seqScan = tables.getLong(r, "seq_scan");
            stat.idxScan = tables.getLong(r, "idx_scan");
            stat.ins = tables.getLong(r, "ins");
            stat.upd = tables.getLong(r, "upd");
            stat.del = tables.getLong(r, "del");
            stat.nLiveTup = tables.getLong(r, "n_live_tup");
            stat.nDeadTup = tables.getLong(r, "n_dead_tup");
            stat.lastSeqScan = PgDbaSql.formatTimestamp(tables.get(r, "last_seq_scan"));
            stat.lastIdxScan = PgDbaSql.formatTimestamp(tables.get(r, "last_idx_scan"));
            stat.lastAutovacuum = PgDbaSql.formatTimestamp(tables.get(r, "last_autovacuum"));
            stat.lastAutoanalyze = PgDbaSql.formatTimestamp(tables.get(r, "last_autoanalyze"));
            stat.acl = tables.getString(r, "acl");
            snapshot.tables.add(stat);
        }

        PgDbaQueryService.Table functions = session.query(
            "SELECT p.oid::bigint AS oid, n.nspname AS schema_name, p.proname AS name,\n"
                + "       pg_get_function_identity_arguments(p.oid) AS identity_args, l.lanname AS language, p.prokind::text AS kind,\n"
                + "       pg_get_userbyid(p.proowner) AS owner, (s.funcid IS NOT NULL) AS has_stats,\n"
                + "       coalesce(s.calls, 0) AS calls, coalesce(s.total_time, 0) AS total_time, coalesce(s.self_time, 0) AS self_time,\n"
                + "       EXISTS (SELECT 1 FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_proc'::regclass AND d.objid = p.oid AND d.deptype = 'e') AS is_extension,\n"
                + "       p.prosecdef AS security_definer, coalesce(p.proacl::text, '') AS acl\n"
                + "FROM pg_catalog.pg_proc p\n"
                + "JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace\n"
                + "JOIN pg_catalog.pg_language l ON l.oid = p.prolang\n"
                + "LEFT JOIN pg_catalog.pg_stat_user_functions s ON s.funcid = p.oid\n"
                + "WHERE n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                + "  AND p.prokind IN ('f', 'p')\n"
                + "  AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_proc'::regclass AND d.objid = p.oid AND d.deptype = 'e')\n"
                + "ORDER BY n.nspname, p.proname, p.oid",
            timeoutMs);
        for (int r = 0; r < functions.rowCount(); r++) {
            FunctionStat stat = new FunctionStat();
            stat.oid = functions.getLong(r, "oid");
            stat.schema = functions.getString(r, "schema_name");
            stat.name = functions.getString(r, "name");
            stat.identityArgs = functions.getString(r, "identity_args");
            stat.language = functions.getString(r, "language");
            stat.kind = functions.getString(r, "kind");
            stat.owner = functions.getString(r, "owner");
            stat.hasStats = functions.getBoolean(r, "has_stats");
            stat.calls = functions.getLong(r, "calls");
            stat.totalTimeMs = functions.getDouble(r, "total_time");
            stat.selfTimeMs = functions.getDouble(r, "self_time");
            stat.isExtension = functions.getBoolean(r, "is_extension");
            stat.securityDefiner = functions.getBoolean(r, "security_definer");
            stat.acl = functions.getString(r, "acl");
            snapshot.functions.add(stat);
        }

        try {
            PgDbaQueryService.Table roles = session.query(
                "SELECT rolname, rolcanlogin, coalesce(rolvaliduntil::text, '') AS valid_until\n"
                    + "FROM pg_catalog.pg_roles\n"
                    + "WHERE rolname NOT LIKE 'pg\\_%' AND rolname <> 'rdsadmin'",
                timeoutMs);
            for (int r = 0; r < roles.rowCount(); r++) {
                RoleStat role = new RoleStat();
                role.name = roles.getString(r, "rolname");
                role.canLogin = roles.getBoolean(r, "rolcanlogin");
                role.validUntil = roles.getString(r, "valid_until");
                snapshot.roles.add(role);
            }
        } catch (DBException e) {
            // optional
        }
        try {
            PgDbaQueryService.Table users = session.query(
                "SELECT DISTINCT usename FROM pg_catalog.pg_stat_activity WHERE usename IS NOT NULL ORDER BY 1",
                timeoutMs);
            for (int r = 0; r < users.rowCount(); r++) {
                snapshot.activeUsers.add(users.getString(r, "usename"));
            }
        } catch (DBException e) {
            // optional
        }
        return snapshot;
    }

    // ------------------------------------------------------------- comparison

    public static final String GRADE_A = "A · 미사용(청정)";
    public static final String GRADE_B = "B · 윈도우 내 조용";
    public static final String GRADE_USED = "사용 중";
    public static final String GRADE_UNKNOWN = "판정 불가";

    public static final class TableGrade {
        public TableStat stat;
        public String grade = GRADE_UNKNOWN;
        public String reason = "";
        public long dSeq;
        public long dIdx;
        public long dIns;
        public long dUpd;
        public long dDel;
        public double observedDays;
    }

    public static final class FunctionGrade {
        public FunctionStat stat;
        public String grade = GRADE_UNKNOWN;
        public String reason = "";
        public long dCalls;
        public double observedDays;
    }

    public static final class Comparison {
        public final List<TableGrade> tables = new ArrayList<>();
        public final List<FunctionGrade> functions = new ArrayList<>();
        public double observedDays;
        public boolean reader;
        public String baselineAt = "";
        public String latestAt = "";
        public int snapshotCount;
        public String unresolvedReason = "";
    }

    /**
     * Compares the latest snapshot with the earliest snapshot that shares the same stats_reset baseline.
     */
    @NotNull
    public static Comparison compare(@NotNull List<PgDbaSnapshot> snapshots, int minObserveDays) {
        Comparison result = new Comparison();
        result.snapshotCount = snapshots.size();
        if (snapshots.isEmpty()) {
            result.unresolvedReason = "저장된 스냅샷이 없습니다.";
            return result;
        }
        PgDbaSnapshot latest = snapshots.get(snapshots.size() - 1);
        result.latestAt = latest.capturedAt;
        result.reader = latest.inRecovery;
        result.baselineAt = latest.capturedAt;

        PgDbaSnapshot baseline = latest;
        for (PgDbaSnapshot candidate : snapshots) {
            if (!candidate.inRecovery && candidate.statsReset.equals(latest.statsReset)) {
                baseline = candidate;
                break;
            }
        }
        result.baselineAt = baseline.capturedAt;

        Instant baseInstant = PgDbaSql.parseIso(baseline.capturedAt);
        Instant latestInstant = PgDbaSql.parseIso(latest.capturedAt);
        double deltaDays = 0;
        if (baseInstant != null && latestInstant != null) {
            deltaDays = Math.max(0, Duration.between(baseInstant, latestInstant).toMinutes() / 1440.0);
        }
        double effectiveDays = Math.min(deltaDays, Math.max(0, latest.observedForDays));
        if (baseline == latest) {
            effectiveDays = Math.min(effectiveDays, Math.max(0, latest.observedForDays));
        }
        result.observedDays = effectiveDays;

        String globalReason = "";
        if (latest.inRecovery) {
            globalReason = "Reader(복구 중) 스냅샷 — 인스턴스별 통계라 미사용 판정 불가 (Writer에서 캡처)";
        } else if (baseline == latest) {
            globalReason = snapshots.size() > 1
                ? "stats_reset이 바뀌어(또는 이전 스냅샷이 Reader라) 비교할 기준선 스냅샷이 없음 — 새 기준선부터 관측 필요"
                : "비교할 기준 스냅샷 없음 (기준선 스냅샷이 필요)";
        } else if (effectiveDays < minObserveDays) {
            globalReason = String.format("관측 기간 부족: %.1f일 (최소 %d일)", effectiveDays, minObserveDays);
        }
        result.unresolvedReason = globalReason;

        Map<Long, TableStat> baselineTables = new LinkedHashMap<>();
        for (TableStat stat : baseline.tables) {
            baselineTables.put(stat.oid, stat);
        }
        for (TableStat stat : latest.tables) {
            TableGrade grade = new TableGrade();
            grade.stat = stat;
            grade.observedDays = effectiveDays;
            TableStat base = baselineTables.get(stat.oid);
            if (base != null) {
                grade.dSeq = stat.seqScan - base.seqScan;
                grade.dIdx = stat.idxScan - base.idxScan;
                grade.dIns = stat.ins - base.ins;
                grade.dUpd = stat.upd - base.upd;
                grade.dDel = stat.del - base.del;
            } else {
                grade.dSeq = stat.seqScan;
                grade.dIdx = stat.idxScan;
                grade.dIns = stat.ins;
                grade.dUpd = stat.upd;
                grade.dDel = stat.del;
            }
            long delta = grade.dSeq + grade.dIdx + grade.dIns + grade.dUpd + grade.dDel;
            if (!globalReason.isEmpty()) {
                grade.grade = GRADE_UNKNOWN;
                grade.reason = globalReason;
            } else if (delta < 0) {
                grade.grade = GRADE_UNKNOWN;
                grade.reason = "카운터가 감소함 — 중간에 통계가 리셋됨 (새 기준선 필요)";
            } else if (delta > 0) {
                grade.grade = GRADE_USED;
                grade.reason = "관측 기간 증가: seq_scan " + grade.dSeq + " · idx_scan " + grade.dIdx
                    + " · DML " + (grade.dIns + grade.dUpd + grade.dDel);
            } else if (stat.totalAccess() == 0) {
                grade.grade = GRADE_A;
                grade.reason = "기준선·최신 모두 0 — 관측 시작부터 한 번도 사용되지 않음";
            } else {
                grade.grade = GRADE_B;
                grade.reason = "기준선 누적 " + base.totalAccess() + " → 최신 " + stat.totalAccess() + " (증가 0) — 이 기간에는 조용함";
            }
            result.tables.add(grade);
        }

        Map<Long, FunctionStat> baselineFunctions = new LinkedHashMap<>();
        for (FunctionStat stat : baseline.functions) {
            baselineFunctions.put(stat.oid, stat);
        }
        boolean trackNone = latest.trackFunctions == null || latest.trackFunctions.isEmpty() || "none".equalsIgnoreCase(latest.trackFunctions);
        boolean trackPl = "pl".equalsIgnoreCase(latest.trackFunctions);
        for (FunctionStat stat : latest.functions) {
            FunctionGrade grade = new FunctionGrade();
            grade.stat = stat;
            grade.observedDays = effectiveDays;
            FunctionStat base = baselineFunctions.get(stat.oid);
            long latestCalls = stat.hasStats ? stat.calls : 0;
            long baseCalls = base != null && base.hasStats ? base.calls : 0;
            grade.dCalls = latestCalls - baseCalls;
            String reason;
            if (!globalReason.isEmpty()) {
                grade.grade = GRADE_UNKNOWN;
                grade.reason = globalReason;
            } else if (trackNone) {
                grade.grade = GRADE_UNKNOWN;
                grade.reason = "track_functions=none — 함수 호출 통계가 수집되지 않음";
            } else if (trackPl && "sql".equalsIgnoreCase(stat.language)) {
                grade.grade = GRADE_UNKNOWN;
                grade.reason = "track_functions=pl — SQL 언어 함수는 추적 대상이 아님 (all 필요)";
            } else if ("p".equalsIgnoreCase(stat.kind)) {
                grade.grade = GRADE_UNKNOWN;
                grade.reason = "프로시저(prokind=p) — pg_stat_user_functions 추적 확인 필요";
            } else if (grade.dCalls < 0) {
                grade.grade = GRADE_UNKNOWN;
                grade.reason = "호출 수가 감소함 — 중간에 통계가 리셋됨";
            } else if (grade.dCalls > 0) {
                grade.grade = GRADE_USED;
                grade.reason = "관측 기간 호출 증가: +" + grade.dCalls;
            } else if (latestCalls == 0) {
                grade.grade = GRADE_A;
                grade.reason = "기준선·최신 모두 호출 0 (통계 엔트리 " + (stat.hasStats ? "있음" : "없음") + ")";
            } else {
                grade.grade = GRADE_B;
                grade.reason = "기준선 호출 " + baseCalls + " → 최신 " + latestCalls + " (증가 0) — 이 기간에는 조용함";
            }
            result.functions.add(grade);
        }
        return result;
    }
}
