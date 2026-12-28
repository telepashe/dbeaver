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
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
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

import java.util.List;

/**
 * Safe DDL Runner dialog: pre-flight lock / long transaction check, DDL lint, lock_timeout / statement_timeout
 * wrapping (transactional or session level for CONCURRENTLY / VACUUM) and guarded execution.
 */
public class PgDbaSafeDdlDialog extends BaseDialog {

    private static final Log log = Log.getLog(PgDbaSafeDdlDialog.class);
    private static final int[] LOCK_TIMEOUTS = {1000, 2000, 5000, 10000, 30000};
    private static final String[] LOCK_LABELS = {"1s", "2s (권장)", "5s", "10s", "30s"};
    private static final int[] STATEMENT_TIMEOUTS = {30000, 60000, 300000, 600000};
    private static final String[] STATEMENT_LABELS = {"30s", "60s (권장)", "5min", "10min"};

    private final PgDbaTarget target;

    private Text sqlText;
    private Combo lockTimeoutCombo;
    private Combo statementTimeoutCombo;
    private Label summaryLabel;
    private Table lintTable;
    private Table lockTable;
    private Text wrappedSqlText;
    private Text resultText;
    private Button executeButton;

    @Nullable
    private PgDbaSafeDdlSupport.Analysis lastAnalysis;
    private String lastAnalyzedSql = "";

    public PgDbaSafeDdlDialog(@Nullable Shell parentShell, @NotNull PgDbaTarget target, @NotNull String sql) {
        super(parentShell, "안전 DDL 실행 (Safe DDL Runner) — " + target.database.getName(), null);
        this.target = target;
        this.lastAnalyzedSql = sql;
    }

    @Override
    protected Point getInitialSize() {
        Point size = super.getInitialSize();
        return new Point(Math.max(size.x, 1000), Math.max(size.y, 840));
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
        areaData.widthHint = 920;
        areaData.heightHint = 720;
        area.setLayoutData(areaData);

        Label targetLabel = new Label(area, SWT.NONE);
        targetLabel.setText("대상: " + target.dataSource.getContainer().getName() + " / " + target.database.getName()
            + "  ·  확인 후 별도 auto-commit 세션에서 실행합니다 (SQL 에디터 트랜잭션과 무관).");

        Label principleLabel = new Label(area, SWT.WRAP);
        GridData principleData = new GridData(GridData.FILL_HORIZONTAL);
        principleData.widthHint = 880;
        principleLabel.setLayoutData(principleData);
        principleLabel.setText("자동 보호 원리 — ① [분석 (Pre-flight)]은 SELECT만으로 DDL lint와 대상 테이블의 대기 락·긴 트랜잭션(pg_locks / pg_stat_activity)을 미리 확인합니다. "
            + "② [타임아웃 적용 실행]은 BEGIN; SET LOCAL lock_timeout·statement_timeout; … COMMIT; 으로 감싸 실행합니다(CONCURRENTLY·VACUUM 처럼 트랜잭션 안에서 못 쓰는 명령은 BEGIN 없이 SET 후 RESET하는 세션 레벨 래핑). "
            + "lock_timeout은 락을 그 시간 안에 못 잡으면 55P03으로 빠르게 실패해 뒤따르는 쿼리 대기를 막고, statement_timeout은 한 문장이 그 시간을 넘으면 57014로 서버가 취소합니다. "
            + "이 두 값은 이 실행 세션의 lock_timeout·statement_timeout을 이 창에서 고른 값으로 맞춥니다.");

        Label cautionLabel = new Label(area, SWT.WRAP);
        GridData cautionData = new GridData(GridData.FILL_HORIZONTAL);
        cautionData.widthHint = 880;
        cautionLabel.setLayoutData(cautionData);
        cautionLabel.setForeground(area.getDisplay().getSystemColor(SWT.COLOR_DARK_RED));
        cautionLabel.setText("⚠ 주의 — lock_timeout은 이미 잡은 락이나 작업 자체의 소요 시간은 제한하지 않습니다. 타임아웃으로 취소돼도 트랜잭션 래핑은 전부 롤백되지만, "
            + "세션 레벨 래핑(CONCURRENTLY·VACUUM)은 일부만 완료된 채 남을 수 있습니다(예: INVALID 인덱스). "
            + "실행 전 pg_dump 등 백업을 권장하며, [분석] 후 원본 SQL을 고치면 [타임아웃 적용 실행] 시 자동으로 다시 분석한 뒤 실행합니다.");

        Composite sqlRow = new Composite(area, SWT.NONE);
        sqlRow.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout sqlRowLayout = new GridLayout(1, false);
        sqlRowLayout.marginHeight = 0;
        sqlRowLayout.marginWidth = 0;
        sqlRow.setLayout(sqlRowLayout);
        new Label(sqlRow, SWT.NONE).setText("실행할 SQL (에디터에서 가져온 현재 문장/선택 문장 — 수정 가능)");
        sqlText = new Text(sqlRow, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData sqlData = new GridData(GridData.FILL_HORIZONTAL);
        sqlData.heightHint = 100;
        sqlText.setLayoutData(sqlData);
        UIUtils.applyMonospaceFont(sqlText);
        sqlText.setText(lastAnalyzedSql);

        Composite options = new Composite(area, SWT.NONE);
        options.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout optionsLayout = new GridLayout(8, false);
        optionsLayout.marginHeight = 0;
        optionsLayout.marginWidth = 0;
        options.setLayout(optionsLayout);

        new Label(options, SWT.NONE).setText("lock_timeout");
        lockTimeoutCombo = new Combo(options, SWT.READ_ONLY | SWT.DROP_DOWN);
        lockTimeoutCombo.setItems(LOCK_LABELS);
        lockTimeoutCombo.select(1);
        lockTimeoutCombo.setToolTipText("AccessExclusive 락을 이 시간 넘게 못 잡으면 실패합니다(55P03). 뒤따르는 쿼리 줄서기를 막습니다.");

        new Label(options, SWT.NONE).setText("statement_timeout");
        statementTimeoutCombo = new Combo(options, SWT.READ_ONLY | SWT.DROP_DOWN);
        statementTimeoutCombo.setItems(STATEMENT_LABELS);
        statementTimeoutCombo.select(1);
        statementTimeoutCombo.setToolTipText("한 문장이 이 시간을 넘으면 서버가 취소(57014)합니다. 큰 테이블의 인덱스 생성·ALTER TABLE은 오래 걸릴 수 있으니 작업 크기에 맞게 조정하세요.");

        Button analyzeButton = new Button(options, SWT.PUSH);
        analyzeButton.setText("① 분석 (Pre-flight)");
        analyzeButton.addListener(SWT.Selection, e -> runAnalysis());

        executeButton = new Button(options, SWT.PUSH);
        executeButton.setText("② 타임아웃 적용 실행");
        executeButton.addListener(SWT.Selection, e -> execute());
        executeButton.setEnabled(false);

        summaryLabel = new Label(area, SWT.WRAP);
        GridData summaryData = new GridData(GridData.FILL_HORIZONTAL);
        summaryData.widthHint = 860;
        summaryLabel.setLayoutData(summaryData);
        summaryLabel.setText("'① 분석'을 눌러 DDL lint와 대기 락/긴 트랜잭션을 확인하세요.");

        new Label(area, SWT.NONE).setText("DDL Lint 결과 (심각도 · 규칙 · 내용 · 제안)");
        lintTable = new Table(area, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData lintData = new GridData(GridData.FILL_HORIZONTAL);
        lintData.heightHint = 100;
        lintTable.setLayoutData(lintData);
        lintTable.setHeaderVisible(true);
        lintTable.setLinesVisible(true);
        String[] lintColumns = {"심각도", "규칙", "내용", "제안"};
        int[] lintWidths = {70, 210, 320, 300};
        for (int i = 0; i < lintColumns.length; i++) {
            UIUtils.createTableColumn(lintTable, SWT.LEFT, lintColumns[i]).setWidth(lintWidths[i]);
        }

        new Label(area, SWT.NONE).setText("대상 테이블 락 · 긴 트랜잭션 (pg_locks / pg_stat_activity)");
        lockTable = new Table(area, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData lockData = new GridData(GridData.FILL_HORIZONTAL);
        lockData.heightHint = 80;
        lockTable.setLayoutData(lockData);
        lockTable.setHeaderVisible(true);
        lockTable.setLinesVisible(true);
        String[] lockColumns = {"PID", "사용자", "상태", "락 모드", "granted", "xact 경과", "대상", "쿼리"};
        int[] lockWidths = {60, 100, 130, 140, 60, 110, 120, 280};
        for (int i = 0; i < lockColumns.length; i++) {
            UIUtils.createTableColumn(lockTable, SWT.LEFT, lockColumns[i]).setWidth(lockWidths[i]);
        }

        new Label(area, SWT.NONE).setText("적용될 SQL (타임아웃 래핑 포함 미리보기)");
        wrappedSqlText = new Text(area, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData wrappedData = new GridData(GridData.FILL_BOTH);
        wrappedData.heightHint = 120;
        wrappedSqlText.setLayoutData(wrappedData);
        UIUtils.applyMonospaceFont(wrappedSqlText);

        new Label(area, SWT.NONE).setText("실행 결과");
        resultText = new Text(area, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData resultData = new GridData(GridData.FILL_HORIZONTAL);
        resultData.heightHint = 60;
        resultText.setLayoutData(resultData);
        UIUtils.applyMonospaceFont(resultText);

        return area;
    }

    private int selectedLockTimeout() {
        int idx = lockTimeoutCombo.getSelectionIndex();
        return LOCK_TIMEOUTS[Math.max(0, Math.min(LOCK_TIMEOUTS.length - 1, idx))];
    }

    private int selectedStatementTimeout() {
        int idx = statementTimeoutCombo.getSelectionIndex();
        return STATEMENT_TIMEOUTS[Math.max(0, Math.min(STATEMENT_TIMEOUTS.length - 1, idx))];
    }

    private void runAnalysis() {
        String sql = sqlText.getText();
        if (sql == null || sql.isBlank()) {
            summaryLabel.setText("실행할 SQL이 비어 있습니다.");
            return;
        }
        int lockMs = selectedLockTimeout();
        int stmtMs = selectedStatementTimeout();
        summaryLabel.setText("분석 중...");
        try {
            Object[] result = UIUtils.runWithDialog(monitor -> {
                PgDbaSafeDdlSupport.Analysis analysis = PgDbaSafeDdlSupport.analyze(sql, lockMs, stmtMs);
                List<PgDbaSafeDdlSupport.LockRow> locks = PgDbaSafeDdlSupport.checkLocks(monitor, target, analysis.targetTables);
                return new Object[]{analysis, locks};
            });
            if (result == null) {
                return;
            }
            PgDbaSafeDdlSupport.Analysis analysis = (PgDbaSafeDdlSupport.Analysis) result[0];
            @SuppressWarnings("unchecked")
            List<PgDbaSafeDdlSupport.LockRow> locks = (List<PgDbaSafeDdlSupport.LockRow>) result[1];
            applyAnalysis(sql, analysis, locks);
        } catch (DBException e) {
            log.error("Safe DDL analysis failed", e);
            summaryLabel.setText("분석 실패: " + e.getMessage());
        }
    }

    private void applyAnalysis(@NotNull String sql, @NotNull PgDbaSafeDdlSupport.Analysis analysis, @NotNull List<PgDbaSafeDdlSupport.LockRow> locks) {
        lastAnalyzedSql = sql;
        lastAnalysis = analysis;

        lintTable.removeAll();
        for (PgDbaSafeDdlSupport.LintItem lint : analysis.lints) {
            TableItem item = new TableItem(lintTable, SWT.NONE);
            item.setText(0, lint.severity);
            item.setText(1, lint.rule);
            item.setText(2, lint.message);
            item.setText(3, lint.suggestion);
        }
        lockTable.removeAll();
        for (PgDbaSafeDdlSupport.LockRow lock : locks) {
            TableItem item = new TableItem(lockTable, SWT.NONE);
            item.setText(0, String.valueOf(lock.pid));
            item.setText(1, lock.user);
            item.setText(2, lock.state);
            item.setText(3, lock.mode);
            item.setText(4, lock.granted ? "true" : "false (대기)");
            item.setText(5, lock.xactAge);
            item.setText(6, lock.relation);
            item.setText(7, lock.query);
        }
        wrappedSqlText.setText(analysis.wrappedSql);
        StringBuilder summary = new StringBuilder();
        summary.append("문장 ").append(analysis.statements.size()).append("개 · ")
            .append(analysis.mode == PgDbaSafeDdlSupport.WrapMode.TRANSACTIONAL
                ? "트랜잭션 래핑 (BEGIN; SET LOCAL lock_timeout/statement_timeout; ...; COMMIT;)"
                : "세션 레벨 래핑 (CONCURRENTLY/VACUUM 등 트랜잭션 불가 명령 — BEGIN 없이 SET 후 RESET)")
            .append(" · lint ERROR ").append(analysis.errorCount).append(" / WARN ").append(analysis.warningCount);
        if (!analysis.targetTables.isEmpty()) {
            summary.append(" · 대상: ").append(String.join(", ", analysis.targetTables));
        }
        if (!locks.isEmpty()) {
            summary.append(" · ⚠ 락/긴 트랜잭션 ").append(locks.size()).append("건 감지 — 55P03으로 빠르게 실패할 수 있음");
        } else {
            summary.append(" · 락/긴 트랜잭션 없음");
        }
        summaryLabel.setText(summary.toString());
        summaryLabel.getParent().layout(true, true);
        executeButton.setEnabled(true);
    }

    private void execute() {
        String sql = sqlText.getText();
        if (lastAnalysis == null || !sql.equals(lastAnalyzedSql)) {
            runAnalysis();
        }
        PgDbaSafeDdlSupport.Analysis analysis = lastAnalysis;
        if (analysis == null || analysis.wrappedSql.isEmpty()) {
            return;
        }
        if (analysis.hasErrors() || analysis.errorCount > 0) {
            boolean go = UIUtils.confirmAction(getShell(), "Safe DDL Runner",
                "DDL lint ERROR " + analysis.errorCount + "건이 있습니다. 정말 계속할까요?\n\n" + analysis.wrappedSql);
            if (!go) {
                return;
            }
        }
        long start = System.currentTimeMillis();
        try {
            UIUtils.runWithDialog(monitor -> {
                PgDbaQueryService.executeOnce(monitor, target.database, "Safe DDL 실행", analysis.wrappedSql, 0);
                return Boolean.TRUE;
            });
            long elapsed = System.currentTimeMillis() - start;
            String message = "완료 (" + elapsed + " ms)\n\n" + analysis.wrappedSql;
            resultText.setText(message);
            MessageDialog.openInformation(getShell(), "Safe DDL Runner", "SQL을 실행했습니다. (" + elapsed + " ms)");
        } catch (DBException e) {
            log.error("Safe DDL execution failed", e);
            String state = PgDbaQueryService.sqlState(e);
            StringBuilder message = new StringBuilder();
            message.append("실패");
            if ("55P03".equals(state)) {
                message.append(" — lock_timeout으로 중단되었습니다 (다른 세션이 락을 보유/대기 중).\n")
                    .append("  ① 분석을 다시 실행해 블로커 PID를 확인하고, ② 긴 트랜잭션을 정리하거나 lock_timeout을 늘려 재시도하세요.");
            } else if ("57014".equals(state)) {
                message.append(" — statement_timeout으로 중단되었습니다. 작업을 나누거나 statement_timeout을 늘리세요.");
            } else if ("25001".equals(state)) {
                message.append(" — 트랜잭션 블록 안에서 실행할 수 없는 명령입니다.");
            }
            message.append("\n\n").append(e.getMessage());
            resultText.setText(message.toString());
            MessageDialog.openError(getShell(), "Safe DDL Runner", message.toString());
        }
    }
}
