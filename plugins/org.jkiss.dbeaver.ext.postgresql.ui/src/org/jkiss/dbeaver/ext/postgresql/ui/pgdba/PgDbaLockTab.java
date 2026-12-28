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
import org.eclipse.swt.custom.SashForm;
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
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeColumn;
import org.eclipse.swt.widgets.TreeItem;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.ui.UIUtils;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tab 3 — 블로킹 락 트리(pg_blocking_pids) · Idle/좀비 세션 조회 + 조치 방법 참고용 샘플 SQL(복사 전용).
 */
public class PgDbaLockTab extends PgDbaAbstractTab {

    private static final class SessionRow {
        int pid;
        String user = "";
        String db = "";
        String app = "";
        String clientAddr = "";
        String state = "";
        String waitType = "";
        String waitEvent = "";
        String backendType = "";
        Timestamp xactStart;
        Timestamp queryStart;
        Timestamp stateChange;
        Timestamp waitStart;
        long xactAgeSec;
        long queryAgeSec;
        long stateAgeSec;
        long waitAgeSec;
        List<Integer> blockers = new ArrayList<>();
        String queryShort = "";
        String queryFull = "";

        boolean isClientBackend() {
            return backendType.isEmpty() || "client backend".equalsIgnoreCase(backendType);
        }

        boolean isProtected() {
            return !isClientBackend() || "rdsadmin".equalsIgnoreCase(user);
        }
    }

    private static final class PreparedRow {
        String gid;
        String owner;
        String database;
        String prepared;
        String age;
    }

    private final List<SessionRow> sessions = new ArrayList<>();
    private final List<PreparedRow> preparedRows = new ArrayList<>();
    private final List<SessionRow> zombieRows = new ArrayList<>();

    private Tree lockTree;
    private Text detailText;
    private Table zombieTable;
    private Table preparedTable;
    private Combo thresholdCombo;
    private Button includeIdleCheck;
    private Button sessionActionButton;
    private Text prescriptionText;
    private Label lockSummaryLabel;

    public PgDbaLockTab(@NotNull PgDbaDashboardEditor editor) {
        super(editor, PgDbaConstants.TAB_LOCKS, "블로킹 락 트리 · Idle/좀비 세션");
    }

    @Override
    protected void createContent(@NotNull Composite parent) {
        PgDbaOps.createTabBanner(parent,
            "블로킹 락 트리(pg_blocking_pids) · Idle/좀비 세션 · Prepared 트랜잭션 조회",
            false,
            "락 트리·세션 표·prepared 표 조회는 모두 SELECT 전용입니다. pg_cancel_backend / pg_terminate_backend / ALTER ROLE timeout 은 "
                + "이 대시보드에서 실행하지 않으며, 선택한 세션 기준의 조치 샘플 SQL을 [선택 세션 조치 SQL 보기]와 아래 [참고: 조치 샘플 SQL] 탭에서 복사해 "
                + "SQL 에디터에서 직접 실행하세요. 자기 세션·rdsadmin·background worker는 자동 제외됩니다.",
            "불러오기 / 새로고침", () -> reload(true));

        Composite toolbar = new Composite(parent, SWT.NONE);
        toolbar.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout toolbarLayout = new GridLayout(4, false);
        toolbarLayout.marginWidth = 0;
        toolbarLayout.marginHeight = 0;
        toolbar.setLayout(toolbarLayout);

        new Label(toolbar, SWT.NONE).setText("좀비/장기 세션 임계");
        thresholdCombo = new Combo(toolbar, SWT.READ_ONLY | SWT.DROP_DOWN);
        thresholdCombo.setItems("1분", "5분", "30분");
        thresholdCombo.select(1);
        thresholdCombo.addListener(SWT.Selection, e -> populateZombieTable());

        includeIdleCheck = new Button(toolbar, SWT.CHECK);
        includeIdleCheck.setText("idle 세션 포함");
        includeIdleCheck.addListener(SWT.Selection, e -> populateZombieTable());

        lockSummaryLabel = new Label(toolbar, SWT.NONE);
        lockSummaryLabel.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        lockSummaryLabel.setText("");

        SashForm sash = new SashForm(parent, SWT.VERTICAL);
        sash.setLayoutData(new GridData(GridData.FILL_BOTH));

        Composite topComposite = new Composite(sash, SWT.NONE);
        GridLayout topLayout = new GridLayout(1, false);
        topLayout.marginWidth = 0;
        topLayout.marginHeight = 0;
        topComposite.setLayout(topLayout);
        new Label(topComposite, SWT.NONE).setText("블로킹 락 트리 (pg_blocking_pids — 루트: 다른 세션을 막고 있는 세션, 자식: 차단된 세션)");
        lockTree = new Tree(topComposite, SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        lockTree.setLayoutData(new GridData(GridData.FILL_BOTH));
        lockTree.setHeaderVisible(true);
        lockTree.setLinesVisible(true);
        String[] treeColumns = {"세션 (pid · user@db)", "상태", "대기 이벤트", "대기 시간", "xact 경과", "앱 / 클라이언트", "쿼리"};
        int[] treeWidths = {260, 110, 150, 80, 90, 180, 420};
        for (int i = 0; i < treeColumns.length; i++) {
            TreeColumn column = UIUtils.createTreeColumn(lockTree, SWT.LEFT, treeColumns[i]);
            column.setWidth(treeWidths[i]);
        }
        lockTree.addListener(SWT.Selection, e -> {
            showTreeDetail();
            updateActionButtons();
            updatePrescriptionText();
        });

        detailText = new Text(topComposite, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData detailData = new GridData(GridData.FILL_HORIZONTAL);
        detailData.heightHint = 70;
        detailText.setLayoutData(detailData);
        UIUtils.applyMonospaceFont(detailText);

        CTabFolder bottomFolder = new CTabFolder(sash, SWT.TOP | SWT.FLAT);
        bottomFolder.setSimple(true);

        CTabItem zombieTab = new CTabItem(bottomFolder, SWT.NONE);
        zombieTab.setText("Idle / 좀비 · 장시간 세션 (다중 선택 → 조치 SQL 보기)");
        zombieTab.setControl(createZombieComposite(bottomFolder));

        CTabItem preparedTab = new CTabItem(bottomFolder, SWT.NONE);
        preparedTab.setText("Prepared transactions (pg_prepared_xacts)");
        preparedTab.setControl(createPreparedComposite(bottomFolder));

        CTabItem prescriptionTab = new CTabItem(bottomFolder, SWT.NONE);
        prescriptionTab.setText("참고: 조치 샘플 SQL (복사 전용)");
        prescriptionTab.setControl(createPrescriptionComposite(bottomFolder));
        bottomFolder.setSelection(0);

        sash.setWeights(50, 50);
    }

    private Composite createZombieComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);

        Composite actions = new Composite(composite, SWT.NONE);
        actions.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout actionsLayout = new GridLayout(2, false);
        actionsLayout.marginWidth = 0;
        actionsLayout.marginHeight = 0;
        actions.setLayout(actionsLayout);

        sessionActionButton = new Button(actions, SWT.PUSH);
        sessionActionButton.setText("선택 세션 조치 SQL 보기");
        sessionActionButton.setToolTipText("조회·복사 전용(자동 실행 없음) — 선택한 세션 PID 기준의 pg_cancel_backend(쿼리 취소) / pg_terminate_backend(세션 종료) 샘플 SQL을 만들어 보여 주고 복사만 합니다. SQL 에디터에서 직접 실행하세요.");
        sessionActionButton.addListener(SWT.Selection, e -> showSessionActionSql());

        Label hint = new Label(actions, SWT.WRAP);
        hint.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        hint.setText("자동 실행 없음 — 자기 세션 · rdsadmin · background worker는 샘플 SQL 대상에서 자동 제외됩니다.");

        zombieTable = new Table(composite, SWT.MULTI | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        zombieTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        zombieTable.setHeaderVisible(true);
        zombieTable.setLinesVisible(true);
        String[] columns = {"PID", "사용자", "DB", "상태", "경과(idle/쿼리)", "xact 경과", "앱", "클라이언트", "쿼리"};
        int[] widths = {70, 120, 110, 190, 110, 90, 150, 120, 420};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(zombieTable, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        zombieTable.addListener(SWT.Selection, e -> {
            updateActionButtons();
            updatePrescriptionText();
        });
        return composite;
    }

    private Composite createPrescriptionComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);

        Composite actions = new Composite(composite, SWT.NONE);
        actions.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout actionsLayout = new GridLayout(2, false);
        actionsLayout.marginWidth = 0;
        actionsLayout.marginHeight = 0;
        actions.setLayout(actionsLayout);

        Label hint = new Label(actions, SWT.WRAP);
        hint.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        hint.setText("참고용 샘플 SQL입니다 — 대시보드는 실행하지 않습니다. 새 세션부터 적용되는 Role timeout 처방과 선택한 세션의 cancel/terminate 샘플을 보여 줍니다.");

        Button copyButton = new Button(actions, SWT.PUSH);
        copyButton.setText("샘플 SQL 복사");
        copyButton.setToolTipText("복사 전용(실행 안 함) — 아래 참고 샘플 SQL 전체를 클립보드에 복사합니다.");
        copyButton.addListener(SWT.Selection, e -> copyPrescription());

        prescriptionText = new Text(composite, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        prescriptionText.setLayoutData(new GridData(GridData.FILL_BOTH));
        UIUtils.applyMonospaceFont(prescriptionText);
        return composite;
    }

    private Composite createPreparedComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);
        Label hint = new Label(composite, SWT.WRAP);
        hint.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        hint.setText("Prepared transaction은 블로커 pid 0으로 나타나며, 락·xmin을 잡아 vacuum과 장애 복구를 방해합니다. COMMIT/ROLLBACK PREPARED는 SQL 에디터에서 실행하세요.");
        preparedTable = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        preparedTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        preparedTable.setHeaderVisible(true);
        preparedTable.setLinesVisible(true);
        String[] columns = {"GID", "소유자", "DB", "준비 시각", "경과"};
        int[] widths = {260, 140, 140, 170, 100};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(preparedTable, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        return composite;
    }

    private void updateActionButtons() {
        boolean selected = false;
        if (zombieTable != null && !zombieTable.isDisposed() && zombieTable.getSelectionCount() > 0) {
            selected = true;
        }
        if (!selected && lockTree != null && !lockTree.isDisposed()) {
            TreeItem[] items = lockTree.getSelection();
            if (items.length > 0 && items[0].getData() instanceof SessionRow) {
                selected = true;
            }
        }
        if (sessionActionButton != null && !sessionActionButton.isDisposed()) {
            sessionActionButton.setEnabled(selected);
        }
    }

    private void showTreeDetail() {
        TreeItem[] items = lockTree.getSelection();
        if (items.length == 0 || !(items[0].getData() instanceof SessionRow row)) {
            return;
        }
        StringBuilder text = new StringBuilder();
        text.append("pid=").append(row.pid).append(" user=").append(row.user).append(" db=").append(row.db)
            .append(" state=").append(row.state).append(" app=").append(row.app)
            .append(" client=").append(row.clientAddr).append(" backend=").append(row.backendType).append("\n")
            .append("blocked by=").append(row.blockers).append(" · wait=").append(row.waitType).append("/").append(row.waitEvent)
            .append(" · xact_age=").append(row.xactAgeSec).append("s · wait_age=").append(row.waitAgeSec).append("s\n")
            .append(row.queryFull == null ? "" : row.queryFull);
        detailText.setText(text.toString());
    }

    /**
     * Builds the read-only reference prescription SQL (Role timeouts + selected session cancel/terminate samples).
     * Nothing is executed by the dashboard.
     */
    @NotNull
    private String buildPrescriptionSql() {
        String role = "";
        List<SessionRow> selected = selectedSessions();
        if (!selected.isEmpty()) {
            role = selected.get(0).user;
        }
        if (role.isEmpty() && serverInfo != null) {
            role = serverInfo.userName;
        }
        StringBuilder sql = new StringBuilder();
        sql.append("-- 참고용 조치 샘플 SQL — 대시보드는 실행하지 않습니다. SQL 에디터에서 검토 후 직접 실행하세요.\n");
        sql.append("-- 1) Role timeout 처방: 앞으로 새로 접속하는 세션부터 적용됩니다 (이미 맺힌 세션에는 적용되지 않음).\n");
        if (role.isEmpty()) {
            sql.append("-- (세션을 선택하거나 연결되면 역할 이름이 여기에 표시됩니다)\n");
            sql.append("ALTER ROLE <role> SET idle_in_transaction_session_timeout = '5min';\n");
            sql.append("ALTER ROLE <role> SET idle_session_timeout = '30min';\n");
            sql.append("ALTER ROLE <role> SET statement_timeout = '60s';\n");
        } else {
            String ident = PgDbaSql.quoteIdent(role);
            sql.append("ALTER ROLE ").append(ident).append(" SET idle_in_transaction_session_timeout = '5min';\n");
            sql.append("ALTER ROLE ").append(ident).append(" SET idle_session_timeout = '30min';\n");
            sql.append("ALTER ROLE ").append(ident).append(" SET statement_timeout = '60s';\n");
        }
        sql.append("-- idle_in_transaction_session_timeout: 트랜잭션을 열어 둔 idle 세션을 강제 종료 (락·xmin 점유 방지)\n");
        sql.append("-- idle_session_timeout: PG14+ — 유휴 세션 종료 (PgBouncer 등 풀러 경유 연결이면 풀러 설정을 먼저 확인)\n");
        sql.append("-- statement_timeout: 장시간 쿼리 상한 (애플리케이션 특성에 맞게 조정)\n\n");
        sql.append("-- 2) 실행 중인 세션 조치 샘플 (선택한 세션의 실제 PID가 아래에 채워집니다)\n");
        List<String> pids = new ArrayList<>();
        for (SessionRow row : selected) {
            if (!row.isProtected() && !pids.contains(String.valueOf(row.pid))) {
                pids.add(String.valueOf(row.pid));
            }
        }
        String pidList = pids.isEmpty() ? "<pid>" : String.join(", ", pids);
        sql.append("-- (A) 실행 중인 쿼리만 취소\n");
        sql.append("SELECT pg_catalog.pg_cancel_backend(").append(pids.isEmpty() ? "<pid>" : pids.get(0)).append(");\n");
        sql.append("-- (B) 세션 강제 종료 (진행 중 트랜잭션 롤백)\n");
        sql.append("SELECT pg_catalog.pg_terminate_backend(").append(pids.isEmpty() ? "<pid>" : pids.get(0)).append(");\n");
        if (pids.size() > 1) {
            sql.append("-- 여러 PID를 한 번에:\n");
            sql.append("SELECT pg_catalog.pg_cancel_backend(p.pid) AS cancel_result, p.pid FROM unnest(ARRAY[").append(pidList).append("]) AS p(pid);\n");
            sql.append("SELECT pg_catalog.pg_terminate_backend(p.pid) AS terminate_result, p.pid FROM unnest(ARRAY[").append(pidList).append("]) AS p(pid);\n");
        }
        return sql.toString();
    }

    private void updatePrescriptionText() {
        if (prescriptionText == null || prescriptionText.isDisposed()) {
            return;
        }
        prescriptionText.setText(buildPrescriptionSql());
    }

    private void copyPrescription() {
        if (prescriptionText == null || prescriptionText.isDisposed()) {
            return;
        }
        PgDbaOps.copyToClipboard(root.getShell(), prescriptionText.getText());
        setStatus("참고용 조치 샘플 SQL을 클립보드에 복사했습니다 (실행 안 함).", false);
    }

    private List<SessionRow> selectedSessions() {
        List<SessionRow> result = new ArrayList<>();
        if (zombieTable != null && !zombieTable.isDisposed()) {
            for (TableItem item : zombieTable.getSelection()) {
                if (item.getData() instanceof SessionRow row) {
                    result.add(row);
                }
            }
        }
        if (result.isEmpty() && lockTree != null && !lockTree.isDisposed()) {
            for (TreeItem item : lockTree.getSelection()) {
                if (item.getData() instanceof SessionRow row) {
                    result.add(row);
                }
            }
        }
        return result;
    }

    private void showSessionActionSql() {
        List<SessionRow> selected = selectedSessions();
        List<SessionRow> targetRows = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Set<Integer> seen = new LinkedHashSet<>();
        for (SessionRow row : selected) {
            if (!seen.add(row.pid)) {
                continue;
            }
            if (row.isProtected()) {
                skipped.add(row.pid + "(" + (row.user.isEmpty() ? row.backendType : row.user) + ")");
                continue;
            }
            targetRows.add(row);
        }
        if (targetRows.isEmpty()) {
            MessageDialog.openInformation(root.getShell(), "선택 세션 조치 샘플 SQL",
                "조치 SQL을 만들 세션이 없습니다." + (skipped.isEmpty() ? " 세션을 먼저 선택하세요." : " 보호 대상 제외: " + String.join(", ", skipped)));
            return;
        }
        StringBuilder pids = new StringBuilder();
        StringBuilder description = new StringBuilder();
        for (SessionRow row : targetRows) {
            if (pids.length() > 0) {
                pids.append(", ");
            }
            pids.append(row.pid);
            description.append("\n--   pid ").append(row.pid).append(" · ").append(row.user).append(" · ").append(row.state)
                .append(" · ").append(PgDbaSql.truncate(PgDbaSql.oneLine(row.queryShort), 120));
        }
        StringBuilder sql = new StringBuilder();
        sql.append("-- 선택한 세션 조치 샘플 SQL — 자동 실행하지 않았습니다. 내용을 확인한 뒤 SQL 에디터에서 직접 실행하세요.\n");
        sql.append("-- 대상 세션:").append(description).append("\n");
        if (!skipped.isEmpty()) {
            sql.append("-- 제외(보호): ").append(String.join(", ", skipped)).append("\n");
        }
        sql.append("\n-- (A) 실행 중인 쿼리만 취소 (트랜잭션은 유지될 수 있음)\n");
        sql.append("SELECT pg_catalog.pg_cancel_backend(p.pid) AS cancel_result, p.pid FROM unnest(ARRAY[").append(pids).append("]) AS p(pid);\n");
        sql.append("\n-- (B) 세션 강제 종료 (진행 중 트랜잭션은 롤백됩니다)\n");
        sql.append("SELECT pg_catalog.pg_terminate_backend(p.pid) AS terminate_result, p.pid FROM unnest(ARRAY[").append(pids).append("]) AS p(pid);\n");
        new PgDbaDialogs.TextDialog(root.getShell(), "선택 세션 조치 샘플 SQL",
            "복사해 SQL 에디터에서 직접 실행하세요. 자기 세션·rdsadmin·background worker는 대상에서 제외했습니다.", sql.toString(), true).open();
    }

    // ------------------------------------------------------------------ load

    @Override
    protected void loadData(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaServerInfo info, @NotNull PgDbaLocalStore.IssuerConfig cfg)
        throws Exception
    {
        PgDbaTarget target = requireTarget();
        List<SessionRow> loadedSessions = new ArrayList<>();
        List<PreparedRow> loadedPrepared = new ArrayList<>();
        String waitStartExpr = info.hasWaitStart
            ? "(SELECT min(l.waitstart) FROM pg_catalog.pg_locks l WHERE l.pid = a.pid AND NOT l.granted) AS wait_start"
            : "NULL::timestamptz AS wait_start";
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "락 · 세션")) {
            PgDbaQueryService.Table table = session.query(
                "SELECT a.pid, coalesce(a.usename, '') AS usename, coalesce(a.datname, '') AS datname,\n"
                    + "       coalesce(a.application_name, '') AS application_name, coalesce(a.client_addr::text, '') AS client_addr,\n"
                    + "       coalesce(a.state, '') AS state, coalesce(a.wait_event_type, '') AS wait_event_type,\n"
                    + "       coalesce(a.wait_event, '') AS wait_event, coalesce(a.backend_type, '') AS backend_type,\n"
                    + "       a.xact_start, a.query_start, a.state_change,\n"
                    + "       " + waitStartExpr + ",\n"
                    + "       array_to_string(pg_catalog.pg_blocking_pids(a.pid), ',') AS blockers,\n"
                    + "       left(regexp_replace(coalesce(a.query, ''), '\\s+', ' ', 'g'), 400) AS query_short,\n"
                    + "       coalesce(a.query, '') AS query_full\n"
                    + "FROM pg_catalog.pg_stat_activity a\n"
                    + "WHERE a.pid <> pg_backend_pid()",
                PgDbaConstants.LOCK_QUERY_TIMEOUT_MS);
            long now = System.currentTimeMillis();
            for (int r = 0; r < table.rowCount(); r++) {
                SessionRow row = new SessionRow();
                row.pid = (int) table.getLong(r, "pid");
                row.user = table.getString(r, "usename");
                row.db = table.getString(r, "datname");
                row.app = table.getString(r, "application_name");
                row.clientAddr = table.getString(r, "client_addr");
                row.state = table.getString(r, "state");
                row.waitType = table.getString(r, "wait_event_type");
                row.waitEvent = table.getString(r, "wait_event");
                row.backendType = table.getString(r, "backend_type");
                row.xactStart = asTimestamp(table.get(r, "xact_start"));
                row.queryStart = asTimestamp(table.get(r, "query_start"));
                row.stateChange = asTimestamp(table.get(r, "state_change"));
                row.waitStart = asTimestamp(table.get(r, "wait_start"));
                row.xactAgeSec = ageSeconds(now, row.xactStart);
                row.queryAgeSec = ageSeconds(now, row.queryStart);
                row.stateAgeSec = ageSeconds(now, row.stateChange);
                row.waitAgeSec = ageSeconds(now, row.waitStart);
                String blockers = table.getString(r, "blockers");
                if (!blockers.isEmpty()) {
                    for (String part : blockers.split(",")) {
                        try {
                            row.blockers.add(Integer.parseInt(part.trim()));
                        } catch (NumberFormatException ignored) {
                            // ignore
                        }
                    }
                }
                row.queryShort = table.getString(r, "query_short");
                row.queryFull = table.getString(r, "query_full");
                loadedSessions.add(row);
            }
            try {
                PgDbaQueryService.Table prepared = session.query(
                    "SELECT gid, owner, database, prepared, now() - prepared AS age FROM pg_catalog.pg_prepared_xacts",
                    PgDbaConstants.LOCK_QUERY_TIMEOUT_MS);
                for (int r = 0; r < prepared.rowCount(); r++) {
                    PreparedRow row = new PreparedRow();
                    row.gid = prepared.getString(r, "gid");
                    row.owner = prepared.getString(r, "owner");
                    row.database = prepared.getString(r, "database");
                    row.prepared = PgDbaSql.formatTimestamp(prepared.get(r, "prepared"));
                    Object age = prepared.get(r, "age");
                    row.age = age == null ? "" : String.valueOf(age);
                    loadedPrepared.add(row);
                }
            } catch (Exception e) {
                log.debug("pg_prepared_xacts query failed: " + e.getMessage());
            }
        }
        synchronized (sessions) {
            sessions.clear();
            sessions.addAll(loadedSessions);
            preparedRows.clear();
            preparedRows.addAll(loadedPrepared);
        }
    }

    @Nullable
    private static Timestamp asTimestamp(@Nullable Object value) {
        if (value instanceof Timestamp ts) {
            return ts;
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return Timestamp.from(odt.toInstant());
        }
        return null;
    }

    private static long ageSeconds(long nowMillis, @Nullable Timestamp start) {
        if (start == null) {
            return -1;
        }
        return Math.max(0, (nowMillis - start.getTime()) / 1000);
    }

    @NotNull
    private static String formatAge(long seconds) {
        if (seconds < 0) {
            return "-";
        }
        if (seconds < 60) {
            return seconds + "초";
        }
        if (seconds < 3600) {
            return (seconds / 60) + "분 " + (seconds % 60) + "초";
        }
        return (seconds / 3600) + "시간 " + ((seconds % 3600) / 60) + "분";
    }

    @Override
    protected void applyData() {
        populateLockTree();
        populateZombieTable();
        populatePreparedTable();
        updateActionButtons();
        updatePrescriptionText();
    }

    @Override
    protected void onTargetReset() {
        synchronized (sessions) {
            sessions.clear();
            preparedRows.clear();
            zombieRows.clear();
        }
        if (lockTree != null && !lockTree.isDisposed()) {
            lockTree.removeAll();
        }
        if (zombieTable != null && !zombieTable.isDisposed()) {
            zombieTable.removeAll();
        }
        if (preparedTable != null && !preparedTable.isDisposed()) {
            preparedTable.removeAll();
        }
        if (detailText != null && !detailText.isDisposed()) {
            detailText.setText("");
        }
        if (lockSummaryLabel != null && !lockSummaryLabel.isDisposed()) {
            lockSummaryLabel.setText("");
        }
        updateActionButtons();
        updatePrescriptionText();
    }

    private void populateLockTree() {
        if (lockTree == null || lockTree.isDisposed()) {
            return;
        }
        lockTree.removeAll();
        Map<Integer, SessionRow> byPid = new LinkedHashMap<>();
        for (SessionRow row : sessions) {
            byPid.put(row.pid, row);
        }
        Map<Integer, List<SessionRow>> children = new LinkedHashMap<>();
        for (SessionRow row : sessions) {
            for (Integer blocker : row.blockers) {
                children.computeIfAbsent(blocker, k -> new ArrayList<>()).add(row);
            }
        }
        Set<Integer> added = new LinkedHashSet<>();
        // prepared transaction blocker (pid 0)
        if (children.containsKey(0)) {
            TreeItem preparedNode = new TreeItem(lockTree, SWT.NONE);
            preparedNode.setText(0, "pid 0 · Prepared transaction (pg_prepared_xacts)");
            preparedNode.setText(1, "prepared");
            preparedNode.setText(2, "-");
            preparedNode.setText(3, "-");
            preparedNode.setText(4, "-");
            preparedNode.setText(5, "-");
            preparedNode.setText(6, "COMMIT/ROLLBACK PREPARED 필요");
            preparedNode.setData(null);
            for (SessionRow child : children.get(0)) {
                addTreeNode(preparedNode, child, children, added, new LinkedHashSet<>());
            }
        }
        for (SessionRow row : sessions) {
            if (!row.blockers.isEmpty() || !children.containsKey(row.pid) || added.contains(row.pid)) {
                continue;
            }
            addTreeNode(null, row, children, added, new LinkedHashSet<>());
        }
        // sessions blocked by a pid outside the list (rare: filtered out) — show as orphan roots
        for (SessionRow row : sessions) {
            if (!row.blockers.isEmpty() && !added.contains(row.pid)) {
                boolean blockerVisible = false;
                for (Integer blocker : row.blockers) {
                    if (byPid.containsKey(blocker)) {
                        blockerVisible = true;
                        break;
                    }
                }
                if (!blockerVisible) {
                    TreeItem item = addTreeNode(null, row, children, added, new LinkedHashSet<>());
                    item.setText(6, "[차단자 pid " + row.blockers + "] " + item.getText(6));
                }
            }
        }
        if (lockTree.getItemCount() > 0) {
            lockTree.getItem(0).setExpanded(true);
        }
        int blockingCount = 0;
        for (SessionRow row : sessions) {
            if (!row.blockers.isEmpty()) {
                blockingCount++;
            }
        }
        lockSummaryLabel.setText("세션 " + sessions.size() + "개 · 락 대기 " + blockingCount + "개 · prepared " + preparedRows.size() + "개");
        setStatus("락 트리 · 좀비 세션 갱신 " + PgDbaSql.nowText(), false);
        if (lockTree.getItemCount() > 0 && lockTree.getSelection().length == 0) {
            lockTree.select(lockTree.getItem(0));
            showTreeDetail();
        }
        updateActionButtons();
        updatePrescriptionText();
    }

    private TreeItem addTreeNode(
        @Nullable TreeItem parentItem,
        @NotNull SessionRow row,
        @NotNull Map<Integer, List<SessionRow>> children,
        @NotNull Set<Integer> added,
        @NotNull Set<Integer> path
    ) {
        if (!added.add(row.pid) || !path.add(row.pid)) {
            return null;
        }
        TreeItem item = parentItem == null ? new TreeItem(lockTree, SWT.NONE) : new TreeItem(parentItem, SWT.NONE);
        item.setText(0, row.pid + " · " + row.user + "@" + row.db + (row.blockers.isEmpty() ? "" : "   ← " + row.blockers));
        item.setText(1, row.state);
        item.setText(2, row.waitType.isEmpty() ? "-" : row.waitType + "/" + row.waitEvent);
        item.setText(3, row.waitAgeSec >= 0 ? formatAge(row.waitAgeSec) : "-");
        item.setText(4, formatAge(row.xactAgeSec));
        item.setText(5, (row.app.isEmpty() ? "-" : row.app) + (row.clientAddr.isEmpty() ? "" : " · " + row.clientAddr));
        item.setText(6, row.queryShort);
        item.setData(row);
        List<SessionRow> kids = children.get(row.pid);
        if (kids != null) {
            for (SessionRow child : kids) {
                addTreeNode(item, child, children, added, new LinkedHashSet<>(path));
            }
        }
        return item;
    }

    private void populateZombieTable() {
        if (zombieTable == null || zombieTable.isDisposed()) {
            return;
        }
        int thresholdMinutes = switch (thresholdCombo.getSelectionIndex()) {
            case 0 -> 1;
            case 2 -> 30;
            default -> 5;
        };
        long thresholdSec = thresholdMinutes * 60L;
        boolean includeIdle = includeIdleCheck.getSelection();
        zombieRows.clear();
        for (SessionRow row : sessions) {
            if (row.isProtected()) {
                continue;
            }
            boolean match = false;
            if (row.state.startsWith("idle in transaction")) {
                match = row.stateAgeSec >= thresholdSec;
            } else if ("active".equals(row.state)) {
                match = row.queryAgeSec >= thresholdSec || "Lock".equals(row.waitType);
            } else if ("idle".equals(row.state) && includeIdle) {
                match = row.stateAgeSec >= thresholdSec;
            }
            if (match) {
                zombieRows.add(row);
            }
        }
        zombieRows.sort((a, b) -> Long.compare(Math.max(b.stateAgeSec, b.queryAgeSec), Math.max(a.stateAgeSec, a.queryAgeSec)));
        zombieTable.removeAll();
        for (SessionRow row : zombieRows) {
            TableItem item = new TableItem(zombieTable, SWT.NONE);
            item.setText(0, String.valueOf(row.pid));
            item.setText(1, row.user);
            item.setText(2, row.db);
            item.setText(3, row.state + ("Lock".equals(row.waitType) ? " (Lock 대기)" : ""));
            item.setText(4, formatAge("active".equals(row.state) ? row.queryAgeSec : row.stateAgeSec));
            item.setText(5, formatAge(row.xactAgeSec));
            item.setText(6, row.app);
            item.setText(7, row.clientAddr);
            item.setText(8, row.queryShort);
            item.setData(row);
        }
        updateActionButtons();
    }

    private void populatePreparedTable() {
        if (preparedTable == null || preparedTable.isDisposed()) {
            return;
        }
        preparedTable.removeAll();
        for (PreparedRow row : preparedRows) {
            TableItem item = new TableItem(preparedTable, SWT.NONE);
            item.setText(0, row.gid);
            item.setText(1, row.owner);
            item.setText(2, row.database);
            item.setText(3, row.prepared);
            item.setText(4, row.age);
        }
    }
}
