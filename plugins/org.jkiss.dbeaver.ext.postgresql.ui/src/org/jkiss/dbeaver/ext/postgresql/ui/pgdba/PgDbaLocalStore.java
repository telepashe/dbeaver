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
import java.util.List;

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
