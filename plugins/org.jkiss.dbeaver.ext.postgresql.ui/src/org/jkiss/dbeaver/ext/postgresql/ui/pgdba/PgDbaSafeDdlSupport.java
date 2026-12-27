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
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Safe DDL Runner analysis: DDL classification, Squawk-style lint rules, lock / long transaction pre-check
 * and lock_timeout / statement_timeout wrapping (transactional vs session level for CONCURRENTLY/VACUUM).
 */
public final class PgDbaSafeDdlSupport {

    public enum WrapMode {
        TRANSACTIONAL,
        SESSION
    }

    public static final class LintItem {
        public final String severity;
        public final String rule;
        public final String message;
        public final String suggestion;

        public LintItem(@NotNull String severity, @NotNull String rule, @NotNull String message, @NotNull String suggestion) {
            this.severity = severity;
            this.rule = rule;
            this.message = message;
            this.suggestion = suggestion;
        }
    }

    public static final class Analysis {
        public final List<String> statements = new ArrayList<>();
        public final List<LintItem> lints = new ArrayList<>();
        public final List<String> targetTables = new ArrayList<>();
        public WrapMode mode = WrapMode.TRANSACTIONAL;
        public String wrappedSql = "";
        public int errorCount;
        public int warningCount;
        public int lockTimeoutMs = 2000;
        public int statementTimeoutMs = 60000;

        public boolean hasErrors() {
            return errorCount > 0;
        }
    }

    public static final class LockRow {
        public long pid;
        public String user = "";
        public String state = "";
        public String mode = "";
        public boolean granted;
        public String relation = "";
        public String xactAge = "";
        public String query = "";
    }

    private static final Pattern[] TABLE_PATTERNS = {
        Pattern.compile("(?i)\\bALTER\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?(?:ONLY\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bCREATE\\s+(?:UNIQUE\\s+)?INDEX\\s+(?:CONCURRENTLY\\s+)?(?:IF\\s+NOT\\s+EXISTS\\s+)?[\\w\"$.]+\\s+ON\\s+(?:ONLY\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bDROP\\s+INDEX\\s+(?:CONCURRENTLY\\s+)?(?:IF\\s+EXISTS\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bDROP\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bTRUNCATE\\s+(?:TABLE\\s+)?(?:ONLY\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bREINDEX\\s+(?:INDEX\\s+|TABLE\\s+|SCHEMA\\s+|DATABASE\\s+)?(?:CONCURRENTLY\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bVACUUM\\s+(?:\\([^)]*\\)\\s*)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bANALYZE\\s+(?:VERBOSE\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bCLUSTER\\s+(?:VERBOSE\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bCOMMENT\\s+ON\\s+TABLE\\s+([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bGRANT\\s+.+?\\s+ON\\s+(?:TABLE\\s+)?([\\w\"$.]+)"),
        Pattern.compile("(?i)\\bREVOKE\\s+.+?\\s+ON\\s+(?:TABLE\\s+)?([\\w\"$.]+)")
    };

    private PgDbaSafeDdlSupport() {
    }

    @NotNull
    public static String stripComments(@NotNull String sql) {
        return sql.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)--[^\\n]*", " ");
    }

    @NotNull
    public static Analysis analyze(@NotNull String script, int lockTimeoutMs, int statementTimeoutMs) {
        Analysis analysis = new Analysis();
        analysis.lockTimeoutMs = lockTimeoutMs;
        analysis.statementTimeoutMs = statementTimeoutMs;
        List<String> statements = PgDbaSql.splitStatements(script);
        analysis.statements.addAll(statements);
        if (statements.isEmpty()) {
            analysis.lints.add(new LintItem("ERROR", "empty", "실행할 SQL 문장이 없습니다.", "SQL 에디터에서 실행할 문장을 선택하거나 커서를 문장 위에 두세요."));
            analysis.errorCount++;
            return analysis;
        }
        String wholeUpper = PgDbaSql.oneLine(stripComments(script)).toUpperCase(Locale.ROOT);
        boolean scriptHasTxnControl = Pattern.compile("(?i)\\b(BEGIN|COMMIT|ROLLBACK)\\b").matcher(stripComments(script)).find();
        boolean hasConcurrently = wholeUpper.contains("CONCURRENTLY");
        if (hasConcurrently && scriptHasTxnControl) {
            analysis.lints.add(new LintItem("ERROR", "ban-concurrent-index-creation-in-transaction",
                "CONCURRENTLY 명령은 트랜잭션 블록 안에서 실행할 수 없습니다 (스크립트에 BEGIN/COMMIT 포함).",
                "스크립트에서 BEGIN/COMMIT을 제거하고 CONCURRENTLY 명령만 단독으로 실행하세요."));
            analysis.errorCount++;
        }
        Set<String> tables = new LinkedHashSet<>();
        boolean sessionMode = false;
        for (String stmt : statements) {
            String upper = PgDbaSql.oneLine(stripComments(stmt)).toUpperCase(Locale.ROOT);
            String raw = PgDbaSql.oneLine(stripComments(stmt));
            if (isSessionOnly(upper)) {
                sessionMode = true;
            }
            lintStatement(upper, raw, stmt, analysis, tbl -> tables.add(tbl));
            for (Pattern pattern : TABLE_PATTERNS) {
                Matcher matcher = pattern.matcher(stripComments(stmt));
                if (matcher.find() && isTableToken(matcher.group(1), pattern)) {
                    tables.add(matcher.group(1));
                }
            }
        }
        analysis.targetTables.addAll(tables);
        analysis.mode = sessionMode ? WrapMode.SESSION : WrapMode.TRANSACTIONAL;
        analysis.wrappedSql = buildWrappedSql(statements, analysis.mode, lockTimeoutMs, statementTimeoutMs);
        return analysis;
    }

    private interface TableSink {
        void accept(String table);
    }

    private static boolean isTableToken(String token, Pattern pattern) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        String upper = token.toUpperCase(Locale.ROOT);
        if (pattern.pattern().contains("VACUUM") || pattern.pattern().contains("ANALYZE")
            || pattern.pattern().contains("CLUSTER") || pattern.pattern().contains("REINDEX")) {
            // skip bare keywords / option words
            return !upper.equals("VERBOSE") && !upper.equals("ANALYZE") && !upper.equals("FULL")
                && !upper.equals("FREEZE") && !upper.equals("CONCURRENTLY") && !upper.equals("TABLE");
        }
        if (pattern.pattern().contains("GRANT") || pattern.pattern().contains("REVOKE")) {
            return !upper.equals("TABLE") && !upper.equals("ALL");
        }
        return true;
    }

    private static boolean isSessionOnly(@NotNull String upper) {
        if (upper.contains("CONCURRENTLY") && (upper.startsWith("CREATE ") || upper.startsWith("DROP INDEX") || upper.startsWith("REINDEX"))) {
            return true;
        }
        if (upper.startsWith("VACUUM")) {
            return true;
        }
        if (upper.startsWith("REINDEX") && upper.contains("CONCURRENTLY")) {
            return true;
        }
        return upper.startsWith("CREATE DATABASE") || upper.startsWith("DROP DATABASE")
            || upper.startsWith("ALTER SYSTEM") || upper.startsWith("CREATE TABLESPACE") || upper.startsWith("DROP TABLESPACE")
            || upper.startsWith("CREATE SUBSCRIPTION") || upper.startsWith("DROP SUBSCRIPTION")
            || upper.startsWith("ALTER SUBSCRIPTION");
    }

    private static void lintStatement(@NotNull String upper, @NotNull String raw, @NotNull String original, @NotNull Analysis analysis, @Nullable TableSink sink) {
        if (upper.isEmpty()) {
            return;
        }
        if ((upper.startsWith("CREATE INDEX") || upper.startsWith("CREATE UNIQUE INDEX") || upper.startsWith("CREATE INDEX CONCURRENTLY")
            || upper.startsWith("CREATE UNIQUE INDEX CONCURRENTLY"))
            && !upper.contains("CONCURRENTLY")) {
            add(analysis, "WARN", "require-concurrent-index-creation",
                "기존 테이블에 비동시성 CREATE INDEX — 인덱스 빌드가 끝날 때까지 쓰기(INSERT/UPDATE/DELETE)가 차단됩니다.",
                "-- CREATE INDEX CONCURRENTLY (트랜잭션 밖에서 실행, 실패 시 INVALID 인덱스가 남을 수 있음)");
        }
        if (upper.startsWith("REINDEX") && !upper.contains("CONCURRENTLY")) {
            add(analysis, "WARN", "require-concurrent-reindex",
                "REINDEX는 쓰기 락을 잡습니다. REINDEX ... CONCURRENTLY를 권장합니다.",
                "REINDEX INDEX|TABLE CONCURRENTLY ...");
        }
        if (upper.startsWith("VACUUM") && upper.contains("FULL")) {
            add(analysis, "WARN", "prefer-repack",
                "VACUUM FULL은 AccessExclusive 락 + 테이블 재작성(약 2배 공간)으로 서비스를 막습니다.",
                "pg_repack 확장 사용 권장 (RDS/Aurora 지원, 짧은 락, PK 필요, 여유 공간 필요)");
        }
        if (upper.startsWith("CLUSTER")) {
            add(analysis, "WARN", "prefer-repack",
                "CLUSTER는 AccessExclusive 락으로 테이블을 재작성합니다.",
                "유지보수 시간대에 실행하거나 pg_repack을 검토하세요.");
        }
        if (upper.startsWith("DROP ") || upper.contains(" DROP ")) {
            if (upper.startsWith("DROP TABLE") || upper.startsWith("DROP INDEX") || upper.startsWith("DROP SCHEMA")
                || upper.startsWith("DROP FUNCTION") || upper.startsWith("DROP VIEW") || upper.startsWith("DROP SEQUENCE")
                || upper.startsWith("DROP DATABASE")) {
                add(analysis, "ERROR", "ban-drop",
                    "DROP 문은 되돌릴 수 없습니다. CASCADE는 연쇄 삭제를 일으킵니다.",
                    "필요한 의존 객체(pg_depend)를 먼저 확인하고 백업 후 실행하세요. CASCADE 사용을 피하세요.");
            }
        }
        if (upper.contains("ALTER TABLE") && upper.contains(" DROP COLUMN")) {
            add(analysis, "ERROR", "ban-drop-column",
                "컬럼 DROP은 데이터와 컬럼 ACL/통계가 삭제되며 되돌릴 수 없습니다.",
                "먼저 컬럼을 사용하지 않는지 확인하고, 배포 전후 호환 기간을 두세요. 백업 필수.");
        }
        if (upper.startsWith("TRUNCATE")) {
            add(analysis, "ERROR", "ban-truncate",
                "TRUNCATE는 테이블 전체 데이터를 즉시 삭제하며 AccessExclusive 락을 잡습니다.",
                "정말 필요할 때만, 트랜잭션 안에서 실행 후 결과를 확인한 뒤 COMMIT 하세요.");
        }
        if (upper.contains(" ADD COLUMN") && upper.contains(" NOT NULL") && !upper.contains(" DEFAULT")) {
            add(analysis, "WARN", "adding-not-nullable-field",
                "DEFAULT 없는 NOT NULL 컬럼 추가 — 기존 행이 있으면 실패하거나 테이블 전체를 검사합니다.",
                "ADD COLUMN (nullable) → UPDATE로 채움 → CHECK (col IS NOT NULL) NOT VALID → VALIDATE CONSTRAINT → SET NOT NULL");
        }
        if (upper.contains(" ADD COLUMN") && upper.contains(" DEFAULT") && Pattern.compile("(?i)\\bDEFAULT\\s+[A-Z_][A-Z0-9_]*\\s*\\(").matcher(raw).find()) {
            add(analysis, "WARN", "adding-field-with-default-volatile",
                "함수(volatile) 기본값이 있는 컬럼 추가 — 테이블 재작성(rewrite)과 장시간 AccessExclusive 락을 유발할 수 있습니다.",
                "컬럼을 nullable로 추가하고 UPDATE로 채운 뒤 기본값을 SET DEFAULT 하세요.");
        }
        if (upper.contains(" SET NOT NULL")) {
            add(analysis, "WARN", "setting-not-nullable-field",
                "SET NOT NULL은 테이블 전체 스캔 + AccessExclusive 락입니다.",
                "ALTER TABLE t ADD CONSTRAINT c CHECK (col IS NOT NULL) NOT VALID; ALTER TABLE t VALIDATE CONSTRAINT c; ALTER TABLE t ALTER COLUMN col SET NOT NULL;");
        }
        if (upper.contains(" ADD CONSTRAINT") && upper.contains(" UNIQUE") && !upper.contains(" USING INDEX")) {
            add(analysis, "WARN", "disallowed-unique-constraint",
                "UNIQUE 제약을 바로 추가하면 인덱스 빌드 동안 쓰기가 차단됩니다.",
                "CREATE UNIQUE INDEX CONCURRENTLY ux_t_col ON t(col); ALTER TABLE t ADD CONSTRAINT ux_t_col UNIQUE USING INDEX ux_t_col;");
        }
        if (upper.contains(" ADD CONSTRAINT") && (upper.contains(" FOREIGN KEY") || upper.contains(" CHECK")) && !upper.contains(" NOT VALID")) {
            add(analysis, "WARN", "constraint-missing-not-valid",
                "FOREIGN KEY/CHECK 제약을 NOT VALID 없이 추가하면 기존 행 전체를 검사하며 락이 길어질 수 있습니다.",
                "ADD CONSTRAINT ... NOT VALID 로 먼저 추가한 뒤 ALTER TABLE ... VALIDATE CONSTRAINT 로 나눠 실행하세요.");
        }
        if (upper.contains(" ALTER COLUMN") && upper.contains(" TYPE")) {
            add(analysis, "WARN", "changing-column-type",
                "컬럼 타입 변경은 테이블 재작성과 인덱스 재생성을 유발할 수 있으며 AccessExclusive 락을 잡습니다.",
                "호환 타입인지 확인하고(예: varchar 길이 확대는 rewrite 없음), 필요하면 새 컬럼 + 백필 방식으로 전환하세요.");
        }
        if (upper.contains(" RENAME ") && (upper.contains("ALTER TABLE") || upper.contains("ALTER INDEX") || upper.contains("ALTER FUNCTION") || upper.contains("ALTER VIEW"))) {
            add(analysis, "WARN", "renaming",
                "이름 변경은 이 SQL이 끝나는 즉시 이전 이름을 사용하던 애플리케이션/뷰/함수를 깨뜨립니다.",
                "새 이름과 이전 이름을 함께 호환(뷰 별칭)하거나 애플리케이션 배포와 순서를 맞추세요.");
        }
        if ((upper.startsWith("DELETE ") && !upper.contains(" WHERE ")) || (upper.startsWith("UPDATE ") && !upper.contains(" WHERE "))) {
            add(analysis, "ERROR", "dangerous-dml-without-where",
                "WHERE 없는 UPDATE/DELETE — 테이블 전체를 수정/삭제합니다.",
                "WHERE 절을 추가하고, 트랜잭션 안에서 먼저 실행해 영향 행 수를 확인하세요.");
        }
        if (upper.startsWith("CREATE EXTENSION")) {
            add(analysis, "INFO", "extension",
                "확장 설치는 스키마 위치와 권한을 확인하세요 (public 설치 지양).",
                "CREATE SCHEMA IF NOT EXISTS extensions; CREATE EXTENSION ... SCHEMA extensions;");
        }
        if (upper.startsWith("ALTER SYSTEM") || upper.startsWith("ALTER ROLE") && upper.contains(" SET ")) {
            add(analysis, "INFO", "account-setting",
                "역할/시스템 설정 변경은 새 세션부터 적용됩니다 (RDS/Aurora 시스템 설정은 파라미터 그룹 사용).",
                "적용 범위(기존 세션/신규 세션)와 RDS 파라미터 그룹 변경 필요 여부를 확인하세요.");
        }
    }

    private static void add(@NotNull Analysis analysis, @NotNull String severity, @NotNull String rule, @NotNull String message, @NotNull String suggestion) {
        analysis.lints.add(new LintItem(severity, rule, message, suggestion));
        if ("ERROR".equals(severity)) {
            analysis.errorCount++;
        } else if ("WARN".equals(severity)) {
            analysis.warningCount++;
        }
    }

    @NotNull
    public static String buildWrappedSql(@NotNull List<String> statements, @NotNull WrapMode mode, int lockTimeoutMs, int statementTimeoutMs) {
        StringBuilder sql = new StringBuilder();
        String lockTimeout = formatTimeout(lockTimeoutMs);
        String statementTimeout = formatTimeout(statementTimeoutMs);
        if (mode == WrapMode.TRANSACTIONAL) {
            sql.append("BEGIN;\n");
            sql.append("SET LOCAL lock_timeout = '").append(lockTimeout).append("';\n");
            sql.append("SET LOCAL statement_timeout = '").append(statementTimeout).append("';\n");
            for (String statement : statements) {
                String trimmed = statement.trim();
                while (trimmed.endsWith(";")) {
                    trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
                }
                sql.append(trimmed).append(";\n");
            }
            sql.append("COMMIT;\n");
        } else {
            sql.append("SET lock_timeout = '").append(lockTimeout).append("';\n");
            sql.append("SET statement_timeout = '").append(statementTimeout).append("';\n");
            for (String statement : statements) {
                String trimmed = statement.trim();
                while (trimmed.endsWith(";")) {
                    trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
                }
                sql.append(trimmed).append(";\n");
            }
            sql.append("RESET statement_timeout;\n");
            sql.append("RESET lock_timeout;\n");
        }
        return sql.toString();
    }

    @NotNull
    public static String formatTimeout(int millis) {
        if (millis >= 60000 && millis % 60000 == 0) {
            return (millis / 60000) + "min";
        }
        if (millis >= 1000 && millis % 1000 == 0) {
            return (millis / 1000) + "s";
        }
        return millis + "ms";
    }

    /**
     * Pre-flight lock / long transaction check for the target relations (read-only).
     */
    @NotNull
    public static List<LockRow> checkLocks(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PgDbaTarget target,
        @NotNull List<String> tables
    ) throws DBException {
        List<LockRow> result = new ArrayList<>();
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "Safe DDL 사전 락 점검")) {
            if (!tables.isEmpty()) {
                StringBuilder targets = new StringBuilder();
                int limit = Math.min(tables.size(), 30);
                for (int i = 0; i < limit; i++) {
                    if (i > 0) {
                        targets.append(" UNION ");
                    }
                    targets.append("SELECT to_regclass(").append(PgDbaSql.quoteLiteral(tables.get(i))).append(") AS oid");
                }
                String sql = "WITH targets AS (" + targets + ")\n"
                    + "SELECT l.pid, coalesce(a.usename, '') AS usename, coalesce(a.state, '') AS state, coalesce(l.mode, '') AS mode,\n"
                    + "       l.granted, coalesce(c.relname, '') AS relation,\n"
                    + "       CASE WHEN a.xact_start IS NOT NULL THEN now() - a.xact_start END AS xact_age,\n"
                    + "       left(regexp_replace(coalesce(a.query, ''), '\\s+', ' ', 'g'), 200) AS query\n"
                    + "FROM pg_catalog.pg_locks l\n"
                    + "JOIN targets t ON t.oid = l.relation\n"
                    + "LEFT JOIN pg_catalog.pg_stat_activity a ON a.pid = l.pid\n"
                    + "LEFT JOIN pg_catalog.pg_class c ON c.oid = l.relation\n"
                    + "WHERE l.pid <> pg_backend_pid()\n"
                    + "  AND (NOT l.granted OR a.xact_start < now() - interval '1 minute' OR a.state LIKE 'idle in transaction%')\n"
                    + "ORDER BY l.granted, a.xact_start\n"
                    + "LIMIT 100";
                try {
                    PgDbaQueryService.Table table = session.query(sql, PgDbaConstants.LOCK_QUERY_TIMEOUT_MS);
                    for (int r = 0; r < table.rowCount(); r++) {
                        result.add(toLockRow(table, r));
                    }
                } catch (DBException e) {
                    // keep going with global check
                }
            }
            try {
                PgDbaQueryService.Table table = session.query(
                    "SELECT pid, coalesce(usename, '') AS usename, coalesce(state, '') AS state, '' AS mode, true AS granted, '' AS relation,\n"
                        + "       now() - xact_start AS xact_age,\n"
                        + "       left(regexp_replace(coalesce(query, ''), '\\s+', ' ', 'g'), 200) AS query\n"
                        + "FROM pg_catalog.pg_stat_activity\n"
                        + "WHERE pid <> pg_backend_pid() AND xact_start IS NOT NULL AND xact_start < now() - interval '1 minute'\n"
                        + "ORDER BY xact_start LIMIT 20",
                    PgDbaConstants.LOCK_QUERY_TIMEOUT_MS);
                for (int r = 0; r < table.rowCount(); r++) {
                    result.add(toLockRow(table, r));
                }
            } catch (DBException ignored) {
                // ignore
            }
        }
        return result;
    }

    @NotNull
    private static LockRow toLockRow(@NotNull PgDbaQueryService.Table table, int r) {
        LockRow row = new LockRow();
        row.pid = table.getLong(r, "pid");
        row.user = table.getString(r, "usename");
        row.state = table.getString(r, "state");
        row.mode = table.getString(r, "mode");
        row.granted = table.getBoolean(r, "granted");
        row.relation = table.getString(r, "relation");
        Object age = table.get(r, "xact_age");
        row.xactAge = age == null ? "" : String.valueOf(age);
        row.query = table.getString(r, "query");
        return row;
    }
}
