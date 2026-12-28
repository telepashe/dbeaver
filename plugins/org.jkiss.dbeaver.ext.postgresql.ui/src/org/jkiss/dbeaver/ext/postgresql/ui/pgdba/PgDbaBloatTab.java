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
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.ui.UIUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tab 2 — Dead Tuple · Vacuum · 인덱스 검진 (autovacuum 임계, XID wraparound, 진행률, 인덱스 건강검진).
 */
public class PgDbaBloatTab extends PgDbaAbstractTab {

    private static final class DeadRow {
        String schema;
        String table;
        String relkind;
        long totalBytes;
        long nLive;
        long nDead;
        double deadPct;
        String lastAutovacuum;
        String lastAutoanalyze;
        long autovacuumCount;
        long reltuples;
        long xidAge;
        long remainingToTrigger;
        boolean autovacuumOff;
        String lastSeqScan;
        String lastIdxScan;
    }

    private static final class IndexFinding {
        String type;
        String table;
        String index;
        long sizeBytes;
        String detail;
        String remedy;
    }

    private static final class ProgressRow {
        String kind;
        String pid;
        String database;
        String relation;
        String phase;
        String percent;
        String detail;
    }

    private final List<DeadRow> deadRows = new ArrayList<>();
    private final List<IndexFinding> indexFindings = new ArrayList<>();
    private final List<ProgressRow> progressRows = new ArrayList<>();
    private volatile String settingsSummary = "";

    private Label infoLabel;
    private CTabFolder subFolder;

    // dead tab
    private Table deadTable;
    private Combo sortCombo;
    private Text deadDetailText;
    private Button copyDeadSqlButton;
    private Button pgstattupleButton;
    private Button progressRefreshButton;

    // index tab
    private Table indexTable;
    private Text indexDetailText;
    private Button copyRemedyButton;

    // progress tab
    private Table progressTable;

    public PgDbaBloatTab(@NotNull PgDbaDashboardEditor editor) {
        super(editor, PgDbaConstants.TAB_BLOAT, "Dead Tuple · Vacuum · 인덱스 검진");
    }

    @Override
    protected void createContent(@NotNull Composite parent) {
        PgDbaOps.createTabBanner(parent,
            "Dead Tuple·autovacuum 임계·XID wraparound·인덱스 건강검진·진행률 조회",
            false,
            "표·트리·아래 상세를 채우는 조회와 [진행률만 새로고침]·[pgstattuple_approx]·[처방 SQL 복사]는 모두 SELECT 전용입니다. "
                + "VACUUM·ANALYZE·DROP INDEX CONCURRENTLY 등은 이 대시보드에서 실행하지 않으며, 행을 선택하면 아래에 표시되는 참고용 샘플 SQL을 복사해 "
                + "SQL 에디터나 Safe DDL Runner에서 직접 실행하세요.",
            "불러오기 / 새로고침", () -> reload(true));

        infoLabel = new Label(parent, SWT.WRAP);
        GridData infoData = new GridData(GridData.FILL_HORIZONTAL);
        infoData.widthHint = 600;
        infoLabel.setLayoutData(infoData);
        infoLabel.setText(IDLE_STATUS);

        subFolder = new CTabFolder(parent, SWT.TOP | SWT.FLAT);
        subFolder.setLayoutData(new GridData(GridData.FILL_BOTH));
        subFolder.setSimple(true);

        CTabItem deadTab = new CTabItem(subFolder, SWT.NONE);
        deadTab.setText("Dead Tuple · Vacuum");
        deadTab.setControl(createDeadComposite(subFolder));

        CTabItem indexTab = new CTabItem(subFolder, SWT.NONE);
        indexTab.setText("인덱스 건강검진 (INVALID · 중복 · 미사용 · FK 누락)");
        indexTab.setControl(createIndexComposite(subFolder));

        CTabItem progressTab = new CTabItem(subFolder, SWT.NONE);
        progressTab.setText("실행 중 작업 (pg_stat_progress_*)");
        progressTab.setControl(createProgressComposite(subFolder));

        subFolder.setSelection(0);
    }

    private Composite createDeadComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);

        Composite toolbar = new Composite(composite, SWT.NONE);
        toolbar.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout toolbarLayout = new GridLayout(6, false);
        toolbarLayout.marginWidth = 0;
        toolbarLayout.marginHeight = 0;
        toolbar.setLayout(toolbarLayout);

        new Label(toolbar, SWT.NONE).setText("정렬");
        sortCombo = new Combo(toolbar, SWT.READ_ONLY | SWT.DROP_DOWN);
        sortCombo.setItems("dead 튜플 많은 순", "dead 비율 높은 순", "총 크기 순", "XID age 높은 순");
        sortCombo.select(0);
        sortCombo.addListener(SWT.Selection, e -> populateDeadTable());

        pgstattupleButton = new Button(toolbar, SWT.PUSH);
        pgstattupleButton.setText("pgstattuple_approx");
        pgstattupleButton.setToolTipText("조회 전용(SELECT) — 선택 테이블의 정확한 bloat 수치(pgstattuple 확장 설치 필요, approx는 샘플링). DB를 변경하지 않습니다.");
        pgstattupleButton.addListener(SWT.Selection, e -> runPgstattuple());

        progressRefreshButton = new Button(toolbar, SWT.PUSH);
        progressRefreshButton.setText("진행률만 새로고침");
        progressRefreshButton.setToolTipText("조회 전용(SELECT) — pg_stat_progress_* 진행률을 다시 읽습니다.");
        progressRefreshButton.addListener(SWT.Selection, e -> reload(true));

        new Label(toolbar, SWT.NONE).setLayoutData(new GridData(GridData.FILL_HORIZONTAL));

        copyDeadSqlButton = new Button(toolbar, SWT.PUSH);
        copyDeadSqlButton.setText("처방 SQL 복사");
        copyDeadSqlButton.setToolTipText("복사 전용(실행 안 함) — 선택한 테이블의 VACUUM · ANALYZE 참고용 샘플 SQL을 클립보드에 복사합니다.");
        copyDeadSqlButton.addListener(SWT.Selection, e -> copyDeadSql());

        deadTable = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        deadTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        deadTable.setHeaderVisible(true);
        deadTable.setLinesVisible(true);
        String[] columns = {"스키마", "테이블", "크기", "dead %", "dead", "live", "last_autovacuum", "last_autoanalyze",
            "XID age", "다음 vacuum까지 남은 dead", "autovacuum"};
        int[] widths = {110, 190, 80, 70, 80, 80, 145, 145, 100, 150, 90};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(deadTable, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        deadTable.addListener(SWT.Selection, e -> showDeadDetail());

        deadDetailText = new Text(composite, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData deadDetailData = new GridData(GridData.FILL_HORIZONTAL);
        deadDetailData.heightHint = 95;
        deadDetailText.setLayoutData(deadDetailData);
        UIUtils.applyMonospaceFont(deadDetailText);
        deadDetailText.setText("행을 선택하면 이 테이블을 위한 VACUUM · ANALYZE 참고용 샘플 SQL이 표시됩니다 (대시보드에서 실행하지 않음).");
        return composite;
    }

    private Composite createIndexComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);

        Composite toolbar = new Composite(composite, SWT.NONE);
        toolbar.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout toolbarLayout = new GridLayout(3, false);
        toolbarLayout.marginWidth = 0;
        toolbarLayout.marginHeight = 0;
        toolbar.setLayout(toolbarLayout);
        Label hint = new Label(toolbar, SWT.NONE);
        hint.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        hint.setText("행을 선택하면 아래에 상세와 처방 SQL이 표시됩니다. 실행은 Safe DDL Runner 또는 SQL 에디터에서 하세요.");
        copyRemedyButton = new Button(toolbar, SWT.PUSH);
        copyRemedyButton.setText("처방 SQL 복사");
        copyRemedyButton.addListener(SWT.Selection, e -> copyRemedy());

        indexTable = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        indexTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        indexTable.setHeaderVisible(true);
        indexTable.setLinesVisible(true);
        String[] columns = {"유형", "테이블", "인덱스", "크기", "상세"};
        int[] widths = {130, 190, 240, 80, 420};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(indexTable, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        indexTable.addListener(SWT.Selection, e -> showIndexDetail());

        indexDetailText = new Text(composite, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData detailData = new GridData(GridData.FILL_HORIZONTAL);
        detailData.heightHint = 110;
        indexDetailText.setLayoutData(detailData);
        UIUtils.applyMonospaceFont(indexDetailText);
        return composite;
    }

    private Composite createProgressComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);

        progressTable = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        progressTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        progressTable.setHeaderVisible(true);
        progressTable.setLinesVisible(true);
        String[] columns = {"종류", "PID", "DB", "대상", "단계(phase)", "진행률", "상세"};
        int[] widths = {120, 70, 110, 220, 220, 80, 320};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(progressTable, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        return composite;
    }

    // ---------------------------------------------------------------- actions

    @Nullable
    private DeadRow selectedDeadRow() {
        int index = deadTable.getSelectionIndex();
        if (index < 0 || index >= deadTable.getItemCount()) {
            return null;
        }
        Object data = deadTable.getItem(index).getData();
        return data instanceof DeadRow row ? row : null;
    }

    @NotNull
    private String buildDeadSampleSql(@Nullable DeadRow row) {
        if (row == null) {
            return "";
        }
        String qualified = PgDbaSql.qualified(row.schema, row.table);
        StringBuilder sql = new StringBuilder();
        sql.append("-- 테이블: ").append(row.schema).append(".").append(row.table)
            .append(" · 크기 ").append(PgDbaSql.bytes(row.totalBytes))
            .append(" · dead ").append(PgDbaSql.number(row.nDead))
            .append(" (").append(String.format(Locale.ROOT, "%.2f%%", row.deadPct)).append(")")
            .append(" · XID age ").append(PgDbaSql.number(row.xidAge)).append("\n");
        sql.append("-- 참고용 샘플 SQL — 대시보드에서는 실행하지 않습니다. SQL 에디터나 Safe DDL Runner에서 검토 후 실행하세요.\n");
        sql.append("VACUUM (VERBOSE, ANALYZE) ").append(qualified).append(";\n");
        sql.append("ANALYZE VERBOSE ").append(qualified).append(";\n\n");
        sql.append("-- autovacuum을 이 테이블에만 더 민감하게 설정하는 예 (선택)\n");
        sql.append("ALTER TABLE ").append(qualified)
            .append(" SET (autovacuum_vacuum_scale_factor = 0.05, autovacuum_vacuum_threshold = 50);\n");
        if (row.autovacuumOff) {
            sql.append("-- 경고: 이 테이블은 autovacuum_enabled=false 상태입니다 — 다시 켜는 예:\n");
            sql.append("ALTER TABLE ").append(qualified).append(" RESET (autovacuum_enabled);\n");
        }
        if (row.deadPct < 5.0 && row.xidAge < 200_000_000L) {
            sql.append("-- 현재 dead 비율·XID age가 높지 않아 급힐 필요는 없습니다.\n");
        }
        return sql.toString();
    }

    private void showDeadDetail() {
        if (deadDetailText == null || deadDetailText.isDisposed()) {
            return;
        }
        DeadRow row = selectedDeadRow();
        if (row == null) {
            deadDetailText.setText("행을 선택하면 이 테이블을 위한 VACUUM · ANALYZE 참고용 샘플 SQL이 표시됩니다 (대시보드에서 실행하지 않음).");
            return;
        }
        deadDetailText.setText(buildDeadSampleSql(row));
    }

    private void copyDeadSql() {
        DeadRow row = selectedDeadRow();
        if (row == null) {
            MessageDialog.openInformation(root.getShell(), "처방 SQL 복사", "테이블을 먼저 선택하세요.");
            return;
        }
        String sql = buildDeadSampleSql(row);
        PgDbaOps.copyToClipboard(root.getShell(), sql);
        setStatus("처방 샘플 SQL을 클립보드에 복사했습니다 (실행 안 함) — " + row.schema + "." + row.table, false);
    }

    private void runPgstattuple() {
        DeadRow row = selectedDeadRow();
        if (row == null) {
            MessageDialog.openInformation(root.getShell(), "pgstattuple_approx", "테이블을 먼저 선택하세요.");
            return;
        }
        PgDbaServerInfo info = serverInfo;
        if (info == null || !info.hasPgstattuple) {
            MessageDialog.openInformation(root.getShell(), "pgstattuple_approx",
                "pgstattuple 확장이 설치되어 있지 않습니다.\nSQL 에디터에서 CREATE EXTENSION IF NOT EXISTS pgstattuple; 를 실행한 뒤 다시 시도하세요.");
            return;
        }
        final PgDbaTarget target = requireTarget();
        final String qualified = PgDbaSql.qualified(row.schema, row.table);
        runTask("pgstattuple_approx", monitor -> {
            try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "pgstattuple_approx")) {
                PgDbaQueryService.Table table = session.query(
                    "SELECT * FROM pgstattuple_approx(" + PgDbaSql.quoteLiteral(qualified) + "::regclass)", 120000);
                StringBuilder text = new StringBuilder();
                text.append("pgstattuple_approx(").append(qualified).append(")\n\n");
                if (table.rowCount() > 0) {
                    for (int c = 0; c < table.columnCount(); c++) {
                        text.append(String.format("%-28s %s%n", table.getColumns().get(c), String.valueOf(table.get(0, c))));
                    }
                }
                final String result = text.toString();
                UIUtils.asyncExec(() -> {
                    if (isAlive()) {
                        new PgDbaDialogs.TextDialog(root.getShell(), "pgstattuple_approx — " + qualified, null, result, true).open();
                    }
                });
            }
        }, null);
    }

    private void showIndexDetail() {
        if (indexTable.getSelectionIndex() < 0) {
            return;
        }
        Object data = indexTable.getItem(indexTable.getSelectionIndex()).getData();
        if (!(data instanceof IndexFinding finding)) {
            return;
        }
        StringBuilder text = new StringBuilder();
        text.append("[").append(finding.type).append("] ").append(finding.table);
        if (finding.index != null && !finding.index.isEmpty()) {
            text.append(" · ").append(finding.index);
        }
        text.append("\n").append(finding.detail).append("\n\n");
        if (finding.remedy != null && !finding.remedy.isEmpty()) {
            text.append(finding.remedy).append("\n");
        }
        indexDetailText.setText(text.toString());
    }

    private void copyRemedy() {
        if (indexTable.getSelectionIndex() < 0) {
            return;
        }
        Object data = indexTable.getItem(indexTable.getSelectionIndex()).getData();
        if (data instanceof IndexFinding finding) {
            PgDbaOps.copyToClipboard(root.getShell(), finding.remedy == null || finding.remedy.isEmpty() ? finding.detail : finding.remedy);
        }
    }

    // ------------------------------------------------------------------ load

    @Override
    protected void loadData(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaServerInfo info, @NotNull PgDbaLocalStore.IssuerConfig cfg)
        throws Exception
    {
        PgDbaTarget target = requireTarget();
        List<DeadRow> dead = new ArrayList<>();
        List<IndexFinding> findings = new ArrayList<>();
        List<ProgressRow> progress = new ArrayList<>();
        StringBuilder summary = new StringBuilder();

        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "Vacuum · 인덱스 검진")) {
            // global settings
            try {
                PgDbaQueryService.Table settings = session.query(
                    "SELECT (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'autovacuum') AS autovacuum,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'autovacuum_vacuum_threshold') AS av_threshold,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'autovacuum_vacuum_scale_factor') AS av_scale,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'autovacuum_freeze_max_age') AS freeze_max_age,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'vacuum_freeze_table_age') AS freeze_table_age,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'vacuum_failsafe_age') AS failsafe_age,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'autovacuum_max_workers') AS workers,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'maintenance_work_mem') AS work_mem,\n"
                        + "       age((SELECT datfrozenxid FROM pg_catalog.pg_database WHERE datname = current_database())) AS datfrozenxid_age",
                    editor.getQueryTimeoutMs());
                if (settings.rowCount() > 0) {
                    summary.append("autovacuum=").append(settings.getString(0, "autovacuum"))
                        .append(" · threshold=").append(settings.getString(0, "av_threshold"))
                        .append(" · scale_factor=").append(settings.getString(0, "av_scale"))
                        .append(" · max_workers=").append(settings.getString(0, "workers"))
                        .append(" · maintenance_work_mem=").append(settings.getString(0, "work_mem"))
                        .append("\nXID: age(datfrozenxid)=").append(settings.getString(0, "datfrozenxid_age"))
                        .append(" / autovacuum_freeze_max_age=").append(settings.getString(0, "freeze_max_age"))
                        .append(" · vacuum_freeze_table_age=").append(settings.getString(0, "freeze_table_age"))
                        .append(" · vacuum_failsafe_age=").append(settings.getString(0, "failsafe_age"))
                        .append("\n").append(info.getStatsObservationLabel());
                }
            } catch (Exception e) {
                summary.append("autovacuum 설정 조회 실패: ").append(e.getMessage());
            }

            // main dead tuple table
            String lastScanCols = info.isLastScanColumnsSupported()
                ? "st.last_seq_scan, st.last_idx_scan" : "NULL::timestamptz AS last_seq_scan, NULL::timestamptz AS last_idx_scan";
            PgDbaQueryService.Table deadTable = session.query(
                "SELECT n.nspname AS schema_name, c.relname AS table_name, c.relkind::text AS relkind, c.reltuples::bigint AS reltuples,\n"
                    + "       pg_total_relation_size(c.oid) AS total_bytes,\n"
                    + "       coalesce(st.n_live_tup, 0) AS n_live_tup, coalesce(st.n_dead_tup, 0) AS n_dead_tup,\n"
                    + "       coalesce(round(100.0 * coalesce(st.n_dead_tup, 0) / GREATEST(coalesce(st.n_live_tup, 0) + coalesce(st.n_dead_tup, 0), 1), 2), 0) AS dead_pct,\n"
                    + "       st.last_autovacuum, st.last_autoanalyze, coalesce(st.autovacuum_count, 0) AS autovacuum_count,\n"
                    + "       age(c.relfrozenxid)::bigint AS xid_age,\n"
                    + "       " + lastScanCols + ",\n"
                    + "       (SELECT option_value FROM pg_options_to_table(c.reloptions) WHERE option_name = 'autovacuum_vacuum_threshold' LIMIT 1) AS av_threshold,\n"
                    + "       (SELECT option_value FROM pg_options_to_table(c.reloptions) WHERE option_name = 'autovacuum_vacuum_scale_factor' LIMIT 1) AS av_scale,\n"
                    + "       (SELECT option_value FROM pg_options_to_table(c.reloptions) WHERE option_name = 'autovacuum_enabled' LIMIT 1) AS av_enabled\n"
                    + "FROM pg_catalog.pg_class c\n"
                    + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                    + "LEFT JOIN pg_catalog.pg_stat_user_tables st ON st.relid = c.oid\n"
                    + "WHERE c.relkind IN ('r', 'm', 'p')\n"
                    + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema')\n"
                    + "  AND n.nspname !~ '^pg_toast'\n"
                    + "  AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid AND d.deptype = 'e')\n"
                    + "ORDER BY coalesce(st.n_dead_tup, 0) DESC, pg_total_relation_size(c.oid) DESC\n"
                    + "LIMIT 1000",
                editor.getQueryTimeoutMs());
            double defThreshold = 50;
            double defScale = 0.2;
            try {
                PgDbaQueryService.Table defaults = session.query(
                    "SELECT (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'autovacuum_vacuum_threshold')::float8 AS t,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'autovacuum_vacuum_scale_factor')::float8 AS s",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                if (defaults.rowCount() > 0) {
                    defThreshold = defaults.getDouble(0, "t");
                    defScale = defaults.getDouble(0, "s");
                }
            } catch (Exception ignored) {
                // defaults
            }
            for (int r = 0; r < deadTable.rowCount(); r++) {
                DeadRow row = new DeadRow();
                row.schema = deadTable.getString(r, "schema_name");
                row.table = deadTable.getString(r, "table_name");
                row.relkind = deadTable.getString(r, "relkind");
                row.reltuples = deadTable.getLong(r, "reltuples");
                row.totalBytes = deadTable.getLong(r, "total_bytes");
                row.nLive = deadTable.getLong(r, "n_live_tup");
                row.nDead = deadTable.getLong(r, "n_dead_tup");
                row.deadPct = deadTable.getDouble(r, "dead_pct");
                row.lastAutovacuum = PgDbaSql.formatTimestamp(deadTable.get(r, "last_autovacuum"));
                row.lastAutoanalyze = PgDbaSql.formatTimestamp(deadTable.get(r, "last_autoanalyze"));
                row.autovacuumCount = deadTable.getLong(r, "autovacuum_count");
                row.xidAge = deadTable.getLong(r, "xid_age");
                row.lastSeqScan = PgDbaSql.formatTimestamp(deadTable.get(r, "last_seq_scan"));
                row.lastIdxScan = PgDbaSql.formatTimestamp(deadTable.get(r, "last_idx_scan"));
                String avThresholdText = deadTable.getStringOrNull(r, "av_threshold");
                String avScaleText = deadTable.getStringOrNull(r, "av_scale");
                String avEnabled = deadTable.getStringOrNull(r, "av_enabled");
                double threshold = avThresholdText == null ? defThreshold : PgDbaSql.parseDouble(avThresholdText, defThreshold);
                double scale = avScaleText == null ? defScale : PgDbaSql.parseDouble(avScaleText, defScale);
                double triggerAt = threshold + scale * Math.max(0, row.reltuples);
                row.remainingToTrigger = (long) Math.max(0, Math.ceil(triggerAt - row.nDead));
                row.autovacuumOff = "false".equalsIgnoreCase(avEnabled);
                dead.add(row);
            }

            // index findings
            try {
                PgDbaQueryService.Table invalid = session.query(
                    "SELECT n.nspname AS schema_name, c.relname AS table_name, i.relname AS index_name,\n"
                        + "       pg_relation_size(i.oid) AS size_bytes, pg_get_indexdef(i.oid) AS index_def\n"
                        + "FROM pg_catalog.pg_index x\n"
                        + "JOIN pg_catalog.pg_class i ON i.oid = x.indexrelid\n"
                        + "JOIN pg_catalog.pg_class c ON c.oid = x.indrelid\n"
                        + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                        + "WHERE NOT x.indisvalid AND c.relkind IN ('r', 'm', 'p')\n"
                        + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                        + "ORDER BY pg_relation_size(i.oid) DESC",
                    editor.getQueryTimeoutMs());
                for (int r = 0; r < invalid.rowCount(); r++) {
                    IndexFinding finding = new IndexFinding();
                    String schema = invalid.getString(r, "schema_name");
                    String table = invalid.getString(r, "table_name");
                    String index = invalid.getString(r, "index_name");
                    finding.type = "INVALID";
                    finding.table = schema + "." + table;
                    finding.index = index;
                    finding.sizeBytes = invalid.getLong(r, "size_bytes");
                    finding.detail = "유효하지 않은 인덱스 (indisvalid=false) — 실패한 CREATE/REINDEX CONCURRENTLY가 남긴 _ccnew/_ccold 인덱스일 수 있습니다. 쿼리 플래너가 사용하지 않으며 pg_repack도 거부합니다.";
                    finding.remedy = "-- 재생성 (트랜잭션 밖에서만 실행 가능)\nREINDEX INDEX CONCURRENTLY " + PgDbaSql.qualified(schema, index) + ";\n"
                        + "-- 또는 삭제\nDROP INDEX CONCURRENTLY " + PgDbaSql.qualified(schema, index) + ";\n-- 원본 정의: " + invalid.getString(r, "index_def");
                    findings.add(finding);
                }
            } catch (Exception e) {
                log.debug("index invalid query failed: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table duplicate = session.query(
                    "SELECT n.nspname AS schema_name, c.relname AS table_name,\n"
                        + "       string_agg(i.relname, ', ' ORDER BY i.relname) AS index_names, count(*) AS cnt,\n"
                        + "       sum(pg_relation_size(i.oid)) AS size_bytes, min(pg_get_indexdef(i.oid)) AS sample_def\n"
                        + "FROM pg_catalog.pg_index x\n"
                        + "JOIN pg_catalog.pg_class i ON i.oid = x.indexrelid\n"
                        + "JOIN pg_catalog.pg_class c ON c.oid = x.indrelid\n"
                        + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                        + "WHERE c.relkind IN ('r', 'm', 'p')\n"
                        + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                        + "GROUP BY n.nspname, c.relname, x.indrelid, x.indkey::text, x.indclass::text, x.indcollation::text,\n"
                        + "         x.indoption::text, coalesce(x.indpred::text, ''), x.indnkeyatts, x.indisunique, coalesce(x.indexprs::text, '')\n"
                        + "HAVING count(*) > 1\n"
                        + "ORDER BY sum(pg_relation_size(i.oid)) DESC",
                    editor.getQueryTimeoutMs());
                for (int r = 0; r < duplicate.rowCount(); r++) {
                    IndexFinding finding = new IndexFinding();
                    String schema = duplicate.getString(r, "schema_name");
                    String table = duplicate.getString(r, "table_name");
                    String names = duplicate.getString(r, "index_names");
                    finding.type = "중복(추정)";
                    finding.table = schema + "." + table;
                    finding.index = names;
                    finding.sizeBytes = duplicate.getLong(r, "size_bytes");
                    finding.detail = "같은 테이블·같은 키/연산자/조건(predicate)으로 " + duplicate.getLong(r, "cnt")
                        + "개 인덱스가 있습니다 (오탐 가능: INCLUDE 컬럼 차이는 비교하지 않음).";
                    String first = names.contains(",") ? names.substring(0, names.indexOf(',')).trim() : names;
                    finding.remedy = "-- 중복 인덱스 하나를 삭제 (유지할 인덱스 확인 후)\nDROP INDEX CONCURRENTLY " + PgDbaSql.qualified(schema, first) + ";\n-- 참고 정의: " + duplicate.getString(r, "sample_def");
                    findings.add(finding);
                }
            } catch (Exception e) {
                log.debug("index duplicate query failed: " + e.getMessage());
            }
            try {
                String lastIdx = info.isLastScanColumnsSupported() ? "s.last_idx_scan" : "NULL::timestamptz AS last_idx_scan";
                PgDbaQueryService.Table unused = session.query(
                    "SELECT n.nspname AS schema_name, c.relname AS table_name, ic.relname AS index_name,\n"
                        + "       pg_relation_size(ic.oid) AS size_bytes, coalesce(s.idx_scan, 0) AS idx_scan,\n"
                        + "       " + lastIdx + ", pg_get_indexdef(ic.oid) AS index_def\n"
                        + "FROM pg_catalog.pg_index x\n"
                        + "JOIN pg_catalog.pg_class ic ON ic.oid = x.indexrelid\n"
                        + "JOIN pg_catalog.pg_class c ON c.oid = x.indrelid\n"
                        + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                        + "LEFT JOIN pg_catalog.pg_stat_user_indexes s ON s.indexrelid = ic.oid\n"
                        + "WHERE c.relkind IN ('r', 'm', 'p')\n"
                        + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                        + "  AND NOT x.indisprimary AND NOT x.indisunique AND NOT x.indisreplident AND x.indisvalid\n"
                        + "  AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_constraint con WHERE con.conindid = ic.oid AND con.contype IN ('p', 'u', 'x'))\n"
                        + "  AND NOT EXISTS (SELECT 1 FROM pg_catalog.pg_depend d WHERE d.classid = 'pg_class'::regclass AND d.objid = ic.oid AND d.deptype = 'e')\n"
                        + "  AND coalesce(s.idx_scan, 0) = 0\n"
                        + "ORDER BY pg_relation_size(ic.oid) DESC\n"
                        + "LIMIT 200",
                    editor.getQueryTimeoutMs());
                for (int r = 0; r < unused.rowCount(); r++) {
                    IndexFinding finding = new IndexFinding();
                    String schema = unused.getString(r, "schema_name");
                    String table = unused.getString(r, "table_name");
                    String index = unused.getString(r, "index_name");
                    finding.type = "미사용(idx_scan=0)";
                    finding.table = schema + "." + table;
                    finding.index = index;
                    finding.sizeBytes = unused.getLong(r, "size_bytes");
                    finding.detail = "통계 기간(" + info.getStatsObservationLabel() + ") 내 idx_scan=0"
                        + (info.isLastScanColumnsSupported() && !unused.getString(r, "last_idx_scan").isEmpty()
                            ? " · 마지막 스캔 " + PgDbaSql.formatTimestamp(unused.get(r, "last_idx_scan")) : "")
                        + " — PK/UNIQUE 제약·replica identity·확장 소유 인덱스는 제외됨";
                    finding.remedy = "-- 정리 전 스냅샷 비교(장기 미사용)로 한 번 더 확인 후\nDROP INDEX CONCURRENTLY " + PgDbaSql.qualified(schema, index) + ";\n-- " + unused.getString(r, "index_def");
                    findings.add(finding);
                }
            } catch (Exception e) {
                log.debug("index unused query failed: " + e.getMessage());
            }
            try {
                findings.addAll(loadMissingFkIndexes(session, editor.getQueryTimeoutMs()));
            } catch (Exception e) {
                log.debug("fk index query failed: " + e.getMessage());
            }

            // progress
            try {
                PgDbaQueryService.Table pv = session.query(
                    "SELECT p.pid, p.datname, p.relid::regclass::text AS relation, p.phase,\n"
                        + "       p.heap_blks_total, p.heap_blks_scanned, p.heap_blks_vacuumed, p.index_vacuum_count,\n"
                        + "       coalesce(a.backend_type, '') AS backend_type, now() - a.xact_start AS running_for\n"
                        + "FROM pg_catalog.pg_stat_progress_vacuum p\n"
                        + "LEFT JOIN pg_catalog.pg_stat_activity a ON a.pid = p.pid",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                for (int r = 0; r < pv.rowCount(); r++) {
                    ProgressRow row = new ProgressRow();
                    row.kind = "VACUUM";
                    row.pid = String.valueOf(pv.getLong(r, "pid"));
                    row.database = pv.getString(r, "datname");
                    row.relation = pv.getString(r, "relation");
                    row.phase = pv.getString(r, "phase");
                    long total = pv.getLong(r, "heap_blks_total");
                    long scanned = pv.getLong(r, "heap_blks_scanned");
                    row.percent = total > 0 ? String.format(Locale.ROOT, "%.1f%%", 100.0 * scanned / total) : "-";
                    row.detail = "scanned " + scanned + "/" + total + " · vacuumed " + pv.getLong(r, "heap_blks_vacuumed")
                        + " blocks · index_vacuum_count=" + pv.getLong(r, "index_vacuum_count")
                        + (pv.getLong(r, "index_vacuum_count") > 1 ? " (maintenance_work_mem 부족 신호)" : "")
                        + " · " + pv.getString(r, "backend_type");
                    progress.add(row);
                }
            } catch (Exception e) {
                log.debug("progress vacuum query failed: " + e.getMessage());
            }
            if (info.hasProgressCreateIndex) {
                try {
                    PgDbaQueryService.Table pci = session.query(
                        "SELECT pid, datname, relid::regclass::text AS relation, index_relid::regclass::text AS index_name,\n"
                            + "       command, phase, tuples_total, tuples_done, blocks_total, blocks_done,\n"
                            + "       lockers_total, lockers_done, current_locker_pid\n"
                            + "FROM pg_catalog.pg_stat_progress_create_index",
                        PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                    for (int r = 0; r < pci.rowCount(); r++) {
                        ProgressRow row = new ProgressRow();
                        row.kind = pci.getString(r, "command");
                        row.pid = String.valueOf(pci.getLong(r, "pid"));
                        row.database = pci.getString(r, "datname");
                        row.relation = pci.getString(r, "relation") + " → " + pci.getString(r, "index_name");
                        row.phase = pci.getString(r, "phase");
                        long bt = pci.getLong(r, "blocks_total");
                        long bd = pci.getLong(r, "blocks_done");
                        long tt = pci.getLong(r, "tuples_total");
                        long td = pci.getLong(r, "tuples_done");
                        double pct = bt > 0 ? 100.0 * bd / bt : (tt > 0 ? 100.0 * td / tt : -1);
                        row.percent = pct >= 0 ? String.format(Locale.ROOT, "%.1f%%", pct) : "-";
                        row.detail = "blocks " + bd + "/" + bt + " · tuples " + td + "/" + tt
                            + " · lockers " + pci.getLong(r, "lockers_done") + "/" + pci.getLong(r, "lockers_total")
                            + " · current_locker_pid=" + pci.getLong(r, "current_locker_pid");
                        progress.add(row);
                    }
                } catch (Exception e) {
                    log.debug("progress create_index query failed: " + e.getMessage());
                }
            }
            try {
                PgDbaQueryService.Table pa = session.query(
                    "SELECT pid, datname, relid::regclass::text AS relation, phase, sample_blks_total, sample_blks_scanned\n"
                        + "FROM pg_catalog.pg_stat_progress_analyze",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                for (int r = 0; r < pa.rowCount(); r++) {
                    ProgressRow row = new ProgressRow();
                    row.kind = "ANALYZE";
                    row.pid = String.valueOf(pa.getLong(r, "pid"));
                    row.database = pa.getString(r, "datname");
                    row.relation = pa.getString(r, "relation");
                    row.phase = pa.getString(r, "phase");
                    long st = pa.getLong(r, "sample_blks_total");
                    long ss = pa.getLong(r, "sample_blks_scanned");
                    row.percent = st > 0 ? String.format(Locale.ROOT, "%.1f%%", 100.0 * ss / st) : "-";
                    row.detail = "sample blocks " + ss + "/" + st;
                    progress.add(row);
                }
            } catch (Exception e) {
                log.debug("progress analyze query failed: " + e.getMessage());
            }
        }

        synchronized (this) {
            this.deadRows.clear();
            this.deadRows.addAll(dead);
            this.indexFindings.clear();
            this.indexFindings.addAll(findings);
            this.progressRows.clear();
            this.progressRows.addAll(progress);
            this.settingsSummary = summary.toString();
        }
    }

    private List<IndexFinding> loadMissingFkIndexes(@NotNull PgDbaQueryService.DbSession session, int timeoutMs) throws Exception {
        List<IndexFinding> result = new ArrayList<>();
        PgDbaQueryService.Table fks = session.query(
            "SELECT con.conrelid::bigint AS table_oid, n.nspname AS schema_name, c.relname AS table_name,\n"
                + "       con.conname AS fk_name, con.conkey::text AS conkey,\n"
                + "       (SELECT string_agg(a.attname, ', ' ORDER BY u.ord)\n"
                + "          FROM unnest(con.conkey) WITH ORDINALITY u(attnum, ord)\n"
                + "          JOIN pg_catalog.pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = u.attnum) AS columns\n"
                + "FROM pg_catalog.pg_constraint con\n"
                + "JOIN pg_catalog.pg_class c ON c.oid = con.conrelid\n"
                + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                + "WHERE con.contype = 'f'\n"
                + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'",
            timeoutMs);
        if (fks.rowCount() == 0) {
            return result;
        }
        PgDbaQueryService.Table indexes = session.query(
            "SELECT x.indrelid::bigint AS table_oid, i.relname AS index_name, x.indkey::text AS indkey, x.indnkeyatts AS key_count\n"
                + "FROM pg_catalog.pg_index x\n"
                + "JOIN pg_catalog.pg_class i ON i.oid = x.indexrelid\n"
                + "WHERE x.indisvalid AND x.indpred IS NULL",
            timeoutMs);
        Map<Long, List<int[]>> indexKeysByTable = new LinkedHashMap<>();
        for (int r = 0; r < indexes.rowCount(); r++) {
            long tableOid = indexes.getLong(r, "table_oid");
            int keyCount = (int) indexes.getLong(r, "key_count");
            List<Integer> keys = parseIntList(indexes.getString(r, "indkey"), false);
            int[] first = new int[Math.min(keyCount, keys.size())];
            for (int i = 0; i < first.length; i++) {
                first[i] = keys.get(i);
            }
            indexKeysByTable.computeIfAbsent(tableOid, k -> new ArrayList<>()).add(first);
        }
        for (int r = 0; r < fks.rowCount(); r++) {
            long tableOid = fks.getLong(r, "table_oid");
            List<Integer> fkCols = parseIntList(fks.getString(r, "conkey"), true);
            List<int[]> tableIndexes = indexKeysByTable.get(tableOid);
            boolean covered = false;
            if (tableIndexes != null) {
                for (int[] idxKeys : tableIndexes) {
                    if (containsAll(idxKeys, fkCols)) {
                        covered = true;
                        break;
                    }
                }
            }
            if (!covered) {
                IndexFinding finding = new IndexFinding();
                String schema = fks.getString(r, "schema_name");
                String table = fks.getString(r, "table_name");
                finding.type = "FK 인덱스 누락";
                finding.table = schema + "." + table;
                finding.index = fks.getString(r, "fk_name");
                finding.sizeBytes = 0;
                finding.detail = "외래키(" + fks.getString(r, "columns") + ")를 선두로 커버하는 유효한 인덱스가 없습니다. 부모 테이블의 UPDATE/DELETE·자식 삭제 시 성능 저하를 유발합니다.";
                finding.remedy = "CREATE INDEX CONCURRENTLY IF NOT EXISTS " + PgDbaSql.quoteIdent("idx_" + table + "_" + fks.getString(r, "fk_name"))
                    + " ON " + PgDbaSql.qualified(schema, table) + " (" + fks.getString(r, "columns") + ");";
                result.add(finding);
            }
        }
        return result;
    }

    private static List<Integer> parseIntList(@Nullable String text, boolean braces) {
        List<Integer> result = new ArrayList<>();
        if (text == null) {
            return result;
        }
        String cleaned = text.replace("{", "").replace("}", "").trim();
        if (cleaned.isEmpty()) {
            return result;
        }
        for (String part : cleaned.split("[,\\s]+")) {
            try {
                result.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // 0 = expression column
                result.add(0);
            }
        }
        return result;
    }

    private static boolean containsAll(int[] indexKeys, List<Integer> fkCols) {
        if (fkCols.isEmpty()) {
            return false;
        }
        for (int col : fkCols) {
            boolean found = false;
            for (int key : indexKeys) {
                if (key == col && key != 0) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    @Override
    protected void applyData() {
        infoLabel.setText(settingsSummary);
        infoLabel.getParent().layout(true, true);
        populateDeadTable();
        populateIndexTable();
        populateProgressTable();
        pgstattupleButton.setEnabled(serverInfo != null && serverInfo.hasPgstattuple);
        setStatus("테이블 " + deadRows.size() + "개 · 인덱스 검진 " + indexFindings.size() + "건 · 진행 중 작업 " + progressRows.size()
            + "건 · 갱신 " + PgDbaSql.nowText(), false);
    }

    @Override
    protected void onTargetReset() {
        synchronized (this) {
            deadRows.clear();
            indexFindings.clear();
            progressRows.clear();
            settingsSummary = "";
        }
        if (infoLabel != null && !infoLabel.isDisposed()) {
            infoLabel.setText(IDLE_STATUS);
        }
        if (deadTable != null && !deadTable.isDisposed()) {
            deadTable.removeAll();
        }
        if (indexTable != null && !indexTable.isDisposed()) {
            indexTable.removeAll();
        }
        if (progressTable != null && !progressTable.isDisposed()) {
            progressTable.removeAll();
        }
        if (indexDetailText != null && !indexDetailText.isDisposed()) {
            indexDetailText.setText("");
        }
        if (deadDetailText != null && !deadDetailText.isDisposed()) {
            deadDetailText.setText("행을 선택하면 이 테이블을 위한 VACUUM · ANALYZE 참고용 샘플 SQL이 표시됩니다 (대시보드에서 실행하지 않음).");
        }
    }

    private void populateDeadTable() {
        if (deadTable == null || deadTable.isDisposed()) {
            return;
        }
        List<DeadRow> rows = new ArrayList<>(deadRows);
        int sort = sortCombo == null ? 0 : sortCombo.getSelectionIndex();
        Comparator<DeadRow> comparator = switch (sort) {
            case 1 -> Comparator.comparingDouble((DeadRow r) -> r.deadPct).reversed();
            case 2 -> Comparator.comparingLong((DeadRow r) -> r.totalBytes).reversed();
            case 3 -> Comparator.comparingLong((DeadRow r) -> r.xidAge).reversed();
            default -> Comparator.comparingLong((DeadRow r) -> r.nDead).reversed()
                .thenComparing(Comparator.comparingLong((DeadRow r) -> r.totalBytes).reversed());
        };
        rows.sort(comparator);
        deadTable.removeAll();
        int limit = Math.min(rows.size(), 500);
        for (int i = 0; i < limit; i++) {
            DeadRow row = rows.get(i);
            TableItem item = new TableItem(deadTable, SWT.NONE);
            item.setText(0, row.schema);
            item.setText(1, row.table + ("m".equals(row.relkind) ? " (mview)" : "p".equals(row.relkind) ? " (partition)" : ""));
            item.setText(2, PgDbaSql.bytes(row.totalBytes));
            item.setText(3, String.format(Locale.ROOT, "%.2f%%", row.deadPct));
            item.setText(4, PgDbaSql.number(row.nDead));
            item.setText(5, PgDbaSql.number(row.nLive));
            item.setText(6, row.lastAutovacuum);
            item.setText(7, row.lastAutoanalyze);
            item.setText(8, PgDbaSql.number(row.xidAge));
            item.setText(9, PgDbaSql.number(row.remainingToTrigger));
            item.setText(10, row.autovacuumOff ? "OFF" : String.valueOf(row.autovacuumCount));
            item.setData(row);
        }
        if (deadTable.getItemCount() > 0 && deadTable.getSelectionIndex() < 0) {
            deadTable.select(0);
        }
        showDeadDetail();
    }

    private void populateIndexTable() {
        if (indexTable == null || indexTable.isDisposed()) {
            return;
        }
        indexTable.removeAll();
        for (IndexFinding finding : indexFindings) {
            TableItem item = new TableItem(indexTable, SWT.NONE);
            item.setText(0, finding.type);
            item.setText(1, finding.table);
            item.setText(2, finding.index == null ? "" : finding.index);
            item.setText(3, finding.sizeBytes > 0 ? PgDbaSql.bytes(finding.sizeBytes) : "-");
            item.setText(4, PgDbaSql.truncate(PgDbaSql.oneLine(finding.detail), 200));
            item.setData(finding);
        }
        if (indexTable.getItemCount() > 0 && indexTable.getSelectionIndex() < 0) {
            indexTable.select(0);
        }
        showIndexDetail();
    }

    private void populateProgressTable() {
        if (progressTable == null || progressTable.isDisposed()) {
            return;
        }
        progressTable.removeAll();
        for (ProgressRow row : progressRows) {
            TableItem item = new TableItem(progressTable, SWT.NONE);
            item.setText(0, row.kind);
            item.setText(1, row.pid);
            item.setText(2, row.database);
            item.setText(3, row.relation);
            item.setText(4, row.phase);
            item.setText(5, row.percent);
            item.setText(6, row.detail);
        }
    }
}
