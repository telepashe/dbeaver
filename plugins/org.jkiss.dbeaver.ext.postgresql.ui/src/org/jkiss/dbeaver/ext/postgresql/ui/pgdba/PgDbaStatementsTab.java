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

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Spinner;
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
import java.util.List;
import java.util.Locale;

/**
 * Tab 4 — Top SQL (pg_stat_statements / aurora_stat_statements(true)).
 */
public class PgDbaStatementsTab extends PgDbaAbstractTab {

    private static final class StmtRow {
        String queryId = "";
        long calls;
        double totalMs;
        double meanMs;
        long rows;
        long sharedHit;
        long sharedRead;
        double hitPct;
        long tempWritten;
        String user = "";
        String db = "";
        String queryShort = "";
        String query = "";
    }

    private final List<StmtRow> rows = new ArrayList<>();
    private volatile String infoText = "";
    private volatile boolean usedAurora;

    private Label infoLabel;
    private Combo sortCombo;
    private Text filterText;
    private Spinner minCallsSpinner;
    private Table table;
    private Text detailText;
    private Button sendToEditorButton;
    private Button copyButton;
    private Button explainButton;
    private Button resetSqlButton;

    public PgDbaStatementsTab(@NotNull PgDbaDashboardEditor editor) {
        super(editor, PgDbaConstants.TAB_SQLSTATS, "Top SQL (pg_stat_statements)");
    }

    @Override
    protected void createContent(@NotNull Composite parent) {
        PgDbaOps.createTabBanner(parent,
            "pg_stat_statements(또는 Aurora) Top SQL 조회 · 복사 · EXPLAIN 병목 분석",
            false,
            "목록·상세 조회, [SQL 에디터로 보내기]·[쿼리 복사]·[EXPLAIN 병목 분석]은 SELECT 전용 조회입니다 (EXPLAIN 창의 ANALYZE는 기본 꺼짐 — 체크 시 창 안에 빨간 경고 표시). "
                + "통계 초기화는 이 대시보드에서 실행하지 않으며 [reset SQL 복사]로 SELECT pg_stat_statements_reset(); 문만 복사합니다 — SQL 에디터에서 직접 실행하세요.",
            "불러오기 / 새로고침", () -> reload(true));

        infoLabel = new Label(parent, SWT.WRAP);
        GridData infoData = new GridData(GridData.FILL_HORIZONTAL);
        infoData.widthHint = 600;
        infoLabel.setLayoutData(infoData);
        infoLabel.setText(IDLE_STATUS);

        Composite toolbar = new Composite(parent, SWT.NONE);
        toolbar.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout toolbarLayout = new GridLayout(11, false);
        toolbarLayout.marginWidth = 0;
        toolbarLayout.marginHeight = 0;
        toolbar.setLayout(toolbarLayout);

        new Label(toolbar, SWT.NONE).setText("정렬");
        sortCombo = new Combo(toolbar, SWT.READ_ONLY | SWT.DROP_DOWN);
        sortCombo.setItems("Total time", "Mean time", "Calls", "Shared blocks read", "Temp written", "Rows");
        sortCombo.select(0);
        sortCombo.addListener(SWT.Selection, e -> populateTable());

        new Label(toolbar, SWT.NONE).setText("검색");
        filterText = new Text(toolbar, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        GridData filterData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        filterData.widthHint = 170;
        filterText.setLayoutData(filterData);
        filterText.addListener(SWT.Modify, e -> populateTable());

        new Label(toolbar, SWT.NONE).setText("최소 호출");
        minCallsSpinner = new Spinner(toolbar, SWT.BORDER);
        minCallsSpinner.setMinimum(0);
        minCallsSpinner.setMaximum(100000000);
        minCallsSpinner.setSelection(0);
        minCallsSpinner.addListener(SWT.Modify, e -> populateTable());
        minCallsSpinner.addListener(SWT.Selection, e -> populateTable());

        new Label(toolbar, SWT.NONE).setLayoutData(new GridData(GridData.FILL_HORIZONTAL));

        sendToEditorButton = new Button(toolbar, SWT.PUSH);
        sendToEditorButton.setText("SQL 에디터로 보내기");
        sendToEditorButton.setToolTipText("조회·복사 전용 — 선택한 SQL 문을 새 SQL 에디터 탭으로 엽니다 (실행 안 함).");
        sendToEditorButton.addListener(SWT.Selection, e -> sendToEditor());

        copyButton = new Button(toolbar, SWT.PUSH);
        copyButton.setText("쿼리 복사");
        copyButton.setToolTipText("복사 전용 — 선택한 SQL 문을 클립보드에 복사합니다 (실행 안 함).");
        copyButton.addListener(SWT.Selection, e -> copySelectedQuery());

        explainButton = new Button(toolbar, SWT.PUSH);
        explainButton.setText("EXPLAIN 병목 분석");
        explainButton.setToolTipText("조회 전용(SELECT) — 선택한 SQL로 EXPLAIN 병목 분석 창을 엽니다. 기본은 부하 없는 일반 EXPLAIN(실제 실행 안 함)이며, ANALYZE를 체크해야 실제로 실행합니다.");
        explainButton.addListener(SWT.Selection, e -> openExplainAnalyzer());

        resetSqlButton = new Button(toolbar, SWT.PUSH);
        resetSqlButton.setText("reset SQL 복사");
        resetSqlButton.setToolTipText("복사 전용(실행 안 함) — SELECT pg_catalog.pg_stat_statements_reset(); 문을 클립보드에 복사합니다. 누적 통계 초기화는 SQL 에디터에서 직접 실행하세요.");
        resetSqlButton.addListener(SWT.Selection, e -> copyResetSql());

        table = new Table(parent, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        table.setLayoutData(new GridData(GridData.FILL_BOTH));
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        String[] columns = {"queryid", "calls", "total (ms)", "mean (ms)", "rows", "hit", "read", "hit %", "temp written w", "user", "db", "query"};
        int[] widths = {110, 80, 100, 90, 90, 100, 100, 70, 100, 110, 100, 480};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(table, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        table.addListener(SWT.Selection, e -> onRowSelected());
        table.addListener(SWT.DefaultSelection, e -> sendToEditor());

        detailText = new Text(parent, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData detailData = new GridData(GridData.FILL_HORIZONTAL);
        detailData.heightHint = 90;
        detailText.setLayoutData(detailData);
        UIUtils.applyMonospaceFont(detailText);
        updateActionButtons();
    }

    @Nullable
    private StmtRow selectedRow() {
        if (table == null || table.isDisposed()) {
            return null;
        }
        int index = table.getSelectionIndex();
        if (index < 0 || index >= table.getItemCount()) {
            return null;
        }
        Object data = table.getItem(index).getData();
        return data instanceof StmtRow row ? row : null;
    }

    private void updateActionButtons() {
        boolean selected = selectedRow() != null;
        if (sendToEditorButton != null && !sendToEditorButton.isDisposed()) {
            sendToEditorButton.setEnabled(selected);
            copyButton.setEnabled(selected);
            explainButton.setEnabled(selected);
        }
    }

    private void onRowSelected() {
        updateActionButtons();
        StmtRow row = selectedRow();
        if (row != null) {
            detailText.setText(row.query);
        }
    }

    private void sendToEditor() {
        StmtRow row = selectedRow();
        if (row == null) {
            return;
        }
        setStatus("SQL 에디터로 전송 — $1 같은 플레이스홀더는 파라미터로 바인딩하세요.", false);
        PgDbaOps.openSqlConsole(requireTarget(), "Top SQL " + row.queryId, row.query);
    }

    private void copySelectedQuery() {
        StmtRow row = selectedRow();
        if (row != null) {
            PgDbaOps.copyToClipboard(root.getShell(), row.query);
            setStatus("쿼리를 클립보드에 복사했습니다.", false);
        }
    }

    private void openExplainAnalyzer() {
        StmtRow row = selectedRow();
        if (row == null) {
            return;
        }
        PgDbaExplainDialog dialog = new PgDbaExplainDialog(root.getShell(), requireTarget(), row.query);
        dialog.open();
    }

    private void copyResetSql() {
        String sql = "SELECT pg_catalog.pg_stat_statements_reset();";
        PgDbaOps.copyToClipboard(root.getShell(), sql);
        setStatus("pg_stat_statements_reset SQL을 클립보드에 복사했습니다 (실행 안 함) — 실행하려면 SQL 에디터에서 직접 실행하세요.", false);
    }

    // ------------------------------------------------------------------ load

    @Override
    protected void loadData(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaServerInfo info, @NotNull PgDbaLocalStore.IssuerConfig cfg)
        throws Exception
    {
        PgDbaTarget target = requireTarget();
        boolean aurora = info.aurora && info.hasAuroraStatStatements;
        boolean available = aurora || info.hasPgStatStatements;
        List<StmtRow> loaded = new ArrayList<>();
        StringBuilder summary = new StringBuilder();
        if (!available) {
            infoText = "pg_stat_statements 확장이 설치되어 있지 않습니다 (to_regclass('pg_stat_statements') = NULL). "
                + "shared_preload_libraries에 pg_stat_statements가 포함되어 있어야 하며, RDS/Aurora는 기본 포함입니다. "
                + "SQL 에디터에서 CREATE EXTENSION IF NOT EXISTS pg_stat_statements; 를 실행한 뒤 다시 시도하세요.";
            usedAurora = false;
            synchronized (rows) {
                rows.clear();
            }
            return;
        }
        usedAurora = aurora;
        String source = aurora ? "aurora_stat_statements(true)" : "pg_stat_statements";
        summary.append("소스: ").append(source)
            .append(" · ").append(info.getRoleLabel())
            .append(" · ").append(info.getStatsObservationLabel());
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "Top SQL")) {
            try {
                PgDbaQueryService.Table settings = session.query(
                    "SELECT (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'pg_stat_statements.track') AS track,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'pg_stat_statements.track_utility') AS track_utility,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'pg_stat_statements.max') AS max_entries,\n"
                        + "       (SELECT setting FROM pg_catalog.pg_settings WHERE name = 'compute_query_id') AS compute_query_id",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                if (settings.rowCount() > 0) {
                    summary.append("\ntrack=").append(settings.getString(0, "track"))
                        .append(" · track_utility=").append(settings.getString(0, "track_utility"))
                        .append(" · max=").append(settings.getString(0, "max_entries"))
                        .append(" · compute_query_id=").append(settings.getString(0, "compute_query_id"));
                }
            } catch (Exception e) {
                summary.append("\n설정 조회 실패: ").append(e.getMessage());
            }
            if (!aurora && info.hasPgStatStatementsInfo) {
                try {
                    PgDbaQueryService.Table infoTable = session.query("SELECT stats_reset, dealloc FROM pg_catalog.pg_stat_statements_info",
                        PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                    if (infoTable.rowCount() > 0) {
                        summary.append("\npg_stat_statements_info: stats_reset=").append(PgDbaSql.formatTimestamp(infoTable.get(0, "stats_reset")))
                            .append(" · dealloc=").append(infoTable.getLong(0, "dealloc"))
                            .append(infoTable.getLong(0, "dealloc") > 0 ? " (max 초과로 저빈도 항목이 제거됨)" : "");
                    }
                } catch (Exception e) {
                    log.debug("pg_stat_statements_info query failed: " + e.getMessage());
                }
            }

            PgDbaQueryService.Table stmtTable;
            try {
                stmtTable = queryStatements(session, source, "total_exec_time", "mean_exec_time", editor.getQueryTimeoutMs());
            } catch (Exception e) {
                log.debug("pg_stat_statements PG13+ columns failed, retrying with legacy names: " + e.getMessage());
                stmtTable = queryStatements(session, source, "total_time", "mean_time", editor.getQueryTimeoutMs());
            }
            for (int r = 0; r < stmtTable.rowCount(); r++) {
                StmtRow row = new StmtRow();
                row.queryId = stmtTable.getString(r, "queryid");
                row.calls = stmtTable.getLong(r, "calls");
                row.totalMs = stmtTable.getDouble(r, "total_ms");
                row.meanMs = stmtTable.getDouble(r, "mean_ms");
                row.rows = stmtTable.getLong(r, "row_count");
                row.sharedHit = stmtTable.getLong(r, "shared_blks_hit");
                row.sharedRead = stmtTable.getLong(r, "shared_blks_read");
                long totalBlocks = row.sharedHit + row.sharedRead;
                row.hitPct = totalBlocks > 0 ? 100.0 * row.sharedHit / totalBlocks : 0;
                row.tempWritten = stmtTable.getLong(r, "temp_blks_written");
                row.user = stmtTable.getString(r, "username");
                row.db = stmtTable.getString(r, "dbname");
                row.queryShort = stmtTable.getString(r, "query_short");
                row.query = stmtTable.getString(r, "query");
                loaded.add(row);
            }
            summary.append("\n상위 ").append(loaded.size()).append("개 쿼리 (전체 문장은 행 선택 시 아래 표시)");
        }
        infoText = summary.toString();
        synchronized (rows) {
            rows.clear();
            rows.addAll(loaded);
        }
    }

    private PgDbaQueryService.Table queryStatements(
        @NotNull PgDbaQueryService.DbSession session,
        @NotNull String source,
        @NotNull String totalCol,
        @NotNull String meanCol,
        int timeoutMs
    ) throws Exception {
        String sql = "SELECT s.queryid::text AS queryid, s.calls, s." + totalCol + " AS total_ms, s." + meanCol + " AS mean_ms,\n"
            + "       s.rows AS row_count, s.shared_blks_hit, s.shared_blks_read, s.temp_blks_written,\n"
            + "       left(regexp_replace(s.query, '\\s+', ' ', 'g'), 300) AS query_short, s.query AS query,\n"
            + "       coalesce(u.rolname, '') AS username, coalesce(d.datname, '') AS dbname\n"
            + "FROM " + source + " s\n"
            + "LEFT JOIN pg_catalog.pg_roles u ON u.oid = s.userid\n"
            + "LEFT JOIN pg_catalog.pg_database d ON d.oid = s.dbid\n"
            + "ORDER BY s." + totalCol + " DESC\n"
            + "LIMIT 500";
        return session.query(sql, timeoutMs);
    }

    @Override
    protected void applyData() {
        infoLabel.setText(infoText);
        infoLabel.getParent().layout(true, true);
        populateTable();
        setStatus((usedAurora ? "aurora_stat_statements(true)" : "pg_stat_statements") + " · 쿼리 " + rows.size() + "개 · 갱신 " + PgDbaSql.nowText(), false);
    }

    @Override
    protected void onTargetReset() {
        synchronized (rows) {
            rows.clear();
        }
        infoText = IDLE_STATUS;
        if (infoLabel != null && !infoLabel.isDisposed()) {
            infoLabel.setText(IDLE_STATUS);
        }
        if (table != null && !table.isDisposed()) {
            table.removeAll();
        }
        if (detailText != null && !detailText.isDisposed()) {
            detailText.setText("");
        }
        updateActionButtons();
    }

    private void populateTable() {
        if (table == null || table.isDisposed()) {
            return;
        }
        String filter = filterText == null ? "" : filterText.getText().trim().toLowerCase(Locale.ROOT);
        long minCalls = minCallsSpinner == null ? 0 : minCallsSpinner.getSelection();
        List<StmtRow> filtered = new ArrayList<>();
        synchronized (rows) {
            for (StmtRow row : rows) {
                if (row.calls < minCalls) {
                    continue;
                }
                if (!filter.isEmpty()) {
                    String hay = (row.queryShort + " " + row.user + " " + row.db + " " + row.queryId).toLowerCase(Locale.ROOT);
                    if (!hay.contains(filter)) {
                        continue;
                    }
                }
                filtered.add(row);
            }
        }
        int sort = sortCombo == null ? 0 : sortCombo.getSelectionIndex();
        Comparator<StmtRow> comparator = switch (sort) {
            case 1 -> Comparator.comparingDouble((StmtRow r) -> r.meanMs).reversed();
            case 2 -> Comparator.comparingLong((StmtRow r) -> r.calls).reversed();
            case 3 -> Comparator.comparingLong((StmtRow r) -> r.sharedRead).reversed();
            case 4 -> Comparator.comparingLong((StmtRow r) -> r.tempWritten).reversed();
            case 5 -> Comparator.comparingLong((StmtRow r) -> r.rows).reversed();
            default -> Comparator.comparingDouble((StmtRow r) -> r.totalMs).reversed();
        };
        filtered.sort(comparator);
        table.removeAll();
        for (StmtRow row : filtered) {
            TableItem item = new TableItem(table, SWT.NONE);
            item.setText(0, row.queryId);
            item.setText(1, PgDbaSql.number(row.calls));
            item.setText(2, String.format(Locale.ROOT, "%,.1f", row.totalMs));
            item.setText(3, String.format(Locale.ROOT, "%,.2f", row.meanMs));
            item.setText(4, PgDbaSql.number(row.rows));
            item.setText(5, PgDbaSql.number(row.sharedHit));
            item.setText(6, PgDbaSql.number(row.sharedRead));
            item.setText(7, String.format(Locale.ROOT, "%.1f%%", row.hitPct));
            item.setText(8, PgDbaSql.number(row.tempWritten));
            item.setText(9, row.user);
            item.setText(10, row.db);
            item.setText(11, row.queryShort);
            item.setData(row);
        }
        if (table.getItemCount() > 0 && table.getSelectionIndex() < 0) {
            table.select(0);
        }
        onRowSelected();
    }
}
