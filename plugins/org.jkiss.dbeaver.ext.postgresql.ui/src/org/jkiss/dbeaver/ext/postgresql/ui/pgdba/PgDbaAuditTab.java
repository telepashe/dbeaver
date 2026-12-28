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

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tab 5 — 미사용 테이블/함수 스냅샷 비교 감사(로컬 JSON 사용 변화) · 영향도 · 정리용 샘플 SQL(복사 전용) ·
 * 용량 회수 리포트 · 보안 Lint. 조회 전용(SELECT) + 로컬 JSON 저장만 수행한다.
 */
public class PgDbaAuditTab extends PgDbaAbstractTab {

    private static final String[] TABLE_GRADE_FILTERS = {"전체", "미사용 후보 (A+B)", "A · 미사용(청정)", "B · 윈도우 내 조용", "사용 중", "판정 불가"};
    private static final String[] FUNC_GRADE_FILTERS = {"전체", "미사용 후보 (A+B)", "A · 미사용(청정)", "B · 윈도우 내 조용", "사용 중", "판정 불가"};
    private static final Pattern LINT_PLACEHOLDER_PATTERN = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)\\}");

    private static final class LintRow {
        String severity = "";
        String title = "";
        String object = "";
        String detail = "";
        String remedy = "";
        String ruleId = "";
        String ruleName = "";
        String ruleDescription = "";
        String ruleSql = "";
    }

    // loaded data
    private volatile PgDbaSnapshot.Comparison comparison = new PgDbaSnapshot.Comparison();
    private volatile List<PgDbaSnapshot> snapshots = new ArrayList<>();
    private volatile List<LintRow> lintRows = new ArrayList<>();
    private volatile List<PgDbaLocalStore.LintRule> lintRules = new ArrayList<>();
    private volatile String lintRuleSummary = "";
    private volatile String bannerText = "";
    private volatile String snapshotInfoText = "";
    private volatile long databaseSizeBytes;
    private volatile boolean capturedNow;
    private volatile String captureNote = "";
    private volatile boolean pendingManualCapture;
    private final Map<String, String> impactCache = new HashMap<>();

    // header controls
    private Label bannerLabel;
    private Label snapshotLabel;
    private Button captureButton;
    private Button compareButton;
    private Button lintButton;
    private Button reportButton;
    private Button autoCaptureButton;
    private CTabFolder innerFolder;
    private CTabItem lintFolderItem;

    // table tab
    private Text tableFilterText;
    private Combo tableGradeCombo;
    private Table tableGrid;
    private Text tableImpactText;
    private Button tableSampleButton;
    private final List<PgDbaSnapshot.TableGrade> tableGrades = new ArrayList<>();
    private final List<PgDbaSnapshot.TableGrade> visibleTableGrades = new ArrayList<>();

    // function tab
    private Text funcFilterText;
    private Combo funcGradeCombo;
    private Table funcGrid;
    private Text funcImpactText;
    private Button funcSampleButton;
    private final List<PgDbaSnapshot.FunctionGrade> funcGrades = new ArrayList<>();
    private final List<PgDbaSnapshot.FunctionGrade> visibleFuncGrades = new ArrayList<>();

    // lint tab
    private Table lintGrid;
    private Text lintDetailText;
    private Button lintCopyButton;
    private Button lintRulesButton;
    private Label lintHintLabel;

    public PgDbaAuditTab(@NotNull PgDbaDashboardEditor editor) {
        super(editor, PgDbaConstants.TAB_AUDIT, "미사용 객체 스냅샷 감사 · 보안 Lint");
    }

    @Override
    protected void createContent(@NotNull Composite parent) {
        PgDbaOps.createTabBanner(parent,
            "미사용 테이블·함수 스냅샷 비교 감사 · 용량 회수 리포트 · 보안 Lint",
            false,
            "목록·영향도·보안 Lint 조회와 [스냅샷 저장]은 SELECT와 로컬 JSON 저장만 수행합니다. 정리용 SQL(REVOKE·RENAME)은 이 대시보드에서 실행하지 않으며 "
                + "[정리용 샘플 SQL 보기/복사]로 생성·복사만 합니다.",
            "불러오기 / 새로고침", () -> reload(true));

        // ---------------------------------------------------------- 3-step guide
        Composite guide = new Composite(parent, SWT.BORDER);
        guide.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout guideLayout = new GridLayout(1, false);
        guideLayout.marginWidth = 8;
        guideLayout.marginHeight = 6;
        guideLayout.verticalSpacing = 2;
        guide.setLayout(guideLayout);

        Label guideTitle = new Label(guide, SWT.NONE);
        guideTitle.setText("사용 방법 (3단계) — 스냅샷을 이 PC에 저장해 '증가량 0'으로 미사용 객체를 찾고, 보안 설정을 점검합니다.");
        org.eclipse.swt.graphics.Font baseFont = guideTitle.getFont();
        if (baseFont != null && !baseFont.isDisposed()) {
            org.eclipse.swt.graphics.FontData[] fontData = baseFont.getFontData();
            for (org.eclipse.swt.graphics.FontData fd : fontData) {
                fd.setStyle(fd.getStyle() | SWT.BOLD);
            }
            org.eclipse.swt.graphics.Font bold = new org.eclipse.swt.graphics.Font(guideTitle.getDisplay(), fontData);
            guideTitle.setFont(bold);
            guideTitle.addListener(SWT.Dispose, e -> bold.dispose());
        }
        addGuideStep(guide, "1단계 [스냅샷 저장] → 오늘 테이블·함수의 스캔·호출 횟수를 이 PC의 로컬 파일(.dbeaver-pg-lite/pg-dba-snapshots)에 기록합니다. (PostgreSQL은 객체별 마지막 사용 시각을 저장하지 않습니다)");
        addGuideStep(guide, "2단계 [스냅샷 비교] → 며칠/몇 주 뒤 새 스냅샷과 비교해 그동안 스캔·호출 증가량이 0인 미사용 후보를 추출합니다 (최소 관측 기간 이상 쌓이면 판정).");
        addGuideStep(guide, "3단계 [보안 Lint 점검] → superuser/PUBLIC EXECUTE 권한, SECURITY DEFINER search_path, 확장 버전, autovacuum off, PK 없음 등 취약 설정을 점검합니다 (SELECT 전용).");

        // ---------------------------------------------------------- step buttons
        Composite buttons = new Composite(parent, SWT.NONE);
        buttons.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout buttonsLayout = new GridLayout(6, false);
        buttonsLayout.marginWidth = 0;
        buttonsLayout.marginHeight = 0;
        buttons.setLayout(buttonsLayout);

        captureButton = new Button(buttons, SWT.PUSH);
        captureButton.setText("스냅샷 저장");
        captureButton.setToolTipText("1단계 — 조회 전용(SELECT)으로 현재 통계를 읽어 로컬 JSON 스냅샷으로 저장하고 이전 기준선 스냅샷과 비교합니다.");
        captureButton.addListener(SWT.Selection, e -> captureNow());

        compareButton = new Button(buttons, SWT.PUSH);
        compareButton.setText("스냅샷 비교");
        compareButton.setToolTipText("2단계 — 조회 전용(SELECT). 저장된 스냅샷들을 다시 읽어 최신/기준선과 비교해 미사용 후보(증가량 0)를 다시 추출합니다. 새 스냅샷을 저장하지 않습니다.");
        compareButton.addListener(SWT.Selection, e -> reload(true));

        lintButton = new Button(buttons, SWT.PUSH);
        lintButton.setText("보안 Lint 점검");
        lintButton.setToolTipText("3단계 — 조회 전용(SELECT). 보안 Lint 결과를 조회해 [보안 Lint] 탭에 표시합니다.");
        lintButton.addListener(SWT.Selection, e -> runLintCheck());

        reportButton = new Button(buttons, SWT.PUSH);
        reportButton.setText("용량 회수 리포트");
        reportButton.setToolTipText("조회 전용(SELECT) — 미사용 테이블·함수와 크기를 Markdown 표로 정리해 보여 줍니다 (복사 전용, 변경 없음).");
        reportButton.addListener(SWT.Selection, e -> showReclaimReport());

        new Label(buttons, SWT.NONE).setLayoutData(new GridData(GridData.FILL_HORIZONTAL));

        autoCaptureButton = new Button(buttons, SWT.CHECK);
        autoCaptureButton.setText("자동 스냅샷 (1일 1회, 첫 조회 시)");
        autoCaptureButton.setToolTipText("끄면 수동 전용 — [스냅샷 저장] 버튼으로만 저장합니다. 켜면 하루 첫 조회 때 자동으로 저장합니다.");
        autoCaptureButton.addListener(SWT.Selection, e -> onAutoCaptureToggled());

        bannerLabel = new Label(parent, SWT.WRAP);
        GridData bannerData = new GridData(GridData.FILL_HORIZONTAL);
        bannerData.widthHint = 600;
        bannerLabel.setLayoutData(bannerData);
        bannerLabel.setText(IDLE_STATUS);

        snapshotLabel = new Label(parent, SWT.WRAP);
        GridData snapData = new GridData(GridData.FILL_HORIZONTAL);
        snapData.widthHint = 600;
        snapshotLabel.setLayoutData(snapData);
        snapshotLabel.setText("1단계 [스냅샷 저장]으로 오늘 기준선을 만들고, 며칠·몇 주 뒤 2단계 [스냅샷 비교]로 미사용 후보를 확인하세요. 3단계 [보안 Lint 점검]은 바로 실행해도 됩니다.");

        innerFolder = new CTabFolder(parent, SWT.TOP | SWT.FLAT);
        innerFolder.setLayoutData(new GridData(GridData.FILL_BOTH));
        innerFolder.setSimple(true);

        CTabItem tableItem = new CTabItem(innerFolder, SWT.NONE);
        tableItem.setText("미사용 테이블 (스냅샷 이후 사용 변화)");
        tableItem.setControl(createTableAuditComposite(innerFolder));

        CTabItem funcItem = new CTabItem(innerFolder, SWT.NONE);
        funcItem.setText("미사용 함수 (스냅샷 이후 사용 변화)");
        funcItem.setControl(createFuncAuditComposite(innerFolder));

        lintFolderItem = new CTabItem(innerFolder, SWT.NONE);
        lintFolderItem.setText("보안 Lint");
        lintFolderItem.setControl(createLintComposite(innerFolder));
        innerFolder.setSelection(0);
    }

    private static void addGuideStep(@NotNull Composite parent, @NotNull String text) {
        Label step = new Label(parent, SWT.WRAP);
        GridData data = new GridData(GridData.FILL_HORIZONTAL);
        data.widthHint = 760;
        step.setLayoutData(data);
        step.setText(text);
    }

    private void runLintCheck() {
        if (innerFolder != null && !innerFolder.isDisposed() && lintFolderItem != null) {
            innerFolder.setSelection(lintFolderItem);
        }
        reload(true);
    }

    private Composite createTableAuditComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);

        Composite toolbar = new Composite(composite, SWT.NONE);
        toolbar.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout toolbarLayout = new GridLayout(5, false);
        toolbarLayout.marginWidth = 0;
        toolbarLayout.marginHeight = 0;
        toolbar.setLayout(toolbarLayout);

        new Label(toolbar, SWT.NONE).setText("검색");
        tableFilterText = new Text(toolbar, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        GridData filterData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        filterData.widthHint = 160;
        tableFilterText.setLayoutData(filterData);
        tableFilterText.addListener(SWT.Modify, e -> populateTableGrid());

        tableGradeCombo = new Combo(toolbar, SWT.READ_ONLY | SWT.DROP_DOWN);
        tableGradeCombo.setItems(TABLE_GRADE_FILTERS);
        tableGradeCombo.select(0);
        tableGradeCombo.addListener(SWT.Selection, e -> populateTableGrid());

        new Label(toolbar, SWT.NONE).setLayoutData(new GridData(GridData.FILL_HORIZONTAL));

        tableSampleButton = new Button(toolbar, SWT.PUSH);
        tableSampleButton.setText("정리용 샘플 SQL 보기/복사");
        tableSampleButton.setToolTipText("조회·복사 전용(자동 실행 없음) — 선택한 미사용 후보 테이블을 정리하기 위한 REVOKE(권한 회수)와 _dep_ 이름 변경 샘플 SQL을 만들어 보여 주고 복사만 합니다. 실제 실행은 SQL 에디터나 Safe DDL Runner에서 하세요.");
        tableSampleButton.addListener(SWT.Selection, e -> showTableCleanupSample());

        tableGrid = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        tableGrid.setLayoutData(new GridData(GridData.FILL_BOTH));
        tableGrid.setHeaderVisible(true);
        tableGrid.setLinesVisible(true);
        String[] columns = {"등급", "스키마", "테이블", "총 크기", "스캔 증가", "인덱스 스캔 증가", "쓰기(DML) 증가", "최근 스캔 (seq / idx)", "사유"};
        int[] widths = {160, 120, 210, 90, 90, 110, 100, 230, 360};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(tableGrid, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        tableGrid.addListener(SWT.Selection, e -> {
            updateTableButtons();
            runTableImpact();
        });

        tableImpactText = new Text(composite, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData detailData = new GridData(GridData.FILL_HORIZONTAL);
        detailData.heightHint = 120;
        tableImpactText.setLayoutData(detailData);
        UIUtils.applyMonospaceFont(tableImpactText);
        tableImpactText.setText("행을 선택하면 영향도(pg_depend + FK + 트리거 + RLS + 파티션 + prosrc + GRANT)를 표시합니다.");
        return composite;
    }

    private Composite createFuncAuditComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);

        Composite toolbar = new Composite(composite, SWT.NONE);
        toolbar.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout toolbarLayout = new GridLayout(5, false);
        toolbarLayout.marginWidth = 0;
        toolbarLayout.marginHeight = 0;
        toolbar.setLayout(toolbarLayout);

        new Label(toolbar, SWT.NONE).setText("검색");
        funcFilterText = new Text(toolbar, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        GridData filterData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        filterData.widthHint = 160;
        funcFilterText.setLayoutData(filterData);
        funcFilterText.addListener(SWT.Modify, e -> populateFuncGrid());

        funcGradeCombo = new Combo(toolbar, SWT.READ_ONLY | SWT.DROP_DOWN);
        funcGradeCombo.setItems(FUNC_GRADE_FILTERS);
        funcGradeCombo.select(0);
        funcGradeCombo.addListener(SWT.Selection, e -> populateFuncGrid());

        new Label(toolbar, SWT.NONE).setLayoutData(new GridData(GridData.FILL_HORIZONTAL));

        funcSampleButton = new Button(toolbar, SWT.PUSH);
        funcSampleButton.setText("정리용 샘플 SQL 보기/복사");
        funcSampleButton.setToolTipText("조회·복사 전용(자동 실행 없음) — 선택한 미사용 후보 함수를 정리하기 위한 REVOKE EXECUTE(권한 회수)와 _dep_ 이름 변경 샘플 SQL을 만들어 보여 주고 복사만 합니다. 실제 실행은 SQL 에디터나 Safe DDL Runner에서 하세요.");
        funcSampleButton.addListener(SWT.Selection, e -> showFunctionCleanupSample());

        funcGrid = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        funcGrid.setLayoutData(new GridData(GridData.FILL_BOTH));
        funcGrid.setHeaderVisible(true);
        funcGrid.setLinesVisible(true);
        String[] columns = {"등급", "스키마", "함수(인자)", "언어", "호출 증가", "누적 호출", "누적 시간(ms)", "트리거/PUBLIC", "사유"};
        int[] widths = {160, 110, 280, 90, 80, 80, 100, 130, 340};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(funcGrid, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        funcGrid.addListener(SWT.Selection, e -> {
            updateFuncButtons();
            runFuncImpact();
        });

        funcImpactText = new Text(composite, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData detailData = new GridData(GridData.FILL_HORIZONTAL);
        detailData.heightHint = 120;
        funcImpactText.setLayoutData(detailData);
        UIUtils.applyMonospaceFont(funcImpactText);
        funcImpactText.setText("행을 선택하면 영향도(pg_depend + 트리거 + 이벤트 트리거 + prosrc 언급 + 연산자/캐스트 + GRANT)를 표시합니다.");
        return composite;
    }

    private Composite createLintComposite(@NotNull Composite parent) {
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
        lintHintLabel = new Label(toolbar, SWT.NONE);
        lintHintLabel.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        lintHintLabel.setText("보안 Lint 기준 목록은 [불러오기 / 새로고침] 또는 [보안 Lint 점검]을 누르면 불러옵니다.");
        lintRulesButton = new Button(toolbar, SWT.PUSH);
        lintRulesButton.setText("기준 · SQL 보기 / 편집");
        lintRulesButton.setToolTipText("보안 Lint 기준 목록(켬/끔, 등급, 이름, 설명)과 각 기준이 실행하는 실제 SELECT 쿼리·조치 SQL 템플릿을 보고 편집합니다. 기준 추가·수정·삭제·기본값 복원을 지원하며 이 PC의 .dbeaver-pg-lite/security-lint-rules.json 에만 저장됩니다.");
        lintRulesButton.addListener(SWT.Selection, e -> openLintRulesDialog());
        lintCopyButton = new Button(toolbar, SWT.PUSH);
        lintCopyButton.setText("조치 SQL 복사");
        lintCopyButton.setToolTipText("복사·조회 전용(SELECT) — 선택한 Lint 항목의 조치 SQL을 클립보드에 복사합니다 (실행 안 함).");
        lintCopyButton.addListener(SWT.Selection, e -> copyLintRemedy());

        lintGrid = new Table(composite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        lintGrid.setLayoutData(new GridData(GridData.FILL_BOTH));
        lintGrid.setHeaderVisible(true);
        lintGrid.setLinesVisible(true);
        String[] columns = {"심각도", "항목", "객체", "상세", "조치 SQL"};
        int[] widths = {80, 240, 260, 360, 460};
        for (int i = 0; i < columns.length; i++) {
            UIUtils.createTableColumn(lintGrid, SWT.LEFT, columns[i]).setWidth(widths[i]);
        }
        lintGrid.addListener(SWT.Selection, e -> showLintDetail());

        lintDetailText = new Text(composite, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData detailData = new GridData(GridData.FILL_HORIZONTAL);
        detailData.heightHint = 180;
        lintDetailText.setLayoutData(detailData);
        UIUtils.applyMonospaceFont(lintDetailText);
        return composite;
    }

    // --------------------------------------------------------------- heading

    @Override
    protected void onBeforeLoad(boolean userTriggered) {
        if (autoCaptureButton != null && !autoCaptureButton.isDisposed() && config != null) {
            autoCaptureButton.setSelection(config.autoCaptureDaily);
        }
    }

    private void onAutoCaptureToggled() {
        if (config == null) {
            return;
        }
        config.autoCaptureDaily = autoCaptureButton.getSelection();
        try {
            PgDbaLocalStore.saveConfig(config);
            setStatus("자동 스냅샷 " + (config.autoCaptureDaily ? "켬 (1일 1회, 하루 첫 연결 시 캡처)" : "끔 (수동 전용)") + " — 로컬 설정에 저장했습니다.", false);
        } catch (IOException e) {
            MessageDialog.openError(root.getShell(), "PG DBA 설정", "로컬 설정을 저장하지 못했습니다.\n" + e.getMessage());
        }
    }

    private void captureNow() {
        pendingManualCapture = true;
        reload(true);
    }

    // ------------------------------------------------------------------ load

    @Override
    protected void loadData(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaServerInfo info, @NotNull PgDbaLocalStore.IssuerConfig cfg)
        throws Exception
    {
        PgDbaTarget target = requireTarget();
        String connId = target.dataSource.getContainer().getId();
        String connName = target.dataSource.getContainer().getName();
        String database = target.database.getName();
        int timeoutMs = editor.getQueryTimeoutMs();

        List<PgDbaSnapshot> loaded = new ArrayList<>();
        for (Path file : PgDbaLocalStore.listSnapshots(connId, database)) {
            String json = PgDbaLocalStore.readText(file);
            if (json == null) {
                continue;
            }
            PgDbaSnapshot snapshot = PgDbaLocalStore.fromJson(json, PgDbaSnapshot.class);
            if (snapshot != null) {
                loaded.add(snapshot);
            }
        }
        boolean captured = false;
        String note = "";
        boolean hasToday = false;
        String today = LocalDate.now().toString();
        for (PgDbaSnapshot snapshot : loaded) {
            if (snapshot.capturedAt != null && snapshot.capturedAt.startsWith(today)) {
                hasToday = true;
                break;
            }
        }
        boolean autoCapture = cfg.autoCaptureDaily && !info.inRecovery;
        boolean manualSave = pendingManualCapture;
        pendingManualCapture = false;
        // manual-only mode (autoCapture off): never write snapshots unless the user presses '스냅샷 저장'.
        // When no snapshot exists yet a transient (unsaved) snapshot is captured just to show current counters.
        boolean needCapture = loaded.isEmpty() || manualSave || (autoCapture && !hasToday);
        boolean shouldSave = manualSave || (autoCapture && !hasToday);
        if (needCapture) {
            try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "스냅샷 캡처")) {
                PgDbaSnapshot snapshot = PgDbaSnapshot.capture(monitor, info, session, connId, connName, timeoutMs);
                loaded.add(snapshot);
                if (shouldSave) {
                    String json = PgDbaLocalStore.toJson(snapshot);
                    Path file = PgDbaLocalStore.saveSnapshot(connId, database, json);
                    captured = true;
                    note = "스냅샷 저장: " + file.getFileName();
                } else {
                    note = "수동 전용 — 스냅샷을 저장하지 않았습니다. '스냅샷 저장'을 눌러 기준선을 만드세요.";
                }
            } catch (Exception e) {
                note = "스냅샷 캡처 실패: " + e.getMessage();
            }
        }

        PgDbaSnapshot.Comparison result = PgDbaSnapshot.compare(loaded, cfg.snapshotMinObserveDays);

        List<LintRow> lint = new ArrayList<>();
        List<PgDbaLocalStore.LintRule> rules = PgDbaLocalStore.loadLintRules();
        long dbSize = 0;
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "보안 Lint")) {
            try {
                PgDbaQueryService.Table sizeTable = session.query(
                    "SELECT pg_database_size(current_database()) AS db_size", PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                if (sizeTable.rowCount() > 0) {
                    dbSize = sizeTable.getLong(0, "db_size");
                }
            } catch (Exception e) {
                log.debug("db size query failed: " + e.getMessage());
            }
            collectSecurityLint(session, rules, lint, timeoutMs);
        }

        int enabledRules = 0;
        for (PgDbaLocalStore.LintRule rule : rules) {
            if (rule != null && rule.enabled) {
                enabledRules++;
            }
        }
        String ruleSummary = "보안 Lint 활성 기준 " + enabledRules + " / 전체 " + rules.size()
            + "개 — 기준별 실행 SELECT 쿼리와 설정은 [기준 · SQL 보기 / 편집]에서 확인·변경합니다.";

        synchronized (this) {
            this.snapshots = loaded;
            this.comparison = result;
            this.lintRows = lint;
            this.lintRules = rules;
            this.lintRuleSummary = ruleSummary;
            this.databaseSizeBytes = dbSize;
            this.capturedNow = captured;
            this.captureNote = note;
            this.bannerText = buildBanner(info, result, loaded.size());
            String baseline = result.baselineAt == null || result.baselineAt.isEmpty() ? "-" : PgDbaSql.truncate(result.baselineAt.replace('T', ' '), 19);
            String latestAt = result.latestAt == null || result.latestAt.isEmpty() ? "-" : PgDbaSql.truncate(result.latestAt.replace('T', ' '), 19);
            this.snapshotInfoText = "로컬 스냅샷 " + loaded.size() + "개 · 기준선 " + baseline + " → 최신 " + latestAt
                + String.format(Locale.ROOT, " · 관측 %.1f일", result.observedDays)
                + (result.unresolvedReason.isEmpty() ? "" : "  ·  " + result.unresolvedReason)
                + (note.isEmpty() ? "" : "  ·  " + note)
                + "\n저장 위치: " + PgDbaLocalStore.snapshotsDir(connId, database);
        }
    }

    @NotNull
    private String buildBanner(@NotNull PgDbaServerInfo info, @NotNull PgDbaSnapshot.Comparison result, int count) {
        StringBuilder text = new StringBuilder();
        text.append("DB: ").append(info.databaseName).append(" · ").append(info.getRoleLabel())
            .append(" · ").append(info.getStatsObservationLabel())
            .append(" · track_functions=").append(info.trackFunctions == null ? "none" : info.trackFunctions)
            .append(" · DB 크기 ").append(PgDbaSql.bytes(databaseSizeBytes));
        if (info.inRecovery) {
            text.append("\n⚠ Reader(복구 중) 연결입니다 — 인스턴스별 통계라 미사용 판정은 Writer에서만 확정됩니다.");
        }
        if (result.snapshotCount > 0 && !result.unresolvedReason.isEmpty()) {
            text.append("\n판정 보류: ").append(result.unresolvedReason)
                .append(" — 스냅샷을 꾸준히 저장하면(예: 매일/매주) 스냅샷 사이의 사용 증가량으로 미사용을 판정합니다.");
        }
        if (count == 0) {
            text.append("\n아직 스냅샷이 없습니다. '스냅샷 저장'을 눌러 기준선을 만드세요.");
        }
        return text.toString();
    }

    private void collectSecurityLint(
        @NotNull PgDbaQueryService.DbSession session,
        @NotNull List<PgDbaLocalStore.LintRule> rules,
        @NotNull List<LintRow> lint,
        int timeoutMs
    ) {
        for (PgDbaLocalStore.LintRule rule : rules) {
            if (rule == null || !rule.enabled) {
                continue;
            }
            String problem = PgDbaLocalStore.lintSqlProblem(rule.sql);
            if (problem != null) {
                lint.add(ruleErrorRow(rule, problem));
                continue;
            }
            try {
                PgDbaQueryService.Table t = session.query(rule.sql, timeoutMs);
                appendLintRows(rule, t, lint);
            } catch (Exception e) {
                log.debug("lint rule failed [" + rule.id + "]: " + e.getMessage());
                lint.add(ruleErrorRow(rule, e.getMessage() == null ? String.valueOf(e) : e.getMessage()));
            }
        }
    }

    @NotNull
    private static LintRow ruleErrorRow(@NotNull PgDbaLocalStore.LintRule rule, @NotNull String error) {
        LintRow row = new LintRow();
        row.severity = PgDbaLocalStore.normalizeLintSeverity(rule.severity);
        row.title = "Lint 기준 실행 실패 — " + rule.name;
        row.object = "-";
        row.detail = "기준을 실행하지 못했습니다: " + error;
        row.remedy = "";
        row.ruleId = rule.id;
        row.ruleName = rule.name;
        row.ruleDescription = rule.description;
        row.ruleSql = rule.sql;
        return row;
    }

    private static void appendLintRows(@NotNull PgDbaLocalStore.LintRule rule, @NotNull PgDbaQueryService.Table table, @NotNull List<LintRow> lint) {
        List<String> columns = table.getColumns();
        int idxTarget = columnIndexIgnoreCase(columns, "target");
        int idxDetail = columnIndexIgnoreCase(columns, "detail");
        int idxRemedy = columnIndexIgnoreCase(columns, "remedy");
        int idxSeverity = columnIndexIgnoreCase(columns, "severity");
        boolean named = idxTarget >= 0 || idxDetail >= 0 || idxRemedy >= 0 || idxSeverity >= 0;
        for (int r = 0; r < table.rowCount(); r++) {
            String target;
            String detail;
            String remedy;
            if (named) {
                target = idxTarget >= 0 ? cellText(table.get(r, idxTarget)) : (columns.isEmpty() ? "" : cellText(table.get(r, 0)));
                detail = idxDetail >= 0 ? cellText(table.get(r, idxDetail)) : "";
                remedy = idxRemedy >= 0 ? cellText(table.get(r, idxRemedy)) : renderRemedy(rule.remedySql, table, r, columns, target);
            } else {
                target = columns.isEmpty() ? "" : cellText(table.get(r, 0));
                detail = columns.size() >= 2 ? cellText(table.get(r, 1)) : "";
                String third = columns.size() >= 3 ? cellText(table.get(r, 2)) : "";
                remedy = !third.isEmpty() ? third : renderRemedy(rule.remedySql, table, r, columns, target);
            }
            String severity = PgDbaLocalStore.normalizeLintSeverity(rule.severity);
            if (idxSeverity >= 0) {
                String rowSeverity = cellText(table.get(r, idxSeverity)).trim();
                if (!rowSeverity.isEmpty()) {
                    severity = PgDbaLocalStore.normalizeLintSeverity(rowSeverity);
                }
            }
            LintRow row = new LintRow();
            row.severity = severity;
            row.title = rule.name;
            row.object = target;
            row.detail = detail;
            row.remedy = remedy;
            row.ruleId = rule.id;
            row.ruleName = rule.name;
            row.ruleDescription = rule.description;
            row.ruleSql = rule.sql;
            lint.add(row);
        }
    }

    private static int columnIndexIgnoreCase(@NotNull List<String> columns, @NotNull String name) {
        for (int i = 0; i < columns.size(); i++) {
            String column = columns.get(i);
            if (column != null && column.equalsIgnoreCase(name)) {
                return i;
            }
        }
        return -1;
    }

    @NotNull
    private static String cellText(@Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * Fills the remedy SQL template placeholders such as {@code {fn_sig}} or {@code {target}} with row values.
     */
    @NotNull
    private static String renderRemedy(
        @Nullable String template,
        @NotNull PgDbaQueryService.Table table,
        int row,
        @NotNull List<String> columns,
        @NotNull String target
    ) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        Map<String, String> values = new HashMap<>();
        for (String column : columns) {
            if (column != null) {
                values.put(column.toLowerCase(Locale.ROOT), cellText(table.get(row, column)));
            }
        }
        values.putIfAbsent("target", target);
        Matcher matcher = LINT_PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (matcher.find()) {
            out.append(template, last, matcher.start());
            String key = matcher.group(1).toLowerCase(Locale.ROOT);
            String value = values.get(key);
            out.append(value != null ? value : matcher.group(0));
            last = matcher.end();
        }
        out.append(template, last, template.length());
        return out.toString();
    }

    private void openLintRulesDialog() {
        PgDbaDialogs.LintRulesDialog dialog = new PgDbaDialogs.LintRulesDialog(root.getShell());
        dialog.open();
        if (dialog.isChanged()) {
            setStatus("보안 Lint 기준이 변경되었습니다 — 변경된 기준으로 다시 점검합니다.", false);
            reload(true);
        }
    }

    // ---------------------------------------------------------------- apply

    @Override
    protected void applyData() {
        bannerLabel.setText(bannerText);
        bannerLabel.getParent().layout(true, true);
        snapshotLabel.setText(snapshotInfoText);

        synchronized (this) {
            tableGrades.clear();
            tableGrades.addAll(comparison.tables);
            funcGrades.clear();
            funcGrades.addAll(comparison.functions);
        }
        populateTableGrid();
        populateFuncGrid();
        populateLintGrid();
        if (lintHintLabel != null && !lintHintLabel.isDisposed()) {
            String summary = lintRuleSummary;
            lintHintLabel.setText(summary == null || summary.isEmpty()
                ? "보안 Lint 기준 목록은 [불러오기 / 새로고침] 또는 [보안 Lint 점검]을 누르면 불러옵니다."
                : summary);
        }
        autoCaptureButton.setSelection(config != null && config.autoCaptureDaily);
        setStatus("스냅샷 " + snapshots.size() + "개 · 미사용 테이블 후보 "
            + countCandidates(tableGrades) + " · 미사용 함수 후보 " + countCandidatesFunc(funcGrades)
            + " · 보안 Lint " + lintRows.size() + "건 · 갱신 " + PgDbaSql.nowText()
            + (capturedNow ? " (" + captureNote + ")" : ""), false);
    }

    @Override
    protected void onTargetReset() {
        synchronized (this) {
            comparison = new PgDbaSnapshot.Comparison();
            snapshots = new ArrayList<>();
            lintRows = new ArrayList<>();
            lintRules = new ArrayList<>();
            lintRuleSummary = "";
            tableGrades.clear();
            funcGrades.clear();
            visibleTableGrades.clear();
            visibleFuncGrades.clear();
            bannerText = "";
            snapshotInfoText = "";
            databaseSizeBytes = 0;
            capturedNow = false;
            captureNote = "";
        }
        impactCache.clear();
        if (bannerLabel != null && !bannerLabel.isDisposed()) {
            bannerLabel.setText(IDLE_STATUS);
        }
        if (snapshotLabel != null && !snapshotLabel.isDisposed()) {
            snapshotLabel.setText("1단계 [스냅샷 저장]으로 오늘 기준선을 만들고, 며칠·몇 주 뒤 2단계 [스냅샷 비교]로 미사용 후보를 확인하세요. 3단계 [보안 Lint 점검]은 바로 실행해도 됩니다.");
        }
        if (tableGrid != null && !tableGrid.isDisposed()) {
            tableGrid.removeAll();
        }
        if (funcGrid != null && !funcGrid.isDisposed()) {
            funcGrid.removeAll();
        }
        if (lintGrid != null && !lintGrid.isDisposed()) {
            lintGrid.removeAll();
        }
        if (tableImpactText != null && !tableImpactText.isDisposed()) {
            tableImpactText.setText("행을 선택하면 영향도(pg_depend + FK + 트리거 + RLS + 파티션 + prosrc + GRANT)를 표시합니다.");
        }
        if (funcImpactText != null && !funcImpactText.isDisposed()) {
            funcImpactText.setText("행을 선택하면 영향도(pg_depend + 트리거 + 이벤트 트리거 + prosrc 언급 + 연산자/캐스트 + GRANT)를 표시합니다.");
        }
        if (lintDetailText != null && !lintDetailText.isDisposed()) {
            lintDetailText.setText("");
        }
        if (lintHintLabel != null && !lintHintLabel.isDisposed()) {
            lintHintLabel.setText("보안 Lint 기준 목록은 [불러오기 / 새로고침] 또는 [보안 Lint 점검]을 누르면 불러옵니다.");
        }
        updateTableButtons();
        updateFuncButtons();
    }

    private static int countCandidates(@NotNull List<PgDbaSnapshot.TableGrade> grades) {
        int count = 0;
        for (PgDbaSnapshot.TableGrade grade : grades) {
            if (grade.grade.startsWith("A") || grade.grade.startsWith("B")) {
                count++;
            }
        }
        return count;
    }

    private static int countCandidatesFunc(@NotNull List<PgDbaSnapshot.FunctionGrade> grades) {
        int count = 0;
        for (PgDbaSnapshot.FunctionGrade grade : grades) {
            if (grade.grade.startsWith("A") || grade.grade.startsWith("B")) {
                count++;
            }
        }
        return count;
    }

    private static int gradeOrder(@NotNull String grade) {
        if (grade.startsWith("A")) {
            return 0;
        }
        if (grade.startsWith("B")) {
            return 1;
        }
        if (grade.startsWith("판정")) {
            return 2;
        }
        return 3;
    }

    private static boolean acceptGrade(@NotNull String grade, int filterIndex) {
        return switch (filterIndex) {
            case 1 -> grade.startsWith("A") || grade.startsWith("B");
            case 2 -> grade.startsWith("A");
            case 3 -> grade.startsWith("B");
            case 4 -> grade.startsWith("사용");
            case 5 -> grade.startsWith("판정");
            default -> true;
        };
    }

    private void populateTableGrid() {
        if (tableGrid == null || tableGrid.isDisposed()) {
            return;
        }
        String filter = tableFilterText == null ? "" : tableFilterText.getText().trim().toLowerCase(Locale.ROOT);
        int gradeFilter = tableGradeCombo == null ? 0 : tableGradeCombo.getSelectionIndex();
        List<PgDbaSnapshot.TableGrade> filtered = new ArrayList<>();
        for (PgDbaSnapshot.TableGrade grade : tableGrades) {
            if (!acceptGrade(grade.grade, gradeFilter)) {
                continue;
            }
            if (!filter.isEmpty() && !grade.stat.qualifiedName().toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            filtered.add(grade);
        }
        filtered.sort(Comparator.comparingInt((PgDbaSnapshot.TableGrade g) -> gradeOrder(g.grade))
            .thenComparing(Comparator.comparingLong((PgDbaSnapshot.TableGrade g) -> g.stat.sizeBytes).reversed()));
        visibleTableGrades.clear();
        visibleTableGrades.addAll(filtered);
        tableGrid.removeAll();
        int limit = Math.min(filtered.size(), 500);
        for (int i = 0; i < limit; i++) {
            PgDbaSnapshot.TableGrade grade = filtered.get(i);
            PgDbaSnapshot.TableStat stat = grade.stat;
            TableItem item = new TableItem(tableGrid, SWT.NONE);
            item.setText(0, grade.grade);
            item.setText(1, stat.schema);
            item.setText(2, stat.name + ("m".equals(stat.relkind) ? " (mview)" : "p".equals(stat.relkind) ? " (partition)" : ""));
            item.setText(3, PgDbaSql.bytes(stat.sizeBytes));
            item.setText(4, String.valueOf(grade.dSeq));
            item.setText(5, String.valueOf(grade.dIdx));
            item.setText(6, String.valueOf(grade.dIns + grade.dUpd + grade.dDel));
            item.setText(7, (stat.lastSeqScan.isEmpty() ? "-" : stat.lastSeqScan) + " / " + (stat.lastIdxScan.isEmpty() ? "-" : stat.lastIdxScan));
            item.setText(8, PgDbaSql.truncate(grade.reason, 200));
            item.setData(grade);
        }
        if (tableGrid.getItemCount() > 0 && tableGrid.getSelectionIndex() < 0) {
            tableGrid.select(0);
        }
        updateTableButtons();
    }

    private void populateFuncGrid() {
        if (funcGrid == null || funcGrid.isDisposed()) {
            return;
        }
        String filter = funcFilterText == null ? "" : funcFilterText.getText().trim().toLowerCase(Locale.ROOT);
        int gradeFilter = funcGradeCombo == null ? 0 : funcGradeCombo.getSelectionIndex();
        List<PgDbaSnapshot.FunctionGrade> filtered = new ArrayList<>();
        for (PgDbaSnapshot.FunctionGrade grade : funcGrades) {
            if (!acceptGrade(grade.grade, gradeFilter)) {
                continue;
            }
            if (!filter.isEmpty() && !grade.stat.qualifiedName().toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            filtered.add(grade);
        }
        filtered.sort(Comparator.comparingInt((PgDbaSnapshot.FunctionGrade g) -> gradeOrder(g.grade))
            .thenComparing(g -> g.stat.qualifiedName(), String.CASE_INSENSITIVE_ORDER));
        visibleFuncGrades.clear();
        visibleFuncGrades.addAll(filtered);
        funcGrid.removeAll();
        int limit = Math.min(filtered.size(), 1000);
        for (int i = 0; i < limit; i++) {
            PgDbaSnapshot.FunctionGrade grade = filtered.get(i);
            PgDbaSnapshot.FunctionStat stat = grade.stat;
            TableItem item = new TableItem(funcGrid, SWT.NONE);
            item.setText(0, grade.grade);
            item.setText(1, stat.schema);
            item.setText(2, stat.name + "(" + stat.identityArgs + ")");
            item.setText(3, stat.language);
            item.setText(4, String.valueOf(grade.dCalls));
            item.setText(5, stat.hasStats ? String.valueOf(stat.calls) : "-");
            item.setText(6, String.format(Locale.ROOT, "%.1f", stat.totalTimeMs));
            item.setText(7, (stat.securityDefiner ? "SECURITY DEFINER" : "") + (stat.securityDefiner ? " · " : "")
                + (stat.acl.isEmpty() ? "PUBLIC(기본)" : "ACL"));
            item.setText(8, PgDbaSql.truncate(grade.reason, 200));
            item.setData(grade);
        }
        if (funcGrid.getItemCount() > 0 && funcGrid.getSelectionIndex() < 0) {
            funcGrid.select(0);
        }
        updateFuncButtons();
    }

    private void populateLintGrid() {
        if (lintGrid == null || lintGrid.isDisposed()) {
            return;
        }
        lintGrid.removeAll();
        for (LintRow row : lintRows) {
            TableItem item = new TableItem(lintGrid, SWT.NONE);
            item.setText(0, row.severity);
            item.setText(1, row.title);
            item.setText(2, row.object);
            item.setText(3, PgDbaSql.truncate(PgDbaSql.oneLine(row.detail), 200));
            item.setText(4, PgDbaSql.truncate(PgDbaSql.oneLine(row.remedy), 220));
            item.setData(row);
        }
        if (lintGrid.getItemCount() > 0 && lintGrid.getSelectionIndex() < 0) {
            lintGrid.select(0);
        }
        showLintDetail();
    }

    // -------------------------------------------------------------- selection

    @Nullable
    private PgDbaSnapshot.TableGrade selectedTableGrade() {
        if (tableGrid == null || tableGrid.isDisposed() || tableGrid.getSelectionIndex() < 0) {
            return null;
        }
        Object data = tableGrid.getItem(tableGrid.getSelectionIndex()).getData();
        return data instanceof PgDbaSnapshot.TableGrade grade ? grade : null;
    }

    @Nullable
    private PgDbaSnapshot.FunctionGrade selectedFuncGrade() {
        if (funcGrid == null || funcGrid.isDisposed() || funcGrid.getSelectionIndex() < 0) {
            return null;
        }
        Object data = funcGrid.getItem(funcGrid.getSelectionIndex()).getData();
        return data instanceof PgDbaSnapshot.FunctionGrade grade ? grade : null;
    }

    private void updateTableButtons() {
        boolean selected = selectedTableGrade() != null;
        if (tableSampleButton != null && !tableSampleButton.isDisposed()) {
            tableSampleButton.setEnabled(selected);
        }
    }

    private void updateFuncButtons() {
        boolean selected = selectedFuncGrade() != null;
        if (funcSampleButton != null && !funcSampleButton.isDisposed()) {
            funcSampleButton.setEnabled(selected);
        }
    }

    private void runTableImpact() {
        final PgDbaSnapshot.TableGrade grade = selectedTableGrade();
        if (grade == null) {
            return;
        }
        final String key = "T:" + grade.stat.oid;
        String cached = impactCache.get(key);
        if (cached != null) {
            tableImpactText.setText(cached);
            return;
        }
        final PgDbaTarget target = requireTarget();
        tableImpactText.setText("영향도 분석 중...");
        runTask("테이블 영향도", monitor -> {
            final String report = buildTableImpact(monitor, target, grade.stat);
            impactCache.put(key, report);
            UIUtils.asyncExec(() -> {
                if (isAlive() && grade == selectedTableGrade()) {
                    tableImpactText.setText(report);
                }
            });
        }, null);
    }

    private void runFuncImpact() {
        final PgDbaSnapshot.FunctionGrade grade = selectedFuncGrade();
        if (grade == null) {
            return;
        }
        final String key = "F:" + grade.stat.oid;
        String cached = impactCache.get(key);
        if (cached != null) {
            funcImpactText.setText(cached);
            return;
        }
        final PgDbaTarget target = requireTarget();
        funcImpactText.setText("영향도 분석 중...");
        runTask("함수 영향도", monitor -> {
            final String report = buildFuncImpact(monitor, target, grade.stat);
            impactCache.put(key, report);
            UIUtils.asyncExec(() -> {
                if (isAlive() && grade == selectedFuncGrade()) {
                    funcImpactText.setText(report);
                }
            });
        }, null);
    }

    private void showLintDetail() {
        if (lintGrid == null || lintGrid.isDisposed() || lintGrid.getSelectionIndex() < 0) {
            return;
        }
        Object data = lintGrid.getItem(lintGrid.getSelectionIndex()).getData();
        if (!(data instanceof LintRow row)) {
            return;
        }
        StringBuilder text = new StringBuilder();
        text.append("[").append(row.severity).append("] ").append(row.title).append("\n");
        text.append("판정 기준: ").append(row.ruleName == null || row.ruleName.isEmpty() ? "(알 수 없음)" : row.ruleName)
            .append(" (").append(row.ruleId).append(")");
        if (row.ruleDescription != null && !row.ruleDescription.isEmpty()) {
            text.append("\n기준 설명: ").append(row.ruleDescription);
        }
        text.append("\n객체: ").append(row.object);
        if (row.detail != null && !row.detail.isEmpty()) {
            text.append("\n상세: ").append(row.detail);
        }
        if (row.remedy != null && !row.remedy.isEmpty()) {
            text.append("\n\n조치 SQL:\n").append(row.remedy);
        }
        if (row.ruleSql != null && !row.ruleSql.isEmpty()) {
            text.append("\n\n── 실제 실행된 SELECT 쿼리 ──\n").append(row.ruleSql);
        }
        lintDetailText.setText(text.toString());
    }

    private void copyLintRemedy() {
        if (lintGrid.getSelectionIndex() < 0) {
            return;
        }
        Object data = lintGrid.getItem(lintGrid.getSelectionIndex()).getData();
        if (data instanceof LintRow row) {
            PgDbaOps.copyToClipboard(root.getShell(), row.remedy);
        }
    }

    // ----------------------------------------------------------- impact text

    @NotNull
    private String buildTableImpact(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaTarget target, @NotNull PgDbaSnapshot.TableStat stat) {
        StringBuilder text = new StringBuilder();
        text.append("■ 테이블: ").append(stat.qualifiedName()).append("  (oid ").append(stat.oid).append(", owner ").append(stat.owner)
            .append(", ").append(PgDbaSql.bytes(stat.sizeBytes)).append(")\n");
        text.append("■ 스냅샷 카운터: seq_scan=").append(stat.seqScan).append(", idx_scan=").append(stat.idxScan)
            .append(", ins=").append(stat.ins).append(", upd=").append(stat.upd).append(", del=").append(stat.del).append("\n\n");
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "테이블 영향도")) {
            long oid = stat.oid;
            List<String> lines = new ArrayList<>();
            // dependent views
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT n.nspname || '.' || c.relname AS name, c.relkind::text AS kind\n"
                        + "FROM pg_catalog.pg_depend d\n"
                        + "JOIN pg_catalog.pg_rewrite r ON d.classid = 'pg_rewrite'::regclass AND d.objid = r.oid\n"
                        + "JOIN pg_catalog.pg_class c ON c.oid = r.ev_class\n"
                        + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                        + "WHERE d.refclassid = 'pg_class'::regclass AND d.refobjid = " + oid + " AND c.relkind IN ('v', 'm')\n"
                        + "LIMIT 50", PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("의존 뷰/머티리얼라이즈드 뷰: " + formatList(t, "name", "kind"));
            } catch (Exception e) {
                lines.add("의존 뷰 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT conname, conrelid::regclass::text AS src FROM pg_catalog.pg_constraint WHERE contype = 'f' AND confrelid = " + oid + " LIMIT 50",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("이 테이블을 참조하는 FK: " + formatList(t, "src", "conname"));
            } catch (Exception e) {
                lines.add("FK 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT conname FROM pg_catalog.pg_constraint WHERE contype = 'f' AND conrelid = " + oid + " LIMIT 50",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("이 테이블이 거는 FK: " + formatList(t, "conname"));
            } catch (Exception e) {
                lines.add("FK 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT tgname FROM pg_catalog.pg_trigger WHERE tgrelid = " + oid + " AND NOT tgisinternal LIMIT 50",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("트리거: " + formatList(t, "tgname"));
            } catch (Exception e) {
                lines.add("트리거 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT polname FROM pg_catalog.pg_policy WHERE polrelid = " + oid + " LIMIT 50",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("RLS 정책: " + formatList(t, "polname"));
            } catch (Exception e) {
                lines.add("RLS 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT (SELECT count(*) FROM pg_catalog.pg_inherits WHERE inhparent = " + oid + ") AS children,\n"
                        + "       (SELECT count(*) FROM pg_catalog.pg_inherits WHERE inhrelid = " + oid + ") AS parents",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                if (t.rowCount() > 0) {
                    lines.add("파티션/상속: 자식 " + t.getLong(0, "children") + "개, 부모 " + t.getLong(0, "parents") + "개");
                }
            } catch (Exception e) {
                lines.add("상속 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT pubname FROM pg_catalog.pg_publication_tables WHERE schemaname = " + PgDbaSql.quoteLiteral(stat.schema)
                        + " AND tablename = " + PgDbaSql.quoteLiteral(stat.name) + " LIMIT 20",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("논리 복제 publication: " + formatList(t, "pubname"));
            } catch (Exception e) {
                lines.add("publication 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT n.nspname || '.' || p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')' AS fn\n"
                        + "FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace\n"
                        + "WHERE n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                        + "  AND p.prosrc ILIKE '%" + PgDbaSql.escapeLike(stat.name) + "%' ESCAPE '\\'\n"
                        + "LIMIT 20", PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("PL/pgSQL 본문(prosrc)에 이름 언급: " + formatList(t, "fn") + "  (텍스트 검색 — 동적 SQL은 탐지 못 함)");
            } catch (Exception e) {
                lines.add("prosrc 검색 실패: " + e.getMessage());
            }
            try {
                lines.add("ACL(relacl): " + (stat.acl == null || stat.acl.isEmpty() ? "(없음 — owner/default)" : stat.acl));
            } catch (Exception ignored) {
                // ignore
            }
            for (String line : lines) {
                text.append("• ").append(line).append("\n");
            }
            text.append("\n참고: 위 참조가 모두 0건이어도 PL/pgSQL 본문의 동적 SQL(EXECUTE)은 탐지되지 않습니다. 정리(권한 회수·이름 변경) 전 유예 기간(30~90일)을 두고 확인하세요.");
        } catch (Exception e) {
            text.append("영향도 조회 실패: ").append(e.getMessage());
        }
        return text.toString();
    }

    @NotNull
    private String buildFuncImpact(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaTarget target, @NotNull PgDbaSnapshot.FunctionStat stat) {
        StringBuilder text = new StringBuilder();
        text.append("■ 함수: ").append(stat.qualifiedName()).append("  (oid ").append(stat.oid).append(", language ").append(stat.language)
            .append(", owner ").append(stat.owner).append(stat.securityDefiner ? ", SECURITY DEFINER" : "").append(")\n");
        text.append("■ 스냅샷 카운터: calls=").append(stat.hasStats ? stat.calls : "기록 없음").append(", total=")
            .append(String.format(Locale.ROOT, "%.1f ms", stat.totalTimeMs)).append("\n\n");
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "함수 영향도")) {
            long oid = stat.oid;
            List<String> lines = new ArrayList<>();
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT coalesce(string_agg(tgname, ', '), '') AS names FROM pg_catalog.pg_trigger WHERE tgfoid = " + oid,
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                String names = t.rowCount() > 0 ? t.getString(0, "names") : "";
                lines.add("트리거(tgfoid)에서 사용: " + (names.isEmpty() ? "0건" : names));
            } catch (Exception e) {
                lines.add("트리거 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT coalesce(string_agg(evtname, ', '), '') AS names FROM pg_catalog.pg_event_trigger WHERE evtfoid = " + oid,
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                String names = t.rowCount() > 0 ? t.getString(0, "names") : "";
                lines.add("이벤트 트리거(evtfoid)에서 사용: " + (names.isEmpty() ? "0건" : names));
            } catch (Exception e) {
                lines.add("이벤트 트리거 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT pg_catalog.pg_describe_object(classid, objid, objsubid) AS obj\n"
                        + "FROM pg_catalog.pg_depend\n"
                        + "WHERE refclassid = 'pg_proc'::regclass AND refobjid = " + oid + "\n"
                        + "  AND NOT (classid = 'pg_proc'::regclass AND objid = " + oid + ")\n"
                        + "LIMIT 50",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("pg_depend 참조 객체(뷰·제약·인덱스 식·정책·기본값·BEGIN ATOMIC 함수): " + formatList(t, "obj"));
            } catch (Exception e) {
                lines.add("pg_depend 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT n.nspname || '.' || p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ')' AS fn\n"
                        + "FROM pg_catalog.pg_proc p JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace\n"
                        + "WHERE p.oid <> " + oid + " AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname !~ '^pg_toast'\n"
                        + "  AND p.prosrc ILIKE '%" + PgDbaSql.escapeLike(stat.name) + "(%' ESCAPE '\\'\n"
                        + "LIMIT 20",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("다른 함수 본문(prosrc)에서 이름 호출 언급: " + formatList(t, "fn") + "  (텍스트 검색 — 동적 SQL은 탐지 못 함)");
            } catch (Exception e) {
                lines.add("prosrc 검색 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT 'operator' AS kind, oprname AS name FROM pg_catalog.pg_operator WHERE oprcode = " + oid + "\n"
                        + "UNION ALL SELECT 'cast', castsource::regtype::text FROM pg_catalog.pg_cast WHERE castfunc = " + oid + "\n"
                        + "UNION ALL SELECT 'aggregate', aggfnoid::regprocedure::text FROM pg_catalog.pg_aggregate\n"
                        + "  WHERE aggtransfn = " + oid + " OR aggfinalfn = " + oid + " OR aggcombinefn = " + oid + " OR aggserialfn = " + oid + " OR aggdeserialfn = " + oid + "\n"
                        + "LIMIT 20",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                lines.add("연산자/캐스트/집계에서 사용: " + formatList(t, "kind", "name"));
            } catch (Exception e) {
                lines.add("연산자/캐스트 조회 실패: " + e.getMessage());
            }
            try {
                PgDbaQueryService.Table t = session.query(
                    "SELECT CASE WHEN p.proacl IS NULL THEN 'PUBLIC(기본값 — proacl NULL)'\n"
                        + "            ELSE coalesce((SELECT string_agg(DISTINCT CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE a.grantee::regrole::text END, ', ')\n"
                        + "                      FROM aclexplode(p.proacl) a WHERE a.privilege_type = 'EXECUTE'), '(없음)') END AS exec_grantees\n"
                        + "FROM pg_catalog.pg_proc p WHERE p.oid = " + oid,
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                if (t.rowCount() > 0) {
                    lines.add("EXECUTE 권한자: " + t.getString(0, "exec_grantees"));
                }
            } catch (Exception e) {
                lines.add("ACL 조회 실패: " + e.getMessage());
            }
            for (String line : lines) {
                text.append("• ").append(line).append("\n");
            }
            text.append("\n참고: 트리거에서 실행되는 함수는 EXECUTE 권한 검사를 우회하므로 REVOKE로 차단되지 않습니다. 위 참조를 확인한 뒤 결정하세요.");
        } catch (Exception e) {
            text.append("영향도 조회 실패: ").append(e.getMessage());
        }
        return text.toString();
    }

    @NotNull
    private static String formatList(@NotNull PgDbaQueryService.Table table, @NotNull String... columns) {
        if (table.rowCount() == 0) {
            return "0건";
        }
        List<String> items = new ArrayList<>();
        int limit = Math.min(table.rowCount(), 20);
        for (int r = 0; r < limit; r++) {
            StringBuilder item = new StringBuilder();
            for (int c = 0; c < columns.length; c++) {
                if (c > 0) {
                    item.append(" ");
                }
                int idx = table.columnIndex(columns[c]);
                item.append(idx >= 0 && table.get(r, idx) != null ? String.valueOf(table.get(r, idx)) : "");
            }
            items.add(item.toString().trim());
        }
        String joined = String.join(", ", items);
        return table.rowCount() + "건" + (limit < table.rowCount() ? " (상위 " + limit + ")" : "") + ": " + joined;
    }

    // ------------------------------------------------------ soft deprecation

    private void showTableCleanupSample() {
        final PgDbaSnapshot.TableGrade grade = selectedTableGrade();
        if (grade == null) {
            return;
        }
        final PgDbaTarget target = requireTarget();
        final PgDbaSnapshot.TableStat stat = grade.stat;
        final String stamp = PgDbaSql.todayStamp();
        final String depName = "_dep_" + stamp + "_" + stat.name;
        final String qualified = PgDbaSql.qualified(stat.schema, stat.name);
        final String depQualified = PgDbaSql.qualified(stat.schema, depName);
        try {
            final String[][] results = UIUtils.runWithDialog(monitor -> new String[][]{
                buildTableDeprecation(monitor, target, stat, false, stamp, depName, qualified, depQualified),
                buildTableDeprecation(monitor, target, stat, true, stamp, depName, qualified, depQualified)
            });
            StringBuilder text = new StringBuilder();
            text.append("-- 정리용 샘플 SQL — 자동 실행하지 않았습니다. 내용을 확인한 뒤 SQL 에디터나 Safe DDL Runner에서 직접 실행하세요.\n");
            text.append("-- 대상: ").append(stat.qualifiedName()).append(" (").append(PgDbaSql.bytes(stat.sizeBytes)).append(")\n\n");
            text.append("■ 1) 권한 회수 (REVOKE) 샘플\n").append(results[0][0]).append("\n");
            text.append("■ 2) 이름 변경 (_dep_ 접두어) 샘플 — 호출부가 즉시 깨질 수 있습니다(그게 목적)\n").append(results[1][0]).append("\n");
            text.append("■ 참고) 권한 회수안의 롤백 SQL\n").append(results[0][1]).append("\n");
            new PgDbaDialogs.TextDialog(root.getShell(), "정리용 샘플 SQL — " + stat.qualifiedName(),
                "복사해 SQL 에디터나 Safe DDL Runner에서 실행하세요. 이 대시보드는 DDL을 실행하지 않습니다.", text.toString(), true).open();
        } catch (Exception e) {
            MessageDialog.openError(root.getShell(), "정리용 샘플 SQL", String.valueOf(e.getMessage()));
        }
    }

    @NotNull
    private String[] buildTableDeprecation(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PgDbaTarget target,
        @NotNull PgDbaSnapshot.TableStat stat,
        boolean rename,
        @NotNull String stamp,
        @NotNull String depName,
        @NotNull String qualified,
        @NotNull String depQualified
    ) throws org.jkiss.dbeaver.DBException {
        StringBuilder exec = new StringBuilder();
        StringBuilder rollback = new StringBuilder();
        rollback.append("-- 롤백 SQL — ").append(stat.qualifiedName()).append(" (생성 ").append(PgDbaSql.nowText())
            .append(", 모드 ").append(rename ? "RENAME" : "REVOKE").append(")\n")
            .append("-- ⚠ DDL은 데이터를 복구하지 못합니다. 데이터가 필요하면 먼저 백업:\n")
            .append("--   pg_dump -h ").append(target.dataSource.getContainer().getName().replace(" ", "_")).append(" -U <user> -d ")
            .append(target.database.getName()).append(" -t ").append(stat.schema).append(".").append(stat.name)
            .append(" -Fc -f ").append(stat.schema).append(".").append(stat.name).append(".dump\n\n");

        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "정리용 샘플 SQL 준비")) {
            int timeoutMs = editor.getQueryTimeoutMs();
            // grants (aclexplode)
            PgDbaQueryService.Table grants = session.query(
                "SELECT CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE a.grantee::regrole::text END AS grantee,\n"
                    + "       string_agg(DISTINCT a.privilege_type, ', ' ORDER BY a.privilege_type) AS privs,\n"
                    + "       bool_or(a.is_grantable) AS grantable\n"
                    + "FROM pg_catalog.pg_class c CROSS JOIN LATERAL aclexplode(c.relacl) a\n"
                    + "WHERE c.oid = " + stat.oid + " AND a.grantee <> c.relowner\n"
                    + "GROUP BY 1 ORDER BY 1",
                timeoutMs);
            if (grants.rowCount() == 0) {
                rollback.append("-- (owner 외 직접 GRANT는 없었음 — 기본 PUBLIC 권한 없음)\n");
            }
            for (int r = 0; r < grants.rowCount(); r++) {
                String grantee = grants.getString(r, "grantee");
                String privs = grants.getString(r, "privs");
                rollback.append("GRANT ").append(privs).append(" ON TABLE ").append(rename ? qualified : depQualified)
                    .append(" TO ").append("PUBLIC".equals(grantee) ? "PUBLIC" : PgDbaSql.quoteIdent(grantee))
                    .append(grants.getBoolean(r, "grantable") ? " WITH GRANT OPTION" : "").append(";\n");
            }
            rollback.append("\n-- [객체 정의 참고]\n");
            rollback.append("ALTER TABLE ").append(rename ? depQualified : qualified).append(" OWNER TO ")
                .append(PgDbaSql.quoteIdent(stat.owner)).append(";\n");
            try {
                PgDbaQueryService.Table idx = session.query(
                    "SELECT pg_get_indexdef(indexrelid) AS def FROM pg_catalog.pg_index WHERE indrelid = " + stat.oid, timeoutMs);
                for (int r = 0; r < idx.rowCount(); r++) {
                    rollback.append(idx.getString(r, "def")).append(";\n");
                }
            } catch (Exception ignored) {
                // ignore
            }
            try {
                PgDbaQueryService.Table cons = session.query(
                    "SELECT conname, pg_get_constraintdef(oid) AS def FROM pg_catalog.pg_constraint WHERE conrelid = " + stat.oid, timeoutMs);
                for (int r = 0; r < cons.rowCount(); r++) {
                    rollback.append("ALTER TABLE ").append(qualified).append(" ADD CONSTRAINT ").append(PgDbaSql.quoteIdent(cons.getString(r, "conname")))
                        .append(" ").append(cons.getString(r, "def")).append(";\n");
                }
            } catch (Exception ignored) {
                // ignore
            }
            try {
                PgDbaQueryService.Table trg = session.query(
                    "SELECT pg_get_triggerdef(oid) AS def FROM pg_catalog.pg_trigger WHERE tgrelid = " + stat.oid + " AND NOT tgisinternal", timeoutMs);
                for (int r = 0; r < trg.rowCount(); r++) {
                    rollback.append(trg.getString(r, "def")).append(";\n");
                }
            } catch (Exception ignored) {
                // ignore
            }
            try {
                PgDbaQueryService.Table cmt = session.query(
                    "SELECT obj_description(" + stat.oid + ", 'pg_class') AS comment", timeoutMs);
                if (cmt.rowCount() > 0 && cmt.getStringOrNull(0, "comment") != null) {
                    rollback.append("COMMENT ON TABLE ").append(qualified).append(" IS ")
                        .append(PgDbaSql.quoteLiteral(cmt.getString(0, "comment"))).append(";\n");
                }
            } catch (Exception ignored) {
                // ignore
            }

            if (rename) {
                rollback.insert(0, "ALTER TABLE " + depQualified + " RENAME TO " + PgDbaSql.quoteIdent(stat.name) + ";\n");
                exec.append("BEGIN;\n")
                    .append("SET LOCAL lock_timeout = '2s';\n")
                    .append("SET LOCAL statement_timeout = '30s';\n")
                    .append("ALTER TABLE ").append(qualified).append(" RENAME TO ").append(PgDbaSql.quoteIdent(depName)).append(";\n")
                    .append("COMMIT;\n");
            } else {
                exec.append("BEGIN;\n")
                    .append("SET LOCAL lock_timeout = '2s';\n")
                    .append("SET LOCAL statement_timeout = '30s';\n")
                    .append("REVOKE ALL ON TABLE ").append(qualified).append(" FROM PUBLIC;\n");
                for (int r = 0; r < grants.rowCount(); r++) {
                    String grantee = grants.getString(r, "grantee");
                    if ("PUBLIC".equals(grantee)) {
                        continue;
                    }
                    exec.append("REVOKE ALL ON TABLE ").append(qualified).append(" FROM ").append(PgDbaSql.quoteIdent(grantee)).append(";\n");
                }
                exec.append("COMMIT;\n");
            }
        }
        return new String[]{exec.toString(), rollback.toString()};
    }

    private void showFunctionCleanupSample() {
        final PgDbaSnapshot.FunctionGrade grade = selectedFuncGrade();
        if (grade == null) {
            return;
        }
        final PgDbaTarget target = requireTarget();
        final PgDbaSnapshot.FunctionStat stat = grade.stat;
        final String stamp = PgDbaSql.todayStamp();
        final String depName = "_dep_" + stamp + "_" + stat.name;
        final String fnSignature = PgDbaSql.qualified(stat.schema, stat.name) + "(" + stat.identityArgs + ")";
        final String depSignature = PgDbaSql.qualified(stat.schema, depName) + "(" + stat.identityArgs + ")";
        try {
            final String[][] results = UIUtils.runWithDialog(monitor -> new String[][]{
                buildFunctionDeprecation(monitor, target, stat, false, stamp, depName, fnSignature, depSignature),
                buildFunctionDeprecation(monitor, target, stat, true, stamp, depName, fnSignature, depSignature)
            });
            StringBuilder text = new StringBuilder();
            text.append("-- 정리용 샘플 SQL — 자동 실행하지 않았습니다. 내용을 확인한 뒤 SQL 에디터나 Safe DDL Runner에서 직접 실행하세요.\n");
            text.append("-- 대상: ").append(stat.qualifiedName()).append("\n\n");
            text.append("■ 1) 권한 회수 (REVOKE EXECUTE) 샘플\n").append(results[0][0]).append("\n");
            text.append("■ 2) 이름 변경 (_dep_ 접두어) 샘플 — 호출부가 깨지면 사용 여부를 바로 알 수 있습니다\n").append(results[1][0]).append("\n");
            text.append("■ 참고) 권한 회수안의 롤백 SQL\n").append(results[0][1]).append("\n");
            new PgDbaDialogs.TextDialog(root.getShell(), "정리용 샘플 SQL — " + stat.qualifiedName(),
                "복사해 SQL 에디터나 Safe DDL Runner에서 실행하세요. 이 대시보드는 DDL을 실행하지 않습니다.", text.toString(), true).open();
        } catch (Exception e) {
            MessageDialog.openError(root.getShell(), "정리용 샘플 SQL", String.valueOf(e.getMessage()));
        }
    }

    @NotNull
    private String[] buildFunctionDeprecation(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PgDbaTarget target,
        @NotNull PgDbaSnapshot.FunctionStat stat,
        boolean rename,
        @NotNull String stamp,
        @NotNull String depName,
        @NotNull String fnSignature,
        @NotNull String depSignature
    ) throws org.jkiss.dbeaver.DBException {
        StringBuilder exec = new StringBuilder();
        StringBuilder rollback = new StringBuilder();
        rollback.append("-- 롤백 SQL — ").append(stat.qualifiedName()).append(" (생성 ").append(PgDbaSql.nowText())
            .append(", 모드 ").append(rename ? "RENAME" : "REVOKE").append(")\n\n");
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "정리용 샘플 SQL 준비")) {
            int timeoutMs = editor.getQueryTimeoutMs();
            try {
                PgDbaQueryService.Table def = session.query(
                    "SELECT pg_get_functiondef(" + stat.oid + ") AS def", timeoutMs);
                if (def.rowCount() > 0) {
                    rollback.append("-- [원본 함수 정의]\n").append(def.getString(0, "def"))
                        .append(def.getString(0, "def").trim().endsWith(";") ? "\n" : ";\n");
                }
            } catch (Exception e) {
                rollback.append("-- (pg_get_functiondef 실패: ").append(e.getMessage()).append(")\n");
            }
            PgDbaQueryService.Table meta = session.query(
                "SELECT p.proacl IS NULL AS default_acl, pg_get_userbyid(p.proowner) AS owner, obj_description(p.oid, 'pg_proc') AS comment,\n"
                    + "       (SELECT string_agg(DISTINCT CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE a.grantee::regrole::text END, ', ')\n"
                    + "          FROM aclexplode(p.proacl) a WHERE a.privilege_type = 'EXECUTE') AS grantees\n"
                    + "FROM pg_catalog.pg_proc p WHERE p.oid = " + stat.oid,
                timeoutMs);
            boolean defaultAcl = false;
            String grantees = "";
            if (meta.rowCount() > 0) {
                defaultAcl = meta.getBoolean(0, "default_acl");
                String g = meta.getStringOrNull(0, "grantees");
                grantees = g == null ? "" : g;
                rollback.append("\n-- [소유자·코멘트·권한 원복]\n");
                rollback.append("ALTER FUNCTION ").append(rename ? depSignature : fnSignature).append(" OWNER TO ")
                    .append(PgDbaSql.quoteIdent(meta.getString(0, "owner"))).append(";\n");
                String comment = meta.getStringOrNull(0, "comment");
                if (comment != null) {
                    rollback.append("COMMENT ON FUNCTION ").append(rename ? depSignature : fnSignature).append(" IS ")
                        .append(PgDbaSql.quoteLiteral(comment)).append(";\n");
                }
            }
            if (defaultAcl) {
                rollback.append("-- 기본값(proacl NULL) → PUBLIC EXECUTE 재현\nGRANT EXECUTE ON FUNCTION ")
                    .append(rename ? depSignature : fnSignature).append(" TO PUBLIC;\n");
            } else if (!grantees.isEmpty()) {
                for (String grantee : grantees.split(",")) {
                    String g = grantee.trim();
                    rollback.append("GRANT EXECUTE ON FUNCTION ").append(rename ? depSignature : fnSignature)
                        .append(" TO ").append("PUBLIC".equals(g) ? "PUBLIC" : PgDbaSql.quoteIdent(g)).append(";\n");
                }
            }
            if (rename) {
                rollback.insert(0, "ALTER FUNCTION " + depSignature + " RENAME TO " + PgDbaSql.quoteIdent(stat.name) + ";\n");
                exec.append("BEGIN;\n")
                    .append("SET LOCAL lock_timeout = '2s';\n")
                    .append("SET LOCAL statement_timeout = '30s';\n")
                    .append("ALTER FUNCTION ").append(fnSignature).append(" RENAME TO ").append(PgDbaSql.quoteIdent(depName)).append(";\n")
                    .append("COMMIT;\n");
            } else {
                exec.append("BEGIN;\n")
                    .append("SET LOCAL lock_timeout = '2s';\n")
                    .append("SET LOCAL statement_timeout = '30s';\n")
                    .append("REVOKE EXECUTE ON FUNCTION ").append(fnSignature).append(" FROM PUBLIC;\n");
                if (!defaultAcl && !grantees.isEmpty()) {
                    for (String grantee : grantees.split(",")) {
                        String g = grantee.trim();
                        if (g.isEmpty() || "PUBLIC".equals(g)) {
                            continue;
                        }
                        exec.append("REVOKE EXECUTE ON FUNCTION ").append(fnSignature).append(" FROM ").append(PgDbaSql.quoteIdent(g)).append(";\n");
                    }
                }
                exec.append("COMMIT;\n");
            }
        }
        return new String[]{exec.toString(), rollback.toString()};
    }

    // ----------------------------------------------------------- reclaim report

    private void showReclaimReport() {
        long aBytes = 0;
        long bBytes = 0;
        int aCount = 0;
        int bCount = 0;
        long usedBytes = 0;
        List<PgDbaSnapshot.TableGrade> candidates = new ArrayList<>();
        for (PgDbaSnapshot.TableGrade grade : tableGrades) {
            if (grade.grade.startsWith("A")) {
                aCount++;
                aBytes += grade.stat.sizeBytes;
                candidates.add(grade);
            } else if (grade.grade.startsWith("B")) {
                bCount++;
                bBytes += grade.stat.sizeBytes;
                candidates.add(grade);
            } else if (grade.grade.startsWith("사용")) {
                usedBytes += grade.stat.sizeBytes;
            }
        }
        candidates.sort(Comparator.comparingLong((PgDbaSnapshot.TableGrade g) -> g.stat.sizeBytes).reversed());
        long dbSize = databaseSizeBytes;
        long totalCandidate = aBytes + bBytes;
        StringBuilder text = new StringBuilder();
        text.append("■ 용량 회수 리포트 (").append(PgDbaSql.nowText()).append(")\n");
        text.append("DB 크기: ").append(PgDbaSql.bytes(dbSize)).append(" (사용 중 테이블 합 ").append(PgDbaSql.bytes(usedBytes)).append(")\n");
        text.append("미사용 후보(A · 청정): ").append(aCount).append("개 · ").append(PgDbaSql.bytes(aBytes)).append("\n");
        text.append("윈도우 내 조용(B): ").append(bCount).append("개 · ").append(PgDbaSql.bytes(bBytes)).append("\n");
        text.append("정리 시 약 ").append(PgDbaSql.bytes(totalCandidate)).append(" 회수 가능")
            .append(dbSize > 0 ? String.format(Locale.ROOT, " (DB의 %.1f%%)", 100.0 * totalCandidate / dbSize) : "")
            .append(" — 스토리지 자동 축소는 없지만 공간 재사용·스냅샷/백업 크기 감소·증설 지연 기대\n");
        text.append("※ RDS/Aurora 스토리지는 자동으로 줄어들지 않습니다. 미사용 인덱스 합계는 'Dead Tuple · 인덱스 검진' 탭에서 확인하세요.\n\n");
        text.append("| 등급 | 테이블 | 크기 | 사유 |\n|---|---|---|---|\n");
        int limit = Math.min(candidates.size(), 30);
        for (int i = 0; i < limit; i++) {
            PgDbaSnapshot.TableGrade grade = candidates.get(i);
            text.append("| ").append(grade.grade).append(" | ").append(grade.stat.qualifiedName())
                .append(" | ").append(PgDbaSql.bytes(grade.stat.sizeBytes)).append(" | ").append(PgDbaSql.oneLine(grade.reason)).append(" |\n");
        }
        if (candidates.size() > limit) {
            text.append("| … | 외 ").append(candidates.size() - limit).append("개 | | |\n");
        }
        new PgDbaDialogs.TextDialog(root.getShell(), "용량 회수 리포트", "Markdown 표로 복사해 보고서에 붙여넣을 수 있습니다.", text.toString(), true).open();
    }
}
