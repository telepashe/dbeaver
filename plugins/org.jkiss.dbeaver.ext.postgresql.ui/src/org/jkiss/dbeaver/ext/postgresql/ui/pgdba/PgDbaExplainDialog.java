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

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.dialogs.BaseDialog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * EXPLAIN (ANALYZE, BUFFERS) 병목 분석기 — JSON 실행계획 실행/파싱, self-time 순위, 추정vs실제 행 오차,
 * Temp/Disk spill, Buffers hit/read, 점수순 조언 카드, PEV2 오프라인 단일 HTML 내보내기.
 */
public class PgDbaExplainDialog extends BaseDialog {

    private static final Log log = Log.getLog(PgDbaExplainDialog.class);
    private static final int[] TIMEOUTS = {10000, 30000, 60000, 300000};
    private static final String[] TIMEOUT_LABELS = {"10s", "30s", "60s (권장)", "5min"};
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final PgDbaTarget target;

    private Text sqlText;
    private Button analyzeCheck;
    private Combo timeoutCombo;
    private Label analyzeWarningLabel;
    private Button runButton;
    private Button exportButton;
    private Text summaryText;
    private Label statusLabel;
    private Table adviceTable;
    private Table nodeTable;
    private Text detailText;

    @Nullable
    private PgDbaExplainPlan plan;

    public PgDbaExplainDialog(@Nullable Shell parentShell, @NotNull PgDbaTarget target, @NotNull String sql) {
        super(parentShell, "EXPLAIN 병목 분석기 — " + target.database.getName(), null);
        this.target = target;
    }

    @Override
    protected Point getInitialSize() {
        Point size = super.getInitialSize();
        return new Point(Math.max(size.x, 1040), Math.max(size.y, 820));
    }

    @Override
    protected void createButtonsForButtonBar(@NotNull Composite parent) {
        createButton(parent, IDialogConstants.CLOSE_ID, "닫기", false);
    }

    @Override
    protected void buttonPressed(int buttonId) {
        if (buttonId == IDialogConstants.CLOSE_ID) {
            close();
            return;
        }
        super.buttonPressed(buttonId);
    }

    @Override
    @NotNull
    protected Composite createDialogArea(@NotNull Composite parent) {
        Composite area = super.createDialogArea(parent);
        GridData areaData = new GridData(GridData.FILL_BOTH);
        areaData.widthHint = 960;
        areaData.heightHint = 740;
        area.setLayoutData(areaData);

        new Label(area, SWT.WRAP).setText("대상: " + target.dataSource.getContainer().getName() + " / " + target.database.getName()
            + " — 쿼리 텍스트를 넣고 '① EXPLAIN 실행·분석'을 누르세요. 기본은 부하 없는 일반 EXPLAIN(실제 실행 안 함)입니다. "
            + "이미 뽑아 둔 EXPLAIN JSON을 붙여넣어도 분석합니다.");

        sqlText = new Text(area, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData sqlData = new GridData(GridData.FILL_HORIZONTAL);
        sqlData.heightHint = 90;
        sqlText.setLayoutData(sqlData);
        UIUtils.applyMonospaceFont(sqlText);

        Composite options = new Composite(area, SWT.NONE);
        options.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout optionsLayout = new GridLayout(5, false);
        optionsLayout.marginWidth = 0;
        optionsLayout.marginHeight = 0;
        options.setLayout(optionsLayout);

        analyzeCheck = new Button(options, SWT.CHECK);
        analyzeCheck.setText("ANALYZE — 실제로 쿼리를 끝까지 실행해 actual 행·시간 수집");
        analyzeCheck.setToolTipText("기본은 꺼져 있습니다(EXPLAIN, BUFFERS, FORMAT JSON — 쿼리를 실행하지 않고 추정 계획만 조회). "
            + "체크하면 EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)으로 실제 실행하며, 대용량 조회·DML이면 운영 DB에 부하와 락이 발생합니다.");
        analyzeCheck.addListener(SWT.Selection, e -> updateAnalyzeWarning());

        new Label(options, SWT.NONE).setText("제한 시간");
        timeoutCombo = new Combo(options, SWT.READ_ONLY | SWT.DROP_DOWN);
        timeoutCombo.setItems(TIMEOUT_LABELS);
        timeoutCombo.select(2);
        timeoutCombo.setToolTipText("이 EXPLAIN 전용 세션에 statement_timeout(ms)으로 적용합니다. 시간이 초과하면 서버가 쿼리를 취소(57014)합니다.");
        timeoutCombo.addListener(SWT.Selection, e -> updateAnalyzeWarning());

        runButton = new Button(options, SWT.PUSH);
        runButton.setText("① EXPLAIN 실행·분석");
        runButton.setToolTipText("ANALYZE를 체크하지 않으면 쿼리를 실행하지 않는 일반 EXPLAIN만 수행합니다 (부하 없음).");
        runButton.addListener(SWT.Selection, e -> runExplain());

        exportButton = new Button(options, SWT.PUSH);
        exportButton.setText("② PEV2 오프라인 HTML 내보내기");
        exportButton.setToolTipText("단일 HTML 파일로 저장 (PEV2 자산을 내려받아 인라인 — 오프라인에서 열람 가능, 외부로 plan이 전송되지 않음)");
        exportButton.addListener(SWT.Selection, e -> exportHtml());
        exportButton.setEnabled(false);

        analyzeWarningLabel = new Label(area, SWT.WRAP);
        GridData warningData = new GridData(GridData.FILL_HORIZONTAL);
        warningData.widthHint = 900;
        analyzeWarningLabel.setLayoutData(warningData);
        updateAnalyzeWarning();

        statusLabel = new Label(area, SWT.WRAP);
        GridData statusData = new GridData(GridData.FILL_HORIZONTAL);
        statusData.widthHint = 900;
        statusLabel.setLayoutData(statusData);
        statusLabel.setText("SQL을 입력하고 '① EXPLAIN 실행·분석'을 누르세요. ($1 같은 플레이스홀더가 있으면 EXPLAIN 전에 값을 바인딩해야 합니다)");

        summaryText = new Text(area, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL);
        GridData summaryData = new GridData(GridData.FILL_HORIZONTAL);
        summaryData.heightHint = 56;
        summaryText.setLayoutData(summaryData);
        UIUtils.applyMonospaceFont(summaryText);

        CTabFolder folder = new CTabFolder(area, SWT.TOP | SWT.FLAT);
        folder.setLayoutData(new GridData(GridData.FILL_BOTH));
        folder.setSimple(true);

        CTabItem adviceItem = new CTabItem(folder, SWT.NONE);
        adviceItem.setText("조언 카드 (점수순)");
        adviceItem.setControl(createAdviceComposite(folder));

        CTabItem nodeItem = new CTabItem(folder, SWT.NONE);
        nodeItem.setText("self-time 순위 · 노드별 통계");
        nodeItem.setControl(createNodeComposite(folder));
        folder.setSelection(0);

        detailText = new Text(area, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData detailData = new GridData(GridData.FILL_HORIZONTAL);
        detailData.heightHint = 70;
        detailText.setLayoutData(detailData);
        UIUtils.applyMonospaceFont(detailText);
        detailText.setText("조언 또는 노드를 선택하면 상세가 표시됩니다.");

        return area;
    }

    private Composite createAdviceComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        composite.setLayout(new GridLayout(1, false));
        adviceTable = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        adviceTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        adviceTable.setHeaderVisible(true);
        adviceTable.setLinesVisible(true);
        String[] columns = {"점수", "조언", "상세", "개선안"};
        int[] widths = {50, 240, 300, 360};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(adviceTable, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        adviceTable.addListener(SWT.Selection, e -> {
            if (adviceTable.getSelectionIndex() < 0) {
                return;
            }
            Object data = adviceTable.getItem(adviceTable.getSelectionIndex()).getData();
            if (data instanceof PgDbaExplainPlan.Advice advice) {
                detailText.setText("[" + String.format(Locale.ROOT, "%.0f점", advice.score) + "] " + advice.title + "\n" + advice.detail + "\n\n개선안: " + advice.remediation);
            }
        });
        return composite;
    }

    private Composite createNodeComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        composite.setLayout(new GridLayout(1, false));
        nodeTable = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        nodeTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        nodeTable.setHeaderVisible(true);
        nodeTable.setLinesVisible(true);
        String[] columns = {"#", "노드", "self ms", "self %", "inclusive ms", "loops", "est rows (all loops)", "actual rows (all loops)", "배율", "hit / read", "temp w", "정렬/해시"};
        int[] widths = {36, 260, 80, 60, 90, 70, 110, 120, 70, 110, 60, 180};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(nodeTable, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        nodeTable.addListener(SWT.Selection, e -> showNodeDetail());
        return composite;
    }

    private void showNodeDetail() {
        if (nodeTable.getSelectionIndex() < 0 || plan == null) {
            return;
        }
        Object data = nodeTable.getItem(nodeTable.getSelectionIndex()).getData();
        if (!(data instanceof PgDbaExplainPlan.Node node)) {
            return;
        }
        StringBuilder text = new StringBuilder();
        text.append(node.label()).append("\n");
        text.append("cost ").append(String.format(Locale.ROOT, "%.2f..%.2f", node.startupCost, node.totalCost))
            .append(" · est rows ").append(PgDbaExplainPlan.fmt(node.planRows))
            .append(" · actual rows ").append(PgDbaExplainPlan.fmt(node.actualRows)).append(" · loops ").append(PgDbaExplainPlan.fmt(node.actualLoops))
            .append(" · self ").append(PgDbaExplainPlan.ms(node.selfMs)).append(" (").append(PgDbaExplainPlan.pct(node.selfPct)).append(")\n");
        text.append("buffers: shared hit ").append(node.sharedHit).append(" (own ").append(node.ownSharedHit).append(") · read ").append(node.sharedRead)
            .append(" (own ").append(node.ownSharedRead).append(") · temp read ").append(node.tempRead).append(" · temp written ").append(node.tempWritten).append("\n");
        if (!node.sortMethod.isEmpty()) {
            text.append("sort: ").append(node.sortMethod).append(" · ").append(node.peakMemoryKb).append(" kB");
            if (!node.sortKey.isEmpty()) {
                text.append(" · key: ").append(node.sortKey);
            }
            text.append("\n");
        }
        if (node.hashBatches > 0) {
            text.append("hash batches: ").append(node.hashBatches).append(" / original ").append(node.originalHashBatches).append("\n");
        }
        if (node.heapFetches >= 0) {
            text.append("heap fetches: ").append(node.heapFetches).append("\n");
        }
        if (node.rowsRemovedByFilter >= 0) {
            text.append("rows removed by filter: ").append(node.rowsRemovedByFilter).append("\n");
        }
        if (!node.filter.isEmpty()) {
            text.append("Filter: ").append(node.filter).append("\n");
        }
        if (!node.indexCond.isEmpty()) {
            text.append("Index Cond: ").append(node.indexCond).append("\n");
        }
        if (!node.hashCond.isEmpty()) {
            text.append("Hash Cond: ").append(node.hashCond).append("\n");
        }
        detailText.setText(text.toString());
    }

    private int selectedTimeoutMs() {
        int idx = timeoutCombo.getSelectionIndex();
        return TIMEOUTS[Math.max(0, Math.min(TIMEOUTS.length - 1, idx))];
    }

    /**
     * Shows a prominent red warning when ANALYZE is enabled and the plain (load-free) EXPLAIN info otherwise.
     */
    private void updateAnalyzeWarning() {
        if (analyzeWarningLabel == null || analyzeWarningLabel.isDisposed()) {
            return;
        }
        String timeoutText = PgDbaSafeDdlSupport.formatTimeout(selectedTimeoutMs());
        if (analyzeCheck != null && analyzeCheck.getSelection()) {
            analyzeWarningLabel.setForeground(analyzeWarningLabel.getDisplay().getSystemColor(SWT.COLOR_DARK_RED));
            analyzeWarningLabel.setText("⚠ 주의: ANALYZE는 실제 SQL을 끝까지 실행하므로 대용량 조회·DML 시 운영 DB에 부하와 락이 발생합니다. "
                + "(UPDATE/INSERT/DELETE는 데이터가 실제로 바뀝니다 — 트랜잭션 안에서 실행 후 ROLLBACK 하거나 EXPLAIN만 사용하세요.) "
                + "이 창의 EXPLAIN 세션에만 statement_timeout " + timeoutText + "을 적용하며, 초과하면 57014 오류로 자동 취소됩니다. "
                + "대상 테이블 SELECT 권한이 필요합니다.");
        } else {
            analyzeWarningLabel.setForeground(analyzeWarningLabel.getDisplay().getSystemColor(SWT.COLOR_DARK_GRAY));
            analyzeWarningLabel.setText("현재 모드: 일반 EXPLAIN (ANALYZE 없음) — SQL을 실행하지 않고 추정 실행계획만 조회합니다. 부하·락·데이터 변경 없음. "
                + "statement_timeout " + timeoutText + " 적용 · 대상 테이블 SELECT 권한이 필요합니다. "
                + "실제 실행 통계(actual rows/time)가 필요할 때만 ANALYZE를 체크하세요.");
        }
        analyzeWarningLabel.getParent().layout(true, true);
    }

    private void runExplain() {
        String text = sqlText.getText().trim();
        if (text.isEmpty()) {
            statusLabel.setText("SQL이 비어 있습니다.");
            return;
        }
        if (text.startsWith("[") || text.startsWith("{")) {
            // pasted plan JSON
            try {
                applyPlan(PgDbaExplainPlan.parse(text, ""));
                statusLabel.setText("붙여넣은 EXPLAIN JSON을 분석했습니다.");
            } catch (IOException e) {
                statusLabel.setText("JSON 해석 실패: " + e.getMessage());
                MessageDialog.openError(getShell(), "EXPLAIN 병목 분석", "EXPLAIN JSON을 해석하지 못했습니다.\n" + e.getMessage());
            }
            return;
        }
        List<String> statements = PgDbaSql.splitStatements(text);
        if (statements.isEmpty()) {
            statusLabel.setText("실행할 SQL 문장이 없습니다.");
            return;
        }
        String query = statements.get(0).trim();
        while (query.endsWith(";")) {
            query = query.substring(0, query.length() - 1).trim();
        }
        boolean analyze = analyzeCheck.getSelection();
        String explainSql = "EXPLAIN (" + (analyze ? "ANALYZE, " : "") + "BUFFERS, FORMAT JSON) " + query;
        int timeoutMs = selectedTimeoutMs();
        statusLabel.setText(analyze ? "EXPLAIN (ANALYZE) 실행 중... (실제 실행 · " + PgDbaSafeDdlSupport.formatTimeout(timeoutMs) + " 상한)" : "EXPLAIN 실행 중... (실제 실행 안 함)");
        runButton.setEnabled(false);
        try {
            PgDbaQueryService.Table table = UIUtils.runWithDialog(monitor ->
                PgDbaQueryService.queryOnce(monitor, target.database, "EXPLAIN 병목 분석", explainSql, timeoutMs));
            if (table == null || table.rowCount() == 0) {
                statusLabel.setText("EXPLAIN 결과가 비어 있습니다.");
                return;
            }
            Object value = table.get(0, 0);
            String json = value == null ? "" : String.valueOf(value);
            if (json.startsWith("\"") && json.endsWith("\"") && json.length() > 1) {
                json = json.substring(1, json.length() - 1).replace("\\\"", "\"");
            }
            applyPlan(PgDbaExplainPlan.parse(json, query));
            statusLabel.setText("분석 완료 · EXPLAIN (" + (analyze ? "ANALYZE, BUFFERS, FORMAT JSON — 실제 실행" : "BUFFERS, FORMAT JSON — 실제 실행 안 함") + ") · 제한 시간 "
                + PgDbaSafeDdlSupport.formatTimeout(timeoutMs));
        } catch (DBException e) {
            log.error("EXPLAIN failed", e);
            statusLabel.setText("EXPLAIN 실패: " + PgDbaSql.oneLine(e.getMessage()));
            String state = PgDbaQueryService.sqlState(e);
            if ("57014".equals(state)) {
                MessageDialog.openError(getShell(), "EXPLAIN 병목 분석", "제한 시간(" + PgDbaSafeDdlSupport.formatTimeout(timeoutMs) + ") 안에 끝나지 않아 취소되었습니다.\n" + e.getMessage());
            } else {
                MessageDialog.openError(getShell(), "EXPLAIN 병목 분석", e.getMessage());
            }
        } catch (IOException e) {
            log.error("EXPLAIN JSON parse failed", e);
            statusLabel.setText("JSON 해석 실패: " + e.getMessage());
            MessageDialog.openError(getShell(), "EXPLAIN 병목 분석", "EXPLAIN JSON을 해석하지 못했습니다.\n" + e.getMessage());
        } finally {
            runButton.setEnabled(true);
        }
    }

    private void applyPlan(@NotNull PgDbaExplainPlan parsed) {
        plan = parsed;
        summaryText.setText(parsed.summaryText());
        adviceTable.removeAll();
        for (PgDbaExplainPlan.Advice advice : parsed.getAdvice()) {
            TableItem item = new TableItem(adviceTable, SWT.NONE);
            item.setText(0, String.format(Locale.ROOT, "%.0f", advice.score));
            item.setText(1, advice.title);
            item.setText(2, advice.detail);
            item.setText(3, advice.remediation);
            item.setData(advice);
        }
        if (adviceTable.getItemCount() == 0) {
            TableItem item = new TableItem(adviceTable, SWT.NONE);
            item.setText(0, "-");
            item.setText(1, "뚜렷한 병목 신호가 없습니다");
            item.setText(2, "spill·추정 오차·저캐시·필터 제거 등 규칙에 걸린 항목이 없습니다.");
            item.setText(3, "self-time 순위 표에서 상대 비중이 큰 노드를 확인하세요.");
        }
        nodeTable.removeAll();
        for (PgDbaExplainPlan.Node node : parsed.getSelfTimeRanking()) {
            TableItem item = new TableItem(nodeTable, SWT.NONE);
            StringBuilder indent = new StringBuilder();
            for (int i = 0; i < node.depth; i++) {
                indent.append("  ");
            }
            item.setText(0, String.valueOf(node.index + 1));
            item.setText(1, indent + node.label());
            item.setText(2, String.format(Locale.ROOT, "%.3f", node.selfMs));
            item.setText(3, String.format(Locale.ROOT, "%.1f%%", node.selfPct));
            item.setText(4, String.format(Locale.ROOT, "%.3f", node.inclusiveMs));
            item.setText(5, PgDbaExplainPlan.fmt(node.actualLoops));
            item.setText(6, PgDbaExplainPlan.fmt(node.estRowsAllLoops));
            item.setText(7, PgDbaExplainPlan.fmt(node.actRowsAllLoops));
            item.setText(8, String.format(Locale.ROOT, "%.1fx", node.misEstimateRatio));
            item.setText(9, node.sharedHit + " / " + node.sharedRead);
            item.setText(10, String.valueOf(node.tempWritten));
            String extra = "";
            if (!node.sortMethod.isEmpty()) {
                extra = node.sortMethod + (node.peakMemoryKb > 0 ? " " + node.peakMemoryKb + "kB" : "");
            } else if (node.hashBatches > 0) {
                extra = "batches " + node.hashBatches;
            }
            item.setText(11, extra);
            item.setData(node);
        }
        if (nodeTable.getItemCount() > 0) {
            nodeTable.select(0);
            showNodeDetail();
        }
        exportButton.setEnabled(true);
    }

    private void exportHtml() {
        PgDbaExplainPlan current = plan;
        if (current == null) {
            MessageDialog.openInformation(getShell(), "PEV2 오프라인 HTML 내보내기", "먼저 EXPLAIN을 분석하세요.");
            return;
        }
        try {
            PgDbaExplainPlan.ExportResult result = UIUtils.runWithDialog(monitor -> current.buildOfflineHtml());
            if (result == null) {
                return;
            }
            Path dir = PgDbaLocalStore.rootDir().resolve("pg-dba-explain");
            Files.createDirectories(dir);
            Path file = dir.resolve("explain-" + FILE_STAMP.format(LocalDateTime.now()) + ".html");
            Files.writeString(file, result.html, StandardCharsets.UTF_8);
            String message = "오프라인 단일 HTML 파일로 저장했습니다.\n\n" + file.toAbsolutePath()
                + "\n\n" + (result.pev2 ? "PEV2 뷰어 자산(Vue/Bootstrap/PEV2)을 내려받아 파일 안에 인라인했습니다 — 네트워크 없이 열립니다."
                : "PEV2 자산을 내려받지 못해 내장 뷰어 HTML로 저장했습니다 (오프라인에서도 열림).")
                + "\n\n지금 브라우저로 열까요?";
            if (MessageDialog.openQuestion(getShell(), "PEV2 오프라인 HTML 내보내기", message)) {
                try {
                    Program.launch(file.toAbsolutePath().toString());
                } catch (RuntimeException e) {
                    log.debug("Can't launch browser for " + file, e);
                }
            }
        } catch (DBException e) {
            MessageDialog.openError(getShell(), "PEV2 오프라인 HTML 내보내기", String.valueOf(e.getMessage()));
        } catch (IOException e) {
            log.error("Can't write explain HTML", e);
            MessageDialog.openError(getShell(), "PEV2 오프라인 HTML 내보내기", "파일을 쓰지 못했습니다.\n" + e.getMessage());
        }
    }
}
