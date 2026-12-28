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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.model.app.DBPWorkspace;
import org.jkiss.dbeaver.runtime.DBWorkbench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Local (per DBeaver workspace) settings, snapshots, rollback scripts and cache for the PG DBA tools.
 * <p>
 * Everything is stored under {@code <workspace>/.dbeaver-pg-lite/}. Real passwords, internal host names and
 * e-mail domains are never compiled into the plugin: they live only in this local configuration file.
 */
public final class PgDbaLocalStore {

    private static final Log log = Log.getLog(PgDbaLocalStore.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** Default organization prefixes used when the local config has none. */
    public static final List<String> DEFAULT_ORG_PREFIXES = List.of("rf", "win");
    /** {prefix}, {id}, {team}, {name}, {email} */
    public static final String DEFAULT_COMMENT_TEMPLATE = "{team} {name} <{email}>";
    /**
     * {db}, {role} (quoted identifier), {roleLiteral} (single-quoted string literal), {password} and {comment}
     * (single-quoted string literals), {validDays}, {grantBlock}
     */
    public static final String DEFAULT_SQL_TEMPLATE =
        "-- 계정 발급 SQL (대상 DB: {db}) — 자동으로 실행되지 않았습니다. 내용을 확인한 뒤 SQL 에디터에서 직접 실행하세요.\n"
            + "CREATE ROLE {role} WITH LOGIN PASSWORD {password};\n"
            + "COMMENT ON ROLE {role} IS {comment};\n"
            + "DO $$\n"
            + "BEGIN\n"
            + "    EXECUTE format('ALTER ROLE %I VALID UNTIL %L', {roleLiteral}, now() + interval '{validDays} days');\n"
            + "END\n"
            + "$$;\n"
            + "{grantBlock}";

    private PgDbaLocalStore() {
    }

    /**
     * Account issuer settings kept in {@code account-issuer-config.json}.
     */
    public static final class IssuerConfig {
        public List<String> orgPrefixes = new ArrayList<>(DEFAULT_ORG_PREFIXES);
        public String emailDomain = "example.com";
        /** {prefix}, {id}, {domain} */
        public String emailPattern = "{prefix}.{id}@{domain}";
        /** {prefix}, {id} */
        public String rolePattern = "{prefix}_{id}";
        public String defaultPassword = "";
        public int defaultValidDays = 90;
        public String defaultTeam = "";
        public String serviceName = "";
        public String consoleUrl = "";
        /** COMMENT ON ROLE 문구 양식 — {prefix}, {id}, {team}, {name}, {email} */
        public String commentTemplate = DEFAULT_COMMENT_TEMPLATE;
        /** 계정 발급 SQL 전체 템플릿 — {db}, {role}, {roleLiteral}, {password}, {comment}, {validDays}, {grantBlock} */
        public String sqlTemplate = DEFAULT_SQL_TEMPLATE;
        public String guideTemplate =
            "안녕하세요 {name}님,\n\n"
                + "{service} 계정이 발급되었습니다.\n\n"
                + "- 계정(아이디): {id}\n"
                + "- 이메일: {email}\n"
                + "- 초기 비밀번호: {password}\n"
                + "- 유효기간: {valid_days}일 (기간이 지나면 접속할 수 없습니다)\n"
                + "- 소속/팀: {team}\n\n"
                + "보안을 위해 최초 로그인 후 비밀번호를 반드시 변경해 주세요.\n"
                + "접속 정보는 사내 보안 정책에 따라 안전하게 보관해 주세요.\n";
        /** Automatic snapshot capture once a day when the dashboard connects (off = manual only). */
        public boolean autoCaptureDaily = false;
        /** MANUAL | AUTO | PRODUCTION */
        public String executionMode = PgDbaConstants.MODE_MANUAL;
        public int autoRefreshSeconds = 15;
        public int snapshotMinObserveDays = 30;
        public int snapshotRetentionDays = 90;
        /** Dashboard query timeout (ms) used to read server info and tab data in MANUAL/AUTO mode. */
        public int queryTimeoutMs = PgDbaConstants.DEFAULT_QUERY_TIMEOUT_MS;
    }

    @NotNull
    public static Path rootDir() {
        try {
            DBPWorkspace workspace = DBWorkbench.getPlatform().getWorkspace();
            if (workspace != null && workspace.getAbsolutePath() != null) {
                return workspace.getAbsolutePath().resolve(PgDbaConstants.LOCAL_DIR);
            }
        } catch (Throwable e) {
            log.debug("Can't resolve DBeaver workspace path, fallback to user home", e);
        }
        return Path.of(System.getProperty("user.home", "."), PgDbaConstants.LOCAL_DIR);
    }

    @NotNull
    public static Path configFile() {
        return rootDir().resolve(PgDbaConstants.CONFIG_FILE);
    }

    @NotNull
    public static Path lintRulesFile() {
        return rootDir().resolve(PgDbaConstants.LINT_RULES_FILE);
    }

    // ------------------------------------------------------------------
    // Security Lint rules (security-lint-rules.json)
    // ------------------------------------------------------------------

    public static final String LINT_SEVERITY_HIGH = "HIGH";
    public static final String LINT_SEVERITY_WARN = "WARN";
    public static final String LINT_SEVERITY_INFO = "INFO";

    private static final String[] BUILTIN_LINT_IDS = {
        "secdef-search-path",
        "secdef-public-execute",
        "extension-in-public",
        "extension-outdated",
        "autovacuum-disabled",
        "table-without-pk",
        "password-encryption-ssl"
    };

    private static final String[] LINT_FORBIDDEN_KEYWORDS = {
        "INSERT", "UPDATE", "DELETE", "MERGE", "TRUNCATE", "INTO",
        "DROP", "ALTER", "CREATE", "GRANT", "REVOKE", "COPY", "CALL",
        "VACUUM", "REINDEX", "CLUSTER", "LOCK", "REFRESH", "SET", "RESET",
        "DISCARD", "DO", "EXECUTE", "SECURITY"
    };

    private static final String[] LINT_FORBIDDEN_FUNCTIONS = {
        "pg_terminate_backend", "pg_cancel_backend", "pg_reload_conf", "pg_rotate_logfile",
        "pg_switch_wal", "pg_create_restore_point", "pg_backup_start", "pg_backup_stop",
        "pg_start_backup", "pg_stop_backup", "pg_promote", "pg_wal_replay_pause", "pg_wal_replay_resume",
        "set_config", "lo_import", "lo_export", "lo_unlink", "pg_file_write", "pg_file_unlink",
        "pg_stat_reset", "pg_stat_statements_reset", "pg_stat_clear_snapshot"
    };

    /**
     * One Security Lint rule stored in {@code security-lint-rules.json}.
     * <p>
     * {@link #sql} must be a single read-only SELECT (or WITH ... SELECT). Result columns follow a flexible
     * mapping: named columns {@code target} (object), {@code detail} (explanation), {@code remedy} (remedy SQL)
     * and optional {@code severity} (HIGH/WARN/INFO override per row); when none of those names exist, the first
     * three columns are mapped positionally to target, detail and remedy. {@link #remedySql} is a template whose
     * {@code {column}} placeholders are replaced with row values.
     */
    public static final class LintRule {
        public String id = "";
        public String name = "";
        /** HIGH | WARN | INFO */
        public String severity = LINT_SEVERITY_WARN;
        public boolean enabled = true;
        public String description = "";
        public String sql = "";
        public String remedySql = "";
        public boolean builtIn = false;
    }

    private static final class LintRuleSet {
        public int version = 1;
        public List<LintRule> rules = new ArrayList<>();
    }

    @NotNull
    public static String normalizeLintSeverity(@Nullable String severity) {
        if (severity == null) {
            return LINT_SEVERITY_WARN;
        }
        String value = severity.trim().toUpperCase(Locale.ROOT);
        if (LINT_SEVERITY_HIGH.equals(value) || LINT_SEVERITY_WARN.equals(value) || LINT_SEVERITY_INFO.equals(value)) {
            return value;
        }
        return LINT_SEVERITY_WARN;
    }

    private static void normalizeLintRule(@NotNull LintRule rule) {
        if (rule.id == null) {
            rule.id = "";
        }
        if (rule.name == null) {
            rule.name = "";
        }
        if (rule.description == null) {
            rule.description = "";
        }
        if (rule.sql == null) {
            rule.sql = "";
        }
        if (rule.remedySql == null) {
            rule.remedySql = "";
        }
        rule.severity = normalizeLintSeverity(rule.severity);
    }

    private static boolean isBuiltInLintId(@NotNull String id) {
        for (String builtInId : BUILTIN_LINT_IDS) {
            if (builtInId.equals(id)) {
                return true;
            }
        }
        return false;
    }

    @NotNull
    private static LintRule builtInRule(
        @NotNull String id,
        @NotNull String name,
        @NotNull String severity,
        @NotNull String description,
        @NotNull String sql,
        @NotNull String remedySql
    ) {
        LintRule rule = new LintRule();
        rule.id = id;
        rule.name = name;
        rule.severity = severity;
        rule.enabled = true;
        rule.description = description;
        rule.sql = sql;
        rule.remedySql = remedySql;
        rule.builtIn = true;
        return rule;
    }

    /**
     * Built-in Security Lint rules shipped with the plugin (the 7 checks the dashboard originally ran).
     */
    @NotNull
    public static List<LintRule> defaultLintRules() {
        List<LintRule> rules = new ArrayList<>();
        rules.add(builtInRule("secdef-search-path", "SECURITY DEFINER 함수에 search_path 고정 없음", LINT_SEVERITY_WARN,
            "SECURITY DEFINER 함수는 만든 사람의 권한으로 실행됩니다. search_path가 고정되어 있지 않으면 호출자가 만든 객체가 먼저 검색되어 권한을 빼앗길 수 있습니다.",
            "SELECT n.nspname || '.' || p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')' AS target,\n"
                + "       'SECURITY DEFINER 함수에 search_path 고정이 없습니다 — 실행자 search_path를 바꿔치기당할 수 있습니다 (권한 상승 위험).' AS detail,\n"
                + "       format('%I.%I(%s)', n.nspname, p.proname, pg_get_function_identity_arguments(p.oid)) AS fn_sig\n"
                + "FROM pg_catalog.pg_proc p\n"
                + "JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace\n"
                + "WHERE p.prosecdef\n"
                + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                + "  AND NOT EXISTS (SELECT 1 FROM unnest(coalesce(p.proconfig, '{}'::text[])) AS c WHERE c ILIKE 'search_path=%')\n"
                + "ORDER BY 1\n"
                + "LIMIT 200",
            "ALTER FUNCTION {fn_sig} SET search_path = pg_catalog, pg_temp;"));
        rules.add(builtInRule("secdef-public-execute", "SECURITY DEFINER 함수에 PUBLIC EXECUTE 허용", LINT_SEVERITY_WARN,
            "SECURITY DEFINER 함수의 EXECUTE 권한이 PUBLIC에게 열려 있으면 누구나 그 함수를 호출할 수 있습니다.",
            "SELECT n.nspname || '.' || p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')' AS target,\n"
                + "       CASE WHEN p.proacl IS NULL\n"
                + "            THEN 'proacl IS NULL — 함수 생성 기본값(PUBLIC EXECUTE)이 그대로입니다.'\n"
                + "            ELSE 'aclexplode(proacl)에 grantee=PUBLIC(0)이 포함되어 있습니다.' END AS detail,\n"
                + "       format('%I.%I(%s)', n.nspname, p.proname, pg_get_function_identity_arguments(p.oid)) AS fn_sig\n"
                + "FROM pg_catalog.pg_proc p\n"
                + "JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace\n"
                + "WHERE p.prosecdef AND p.prokind IN ('f', 'p')\n"
                + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                + "  AND (p.proacl IS NULL OR EXISTS (SELECT 1 FROM aclexplode(p.proacl) a WHERE a.grantee = 0))\n"
                + "ORDER BY 1\n"
                + "LIMIT 200",
            "REVOKE EXECUTE ON FUNCTION {fn_sig} FROM PUBLIC;"));
        rules.add(builtInRule("extension-in-public", "확장이 public 스키마에 설치됨", LINT_SEVERITY_INFO,
            "public 스키마는 기본적으로 모든 사용자에게 CREATE 권한이 있는 경우가 많아 확장 함수가 노출될 위험이 있습니다.",
            "SELECT e.extname || ' ' || e.extversion AS target,\n"
                + "       'public 스키마는 모든 사용자에게 CREATE 권한이 열려 있는 경우가 많아 확장 함수 노출 위험이 있습니다.' AS detail,\n"
                + "       format('%I', e.extname) AS ext_ident\n"
                + "FROM pg_catalog.pg_extension e\n"
                + "JOIN pg_catalog.pg_namespace n ON n.oid = e.extnamespace\n"
                + "WHERE n.nspname = 'public'\n"
                + "ORDER BY 1",
            "-- 신규 설치는 전용 스키마 권장: CREATE SCHEMA IF NOT EXISTS extensions; CREATE EXTENSION {ext_ident} SCHEMA extensions;\n"
                + "-- 이미 설치된 확장 이동(의존 함수 영향 확인 후): ALTER EXTENSION {ext_ident} SET SCHEMA extensions;"));
        rules.add(builtInRule("extension-outdated", "확장 버전이 최신이 아님", LINT_SEVERITY_WARN,
            "설치된 확장 버전보다 사용 가능한 기본 버전이 더 높습니다. 주요 버전 업그레이드(Blue/Green·pg_upgrade) 전에는 모든 확장을 최신으로 올려야 합니다.",
            "SELECT e.extname || ' ' || e.extversion || ' → ' || a.default_version AS target,\n"
                + "       '설치된 확장보다 사용 가능한 기본 버전이 더 높습니다. 주요 버전 업그레이드(Blue/Green·pg_upgrade) 전에는 모든 확장을 최신으로 올려야 합니다.' AS detail,\n"
                + "       format('%I', e.extname) AS ext_ident\n"
                + "FROM pg_catalog.pg_extension e\n"
                + "JOIN pg_catalog.pg_available_extensions a ON a.name = e.extname\n"
                + "WHERE a.default_version <> e.extversion\n"
                + "ORDER BY 1",
            "ALTER EXTENSION {ext_ident} UPDATE;"));
        rules.add(builtInRule("autovacuum-disabled", "테이블 autovacuum 비활성 (reloptions)", LINT_SEVERITY_WARN,
            "테이블에 autovacuum_enabled=false가 설정되어 있으면 dead 튜플이 쌓이고 XID wraparound 위험이 커집니다.",
            "SELECT n.nspname || '.' || c.relname AS target,\n"
                + "       'autovacuum_enabled=false — dead 튜플 누적과 XID wraparound 위험이 커집니다.' AS detail,\n"
                + "       format('%I.%I', n.nspname, c.relname) AS table_ident\n"
                + "FROM pg_catalog.pg_class c\n"
                + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                + "WHERE c.relkind IN ('r', 'm')\n"
                + "  AND 'autovacuum_enabled=false' = ANY(coalesce(c.reloptions, '{}'::text[]))\n"
                + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                + "ORDER BY 1\n"
                + "LIMIT 200",
            "ALTER TABLE {table_ident} RESET (autovacuum_enabled);"));
        rules.add(builtInRule("table-without-pk", "PK·replica identity 없는 테이블", LINT_SEVERITY_WARN,
            "PK도 replica identity도 없는 사용자 테이블입니다. Blue/Green·논리 복제에서 PK 없는 테이블은 UPDATE/DELETE가 복제되지 않습니다.",
            "SELECT n.nspname || '.' || c.relname || ' (relreplident=' || c.relreplident::text || ')' AS target,\n"
                + "       'Blue/Green·논리 복제에서 PK 없는 테이블은 UPDATE/DELETE가 복제되지 않으며, RDS B/G 생성 전 전 테이블 PK가 필요합니다.' AS detail,\n"
                + "       format('%I.%I', n.nspname, c.relname) AS table_ident,\n"
                + "       format('%I', c.relname || '_pk') AS pk_ident\n"
                + "FROM pg_catalog.pg_class c\n"
                + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                + "WHERE c.relkind = 'r' AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                + "  AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_constraint con WHERE con.conrelid = c.oid AND con.contype = 'p')\n"
                + "  AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_index x WHERE x.indrelid = c.oid AND x.indisreplident)\n"
                + "  AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e')\n"
                + "ORDER BY 1\n"
                + "LIMIT 200",
            "-- PK 후보 컬럼 확인 후: ALTER TABLE {table_ident} ADD CONSTRAINT {pk_ident} PRIMARY KEY (<컬럼>);\n"
                + "-- 또는 REPLICA IDENTITY FULL 설정(성능 주의): ALTER TABLE {table_ident} REPLICA IDENTITY FULL;"));
        rules.add(builtInRule("password-encryption-ssl", "password_encryption · SSL 강제 설정", LINT_SEVERITY_INFO,
            "새 비밀번호 해시 방식(password_encryption)과 RDS/Aurora SSL 강제(rds.force_ssl) 설정을 점검합니다.",
            "SELECT CASE WHEN coalesce(pw.setting, 'scram-sha-256') <> 'scram-sha-256'\n"
                + "            THEN 'password_encryption=' || pw.setting\n"
                + "            ELSE 'rds.force_ssl=' || ssl.setting END AS target,\n"
                + "       CASE WHEN coalesce(pw.setting, 'scram-sha-256') <> 'scram-sha-256'\n"
                + "            THEN '새 비밀번호 해시가 약한 방식(md5)으로 저장될 수 있습니다.'\n"
                + "            ELSE 'SSL 강제가 꺼져 있어 평문 연결이 가능합니다.' END AS detail,\n"
                + "       CASE WHEN coalesce(pw.setting, 'scram-sha-256') <> 'scram-sha-256'\n"
                + "            THEN '-- 파라미터 그룹(RDS/Aurora)에서 password_encryption = scram-sha-256 으로 변경 후, 기존 사용자 비밀번호 재설정 필요'\n"
                + "            ELSE '-- RDS/Aurora 파라미터 그룹에서 rds.force_ssl = 1 로 설정 (재부팅/재시작 반영 확인)' END AS remedy\n"
                + "FROM (SELECT current_setting('password_encryption', true) AS setting) pw\n"
                + "CROSS JOIN (SELECT current_setting('rds.force_ssl', true) AS setting) ssl\n"
                + "WHERE coalesce(pw.setting, 'scram-sha-256') <> 'scram-sha-256'\n"
                + "   OR (ssl.setting IS NOT NULL AND lower(ssl.setting) IN ('0', 'off'))",
            ""));
        return rules;
    }

    /**
     * Loads the Security Lint rules from {@code .dbeaver-pg-lite/security-lint-rules.json}. On first run (no file)
     * the built-in rules are returned. Built-in ids always exist (new built-in checks are merged in) and their
     * {@code builtIn} flag is restored from the plugin's own id list.
     */
    @NotNull
    public static List<LintRule> loadLintRules() {
        List<LintRule> defaults = defaultLintRules();
        Path file = lintRulesFile();
        if (!Files.isRegularFile(file)) {
            return defaults;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            LintRuleSet set = GSON.fromJson(json, LintRuleSet.class);
            if (set == null || set.rules == null) {
                return defaults;
            }
            Map<String, LintRule> loaded = new LinkedHashMap<>();
            Set<String> seen = new HashSet<>();
            int generated = 1;
            for (LintRule rule : set.rules) {
                if (rule == null) {
                    continue;
                }
                if (rule.id == null || rule.id.isBlank()) {
                    rule.id = "custom-" + generated++;
                }
                normalizeLintRule(rule);
                rule.builtIn = isBuiltInLintId(rule.id);
                if (seen.add(rule.id)) {
                    loaded.put(rule.id, rule);
                }
            }
            List<LintRule> result = new ArrayList<>();
            for (LintRule def : defaults) {
                LintRule existing = loaded.remove(def.id);
                if (existing != null) {
                    existing.builtIn = true;
                    result.add(existing);
                } else {
                    result.add(def);
                }
            }
            result.addAll(loaded.values());
            return result;
        } catch (Exception e) {
            log.error("Can't read PG DBA lint rules " + file, e);
            return defaults;
        }
    }

    public static void saveLintRules(@NotNull List<LintRule> rules) throws IOException {
        Path file = lintRulesFile();
        Files.createDirectories(file.getParent());
        LintRuleSet set = new LintRuleSet();
        set.rules = new ArrayList<>(rules);
        Files.writeString(file, GSON.toJson(set), StandardCharsets.UTF_8);
    }

    /**
     * Validates that a Security Lint rule SQL is a single read-only SELECT (or WITH ... SELECT) query.
     * Returns a Korean reason when it is not allowed, or {@code null} when it is OK.
     */
    @Nullable
    public static String lintSqlProblem(@Nullable String sql) {
        if (sql == null || sql.isBlank()) {
            return "실행 쿼리가 비어 있습니다.";
        }
        String cleaned = stripSqlNoise(sql).trim();
        while (cleaned.endsWith(";")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        if (cleaned.isEmpty()) {
            return "실행 쿼리가 비어 있습니다.";
        }
        if (cleaned.indexOf(';') >= 0) {
            return "쿼리는 한 문장만 허용합니다 (세미콜론으로 여러 문장을 이어 붙일 수 없습니다).";
        }
        String upper = cleaned.toUpperCase(Locale.ROOT);
        if (!startsWithKeyword(upper, "SELECT") && !startsWithKeyword(upper, "WITH")) {
            return "읽기 전용 SELECT(또는 WITH ... SELECT) 쿼리만 실행할 수 있습니다.";
        }
        for (String keyword : LINT_FORBIDDEN_KEYWORDS) {
            if (containsWord(upper, keyword)) {
                return "읽기 전용 쿼리에 허용되지 않는 명령(" + keyword + ")이 포함되어 있습니다.";
            }
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        for (String function : LINT_FORBIDDEN_FUNCTIONS) {
            if (lower.contains(function)) {
                return "읽기 전용 쿼리에 허용되지 않는 함수(" + function + ")가 포함되어 있습니다.";
            }
        }
        return null;
    }

    private static boolean startsWithKeyword(@NotNull String upper, @NotNull String keyword) {
        if (!upper.startsWith(keyword)) {
            return false;
        }
        int next = keyword.length();
        return next >= upper.length() || !isSqlIdentChar(upper.charAt(next));
    }

    private static boolean containsWord(@NotNull String upper, @NotNull String word) {
        int from = 0;
        while (true) {
            int idx = upper.indexOf(word, from);
            if (idx < 0) {
                return false;
            }
            int before = idx - 1;
            int after = idx + word.length();
            boolean beforeOk = before < 0 || !isSqlIdentChar(upper.charAt(before));
            boolean afterOk = after >= upper.length() || !isSqlIdentChar(upper.charAt(after));
            if (beforeOk && afterOk) {
                return true;
            }
            from = after;
        }
    }

    private static boolean isSqlIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    /**
     * Removes SQL comments, string literals, quoted identifiers and dollar-quoted bodies so keyword checks
     * only look at the SQL structure.
     */
    @NotNull
    private static String stripSqlNoise(@NotNull String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int len = sql.length();
        int i = 0;
        while (i < len) {
            char c = sql.charAt(i);
            char next = i + 1 < len ? sql.charAt(i + 1) : '\0';
            if (c == '-' && next == '-') {
                i += 2;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                out.append(' ');
                continue;
            }
            if (c == '/' && next == '*') {
                int depth = 1;
                i += 2;
                while (i < len && depth > 0) {
                    if (sql.charAt(i) == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                        depth++;
                        i += 2;
                    } else if (sql.charAt(i) == '*' && i + 1 < len && sql.charAt(i + 1) == '/') {
                        depth--;
                        i += 2;
                    } else {
                        i++;
                    }
                }
                out.append(' ');
                continue;
            }
            if (c == '\'') {
                i++;
                while (i < len) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                out.append("''");
                continue;
            }
            if (c == '"') {
                i++;
                while (i < len) {
                    if (sql.charAt(i) == '"') {
                        if (i + 1 < len && sql.charAt(i + 1) == '"') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                out.append("ident");
                continue;
            }
            if (c == '$') {
                int j = i + 1;
                while (j < len && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_')) {
                    j++;
                }
                if (j < len && sql.charAt(j) == '$') {
                    String tag = sql.substring(i, j + 1);
                    int close = sql.indexOf(tag, j + 1);
                    if (close >= 0) {
                        i = close + tag.length();
                        out.append("''");
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    @NotNull
    public static IssuerConfig loadConfig() {
        Path file = configFile();
        if (!Files.isRegularFile(file)) {
            return new IssuerConfig();
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            IssuerConfig config = GSON.fromJson(json, IssuerConfig.class);
            if (config == null) {
                return new IssuerConfig();
            }
            config.orgPrefixes = sanitizeOrgPrefixes(config.orgPrefixes);
            if (config.emailDomain == null) {
                config.emailDomain = "example.com";
            }
            if (config.emailPattern == null || config.emailPattern.isBlank()) {
                config.emailPattern = "{prefix}.{id}@{domain}";
            }
            if (config.rolePattern == null || config.rolePattern.isBlank()) {
                config.rolePattern = "{prefix}_{id}";
            }
            if (config.guideTemplate == null) {
                config.guideTemplate = new IssuerConfig().guideTemplate;
            }
            if (config.commentTemplate == null || config.commentTemplate.isBlank()) {
                config.commentTemplate = DEFAULT_COMMENT_TEMPLATE;
            }
            if (config.sqlTemplate == null || config.sqlTemplate.isBlank()) {
                config.sqlTemplate = DEFAULT_SQL_TEMPLATE;
            }
            if (config.defaultValidDays <= 0) {
                config.defaultValidDays = 90;
            }
            if (config.snapshotMinObserveDays <= 0) {
                config.snapshotMinObserveDays = 30;
            }
            if (config.snapshotRetentionDays <= 0) {
                config.snapshotRetentionDays = 90;
            }
            if (config.executionMode == null) {
                config.executionMode = PgDbaConstants.MODE_MANUAL;
            }
            if (config.autoRefreshSeconds <= 0) {
                config.autoRefreshSeconds = 15;
            }
            if (config.queryTimeoutMs <= 0) {
                config.queryTimeoutMs = PgDbaConstants.DEFAULT_QUERY_TIMEOUT_MS;
            }
            return config;
        } catch (Exception e) {
            log.error("Can't read PG DBA config " + file, e);
            return new IssuerConfig();
        }
    }

    /**
     * Trims, drops blank entries, de-duplicates and falls back to {@link #DEFAULT_ORG_PREFIXES} when the list is empty.
     */
    @NotNull
    public static List<String> sanitizeOrgPrefixes(@Nullable List<String> values) {
        List<String> result = new ArrayList<>();
        if (values != null) {
            for (String value : values) {
                if (value == null) {
                    continue;
                }
                for (String part : value.split(",")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty() && !result.contains(trimmed)) {
                        result.add(trimmed);
                    }
                }
            }
        }
        if (result.isEmpty()) {
            result.addAll(DEFAULT_ORG_PREFIXES);
        }
        return result;
    }

    public static void saveConfig(@NotNull IssuerConfig config) throws IOException {
        Path file = configFile();
        Files.createDirectories(file.getParent());
        Files.writeString(file, GSON.toJson(config), StandardCharsets.UTF_8);
    }

    @NotNull
    public static String toJson(@NotNull Object value) {
        return GSON.toJson(value);
    }

    @Nullable
    public static <T> T fromJson(@NotNull String json, @NotNull Class<T> type) {
        try {
            return GSON.fromJson(json, type);
        } catch (RuntimeException e) {
            log.error("Can't parse JSON", e);
            return null;
        }
    }

    @NotNull
    public static Path snapshotsDir(@NotNull String connId, @NotNull String database) {
        return rootDir().resolve(PgDbaConstants.SNAPSHOT_DIR).resolve(safeName(connId)).resolve(safeName(database));
    }

    /**
     * Buffer cache snapshots (pg_buffercache hot relation list taken before a DB upgrade) stored directly under
     * {@code <workspace>/.dbeaver-pg-lite/buffercache-<db>-<timestamp>.json}.
     */
    @NotNull
    public static List<Path> listBufferCacheSnapshots(@Nullable String database) {
        List<Path> files = new ArrayList<>();
        Path dir = rootDir();
        if (database == null || database.isBlank() || !Files.isDirectory(dir)) {
            return files;
        }
        String prefix = PgDbaConstants.BUFFERCACHE_PREFIX + safeName(database) + "-";
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, prefix + "*.json")) {
            for (Path file : stream) {
                files.add(file);
            }
        } catch (IOException e) {
            log.error("Can't list buffer cache snapshots in " + dir, e);
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return files;
    }

    @NotNull
    public static Path saveBufferCacheSnapshot(@NotNull String database, @NotNull String json) throws IOException {
        Path dir = rootDir();
        Files.createDirectories(dir);
        String base = PgDbaConstants.BUFFERCACHE_PREFIX + safeName(database) + "-" + FILE_STAMP.format(LocalDateTime.now());
        Path file = dir.resolve(base + ".json");
        int suffix = 1;
        while (Files.exists(file)) {
            file = dir.resolve(base + "-" + suffix + ".json");
            suffix++;
        }
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }

    @NotNull
    public static List<Path> listSnapshots(@NotNull String connId, @NotNull String database) {
        Path dir = snapshotsDir(connId, database);
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return files;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
            for (Path file : stream) {
                files.add(file);
            }
        } catch (IOException e) {
            log.error("Can't list snapshots in " + dir, e);
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return files;
    }

    @NotNull
    public static Path saveSnapshot(@NotNull String connId, @NotNull String database, @NotNull String json) throws IOException {
        Path dir = snapshotsDir(connId, database);
        Files.createDirectories(dir);
        Path file = dir.resolve(FILE_STAMP.format(LocalDateTime.now()) + ".json");
        Files.writeString(file, json, StandardCharsets.UTF_8);
        pruneSnapshots(connId, database, 90);
        return file;
    }

    public static void pruneSnapshots(@NotNull String connId, @NotNull String database, int retentionDays) {
        if (retentionDays <= 0) {
            return;
        }
        long cutoff = System.currentTimeMillis() - retentionDays * 86400000L;
        for (Path file : listSnapshots(connId, database)) {
            try {
                if (Files.getLastModifiedTime(file).toMillis() < cutoff) {
                    Files.deleteIfExists(file);
                }
            } catch (IOException ignored) {
                // ignore
            }
        }
    }

    @Nullable
    public static String readText(@NotNull Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.error("Can't read " + file, e);
            return null;
        }
    }

    @NotNull
    public static Path saveRollback(@NotNull String dateStamp, @NotNull String baseName, @NotNull String sql) throws IOException {
        Path dir = rootDir().resolve(PgDbaConstants.ROLLBACK_DIR).resolve(dateStamp);
        Files.createDirectories(dir);
        Path file = dir.resolve(safeName(baseName) + ".sql");
        Files.writeString(file, sql, StandardCharsets.UTF_8);
        return file;
    }

    @NotNull
    public static Path cacheDir() {
        Path dir = rootDir().resolve(PgDbaConstants.CACHE_DIR);
        try {
            Files.createDirectories(dir);
        } catch (IOException ignored) {
            // ignore
        }
        return dir;
    }

    @NotNull
    public static String safeName(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return "default";
        }
        return value.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
    }

    @NotNull
    public static List<String> listFiles(@NotNull Path dir, @NotNull String glob) {
        if (!Files.isDirectory(dir)) {
            return Collections.emptyList();
        }
        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, glob)) {
            for (Path file : stream) {
                names.add(file.getFileName().toString());
            }
        } catch (IOException ignored) {
            // ignore
        }
        Collections.sort(names);
        return names;
    }
}
