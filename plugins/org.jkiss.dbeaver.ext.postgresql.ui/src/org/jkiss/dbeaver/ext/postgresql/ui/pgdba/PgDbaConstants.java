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

/**
 * Constants of the PG DBA tools (menu commands, editor, tabs, local storage names).
 */
public final class PgDbaConstants {

    private PgDbaConstants() {
    }

    public static final String PLUGIN_ID = "org.jkiss.dbeaver.ext.postgresql.ui";

    public static final String CMD_PREFIX = "org.jkiss.dbeaver.ext.postgresql.ui.pgdba.";
    public static final String CMD_OPEN = CMD_PREFIX + "open";
    public static final String CMD_OPEN_ACCOUNTS = CMD_OPEN + ".accounts";
    public static final String CMD_OPEN_BLOAT = CMD_OPEN + ".bloat";
    public static final String CMD_OPEN_LOCKS = CMD_OPEN + ".locks";
    public static final String CMD_OPEN_SQLSTATS = CMD_OPEN + ".sqlstats";
    public static final String CMD_OPEN_AUDIT = CMD_OPEN + ".audit";
    public static final String CMD_OPEN_BUFFERCACHE = CMD_OPEN + ".buffercache";
    public static final String CMD_SAFE_DDL = CMD_PREFIX + "safeDdl";
    public static final String CMD_EXPLAIN_ANALYZER = CMD_PREFIX + "explainAnalyzer";
    public static final String CMD_SESSION_STATUS = CMD_PREFIX + "sessionStatus";
    public static final String CMD_TREE_LIGHT = CMD_PREFIX + "treeLight";

    public static final String EDITOR_ID = "org.jkiss.dbeaver.ext.postgresql.ui.editors.PgDbaDashboardEditor";

    public static final String TAB_ACCOUNTS = "accounts";
    public static final String TAB_BLOAT = "bloat";
    public static final String TAB_LOCKS = "locks";
    public static final String TAB_SQLSTATS = "sqlstats";
    public static final String TAB_AUDIT = "audit";
    public static final String TAB_BUFFERCACHE = "buffercache";

    public static final String[] TAB_IDS = {TAB_ACCOUNTS, TAB_BLOAT, TAB_LOCKS, TAB_SQLSTATS, TAB_AUDIT, TAB_BUFFERCACHE};
    public static final String[] TAB_TITLES = {
        "① 계정 발급 · 관리",
        "② Dead Tuple · Vacuum · 인덱스 검진",
        "③ 블로킹 락 트리 · Idle/좀비 세션",
        "④ Top SQL (pg_stat_statements)",
        "⑤ 미사용 객체 스냅샷 감사 · 보안 Lint",
        "⑥ 버퍼 캐시 · 워밍 (pg_buffercache)"
    };

    public static final String LOCAL_DIR = ".dbeaver-pg-lite";
    public static final String CONFIG_FILE = "account-issuer-config.json";
    public static final String LINT_RULES_FILE = "security-lint-rules.json";
    public static final String SNAPSHOT_DIR = "pg-dba-snapshots";
    public static final String BUFFERCACHE_PREFIX = "buffercache-";
    public static final String ROLLBACK_DIR = "pg-dba-rollbacks";
    public static final String CACHE_DIR = "cache";

    public static final int DEFAULT_QUERY_TIMEOUT_MS = 15000;
    public static final int SHORT_QUERY_TIMEOUT_MS = 5000;
    public static final int LOCK_QUERY_TIMEOUT_MS = 3000;

    public static final String MODE_MANUAL = "MANUAL";
    public static final String MODE_AUTO = "AUTO";
    public static final String MODE_PRODUCTION = "PRODUCTION";

    public static int tabIndex(String tabId) {
        if (tabId == null) {
            return 0;
        }
        for (int i = 0; i < TAB_IDS.length; i++) {
            if (TAB_IDS[i].equals(tabId)) {
                return i;
            }
        }
        return 0;
    }
}
