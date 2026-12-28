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

import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Group;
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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tab 1 — 계정 발급 · 관리 · 회수 (VALID UNTIL, 권한 셋, GRANT 역추적, 영향도 확인 후 회수).
 */
public class PgDbaAccountsTab extends PgDbaAbstractTab {

    private static final Pattern TEMPLATE_TOKEN = Pattern.compile("\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");

    private static final class GroupRole {
        final String name;
        final String comment;

        GroupRole(String name, String comment) {
            this.name = name;
            this.comment = comment;
        }
    }

    private static final class AccountRow {
        String rolname;
        String validState;
        String validUntil;
        long remainingDays;
        long activeSessions;
        String memberOf;
        String comment;
        boolean superuser;
    }

    // issue form
    private Combo orgCombo;
    private Text idText;
    private Text teamText;
    private Text nameText;
    private Text emailText;
    private Text passwordText;
    private Spinner validDaysSpinner;
    private Label roleIdPreview;
    private Text roleSetFilterText;
    private Table roleSetTable;
    private Text sqlPreviewText;
    private Button openEditorButton;
    private Button copySqlButton;
    private Button guideCopyButton;
    private boolean emailEdited;
    private boolean updatingEmail;
    private boolean formInitialized;

    // account list
    private Text filterText;
    private Button includeReservedCheck;
    private Table accountTable;
    private Button extendButton;
    private Button traceButton;
    private Button revokeButton;
    private Button reloadButton;

    private final List<GroupRole> groupRoles = new ArrayList<>();
    /** Checked role names kept outside the (filterable) table items so filtering never loses their state. */
    private final Set<String> checkedRoleNames = new LinkedHashSet<>();
    private volatile List<GroupRole> loadedRoles = new ArrayList<>();
    private volatile List<AccountRow> loadedAccounts = new ArrayList<>();
    private volatile boolean includeReserved;

    public PgDbaAccountsTab(@NotNull PgDbaDashboardEditor editor) {
        super(editor, PgDbaConstants.TAB_ACCOUNTS, "계정 발급 · 관리 · 회수");
    }

    @Override
    protected void createContent(@NotNull Composite parent) {
        PgDbaOps.createTabBanner(parent,
            "계정 발급 SQL 생성 · VALID UNTIL 관리 · GRANT 역추적 · 계정 회수",
            true,
            "계정 목록·GRANT 역추적은 SELECT 전용 조회입니다. 변경 실행은 [만료일 연장...](ALTER ROLE ... VALID UNTIL)과 "
                + "[계정 회수](REASSIGN OWNED → DROP OWNED → DROP ROLE) 두 버튼뿐이며, 실행 전 확인 창에서 실행될 SQL 전체와 구분을 보여 줍니다. "
                + "계정 발급은 SQL만 만들며 자동 실행하지 않습니다 — [SQL 에디터로 열기]·[SQL 복사]로 직접 실행하세요.");
        SashForm sash = new SashForm(parent, SWT.VERTICAL);
        sash.setLayoutData(new GridData(GridData.FILL_BOTH));
        createIssueForm(sash);
        createAccountList(sash);
        sash.setWeights(45, 55);
        // Fill the org prefix combo and defaults from the local config immediately, before the first DB load finishes.
        config = editor.getConfig();
        applyConfigToForm(true);
        formInitialized = true;
    }

    private void createIssueForm(@NotNull Composite parent) {
        Group group = new Group(parent, SWT.NONE);
        group.setText("계정 발급 (CREATE ROLE → COMMENT → VALID UNTIL → GRANT)");
        group.setLayoutData(new GridData(GridData.FILL_BOTH));
        GridLayout layout = new GridLayout(6, false);
        layout.verticalSpacing = 4;
        group.setLayout(layout);

        new Label(group, SWT.NONE).setText("소속 접두어");
        orgCombo = new Combo(group, SWT.DROP_DOWN);
        GridData orgData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        orgData.widthHint = 90;
        orgCombo.setLayoutData(orgData);
        orgCombo.setToolTipText("목록에서 고르거나 직접 입력 (예: rf, win). 로컬 설정의 소속 접두어 목록을 사용합니다.");
        orgCombo.addListener(SWT.Modify, e -> onIdentityChanged());
        orgCombo.addListener(SWT.Selection, e -> onIdentityChanged());

        new Label(group, SWT.NONE).setText("사번");
        idText = new Text(group, SWT.SINGLE | SWT.BORDER);
        GridData idData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        idData.widthHint = 90;
        idText.setLayoutData(idData);
        idText.addListener(SWT.Modify, e -> onIdentityChanged());

        new Label(group, SWT.NONE).setText("팀");
        teamText = new Text(group, SWT.SINGLE | SWT.BORDER);
        GridData teamData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        teamData.widthHint = 110;
        teamText.setLayoutData(teamData);
        teamText.addListener(SWT.Modify, e -> updateSqlPreview());

        // 2줄: 이름 · [입력] | 이메일 · [입력] — 접두어·사번·도메인 규칙으로 자동 조합 (버튼 없음)
        new Label(group, SWT.NONE).setText("이름");
        nameText = new Text(group, SWT.SINGLE | SWT.BORDER);
        GridData nameData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        nameData.widthHint = 110;
        nameText.setLayoutData(nameData);
        nameText.addListener(SWT.Modify, e -> updateSqlPreview());

        new Label(group, SWT.NONE).setText("이메일");
        emailText = new Text(group, SWT.SINGLE | SWT.BORDER);
        GridData emailData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        emailData.horizontalSpan = 3;
        emailData.widthHint = 200;
        emailText.setLayoutData(emailData);
        emailText.setToolTipText("로컬 설정의 이메일 패턴(접두어·사번·도메인)으로 자동 조합됩니다. 직접 수정한 이메일은 그대로 유지됩니다.");
        emailText.addListener(SWT.Modify, e -> {
            if (!updatingEmail && emailText.getText().trim().length() > 0) {
                emailEdited = true;
            }
            updateSqlPreview();
        });

        // 3줄: 초기 비밀번호 · [입력] · [로컬 설정 불러오기] | 유효기간 (일) · [90]
        new Label(group, SWT.NONE).setText("초기 비밀번호");
        passwordText = new Text(group, SWT.SINGLE | SWT.BORDER);
        GridData pwData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        pwData.horizontalSpan = 2;
        pwData.widthHint = 150;
        passwordText.setLayoutData(pwData);
        passwordText.setToolTipText("로컬 설정(account-issuer-config.json)의 기본 초기 비밀번호를 불러오거나 직접 입력합니다.");
        passwordText.addListener(SWT.Modify, e -> updateSqlPreview());

        Button loadPwButton = new Button(group, SWT.PUSH);
        loadPwButton.setText("로컬 설정 불러오기");
        loadPwButton.setToolTipText("로컬 설정(계정 양식·안내문 설정)의 기본 초기 비밀번호를 이 칸에 채웁니다.");
        loadPwButton.addListener(SWT.Selection, e -> {
            if (config != null && config.defaultPassword != null) {
                passwordText.setText(config.defaultPassword);
            } else {
                MessageDialog.openInformation(group.getShell(), "초기 비밀번호", "로컬 설정에 기본 초기 비밀번호가 없습니다. [계정 양식·안내문 설정...]에서 먼저 저장하세요.");
            }
        });

        new Label(group, SWT.NONE).setText("유효기간 (일)");
        validDaysSpinner = new Spinner(group, SWT.BORDER);
        validDaysSpinner.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        validDaysSpinner.setMinimum(1);
        validDaysSpinner.setMaximum(3650);
        validDaysSpinner.setSelection(90);
        validDaysSpinner.setToolTipText("VALID UNTIL — 지금부터 N일 뒤 만료됩니다 (ALTER ROLE ... VALID UNTIL now() + interval 'N days').");
        validDaysSpinner.addListener(SWT.Modify, e -> updateSqlPreview());
        validDaysSpinner.addListener(SWT.Selection, e -> updateSqlPreview());

        // 4줄: 요약 라벨 한 줄 (6컬럼 전체 사용)
        roleIdPreview = new Label(group, SWT.NONE);
        GridData previewData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        previewData.horizontalSpan = 6;
        roleIdPreview.setLayoutData(previewData);
        roleIdPreview.setText("계정 아이디: -");

        Composite roleSetHeader = new Composite(group, SWT.NONE);
        roleSetHeader.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 6, 1));
        GridLayout roleHeaderLayout = new GridLayout(2, false);
        roleHeaderLayout.marginWidth = 0;
        roleHeaderLayout.marginHeight = 0;
        roleSetHeader.setLayout(roleHeaderLayout);

        Label roleSetLabel = new Label(roleSetHeader, SWT.NONE);
        roleSetLabel.setText("DB 내 권한 셋 (NOLOGIN 그룹 롤 — 체크한 롤을 GRANT)");
        roleSetLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        roleSetFilterText = new Text(roleSetHeader, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        GridData roleFilterData = new GridData(SWT.RIGHT, SWT.CENTER, false, false);
        roleFilterData.widthHint = 220;
        roleSetFilterText.setLayoutData(roleFilterData);
        roleSetFilterText.setMessage("권한 롤 검색...");
        roleSetFilterText.setToolTipText("권한 롤 이름·설명으로 실시간 필터링합니다. 체크한 권한 롤은 검색어를 바꿔도 유지되어 SQL에 그대로 반영됩니다.");
        roleSetFilterText.addListener(SWT.Modify, e -> populateRoleTable());

        roleSetTable = new Table(group, SWT.CHECK | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData roleTableData = new GridData(GridData.FILL_HORIZONTAL);
        roleTableData.horizontalSpan = 6;
        roleTableData.heightHint = 96;
        roleSetTable.setLayoutData(roleTableData);
        roleSetTable.setHeaderVisible(true);
        TableColumn roleNameCol = UIUtils.createTableColumn(roleSetTable, SWT.LEFT, "권한 롤");
        roleNameCol.setWidth(240);
        TableColumn roleCommentCol = UIUtils.createTableColumn(roleSetTable, SWT.LEFT, "설명");
        roleCommentCol.setWidth(460);
        roleSetTable.addListener(SWT.Selection, e -> {
            if (e.detail == SWT.CHECK && e.item instanceof TableItem item && item.getData() instanceof String role) {
                if (item.getChecked()) {
                    checkedRoleNames.add(role);
                } else {
                    checkedRoleNames.remove(role);
                }
                updateSqlPreview();
            }
        });

        sqlPreviewText = new Text(group, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData sqlData = new GridData(GridData.FILL_BOTH);
        sqlData.horizontalSpan = 6;
        sqlData.heightHint = 130;
        sqlPreviewText.setLayoutData(sqlData);
        UIUtils.applyMonospaceFont(sqlPreviewText);

        Composite buttons = new Composite(group, SWT.NONE);
        GridData buttonsData = new GridData(GridData.FILL_HORIZONTAL);
        buttonsData.horizontalSpan = 6;
        buttons.setLayoutData(buttonsData);
        GridLayout buttonsLayout = new GridLayout(4, false);
        buttonsLayout.marginWidth = 0;
        buttonsLayout.marginHeight = 0;
        buttons.setLayout(buttonsLayout);

        openEditorButton = new Button(buttons, SWT.PUSH);
        openEditorButton.setText("SQL 에디터로 열기");
        openEditorButton.setToolTipText("계정 발급 SQL을 새 SQL 에디터 탭으로 엽니다 — 자동 실행하지 않습니다. 에디터에서 세션·오류 메시지를 보며 내용을 확인한 뒤 직접 실행하세요.");
        openEditorButton.addListener(SWT.Selection, e -> openCreateSqlInEditor());

        copySqlButton = new Button(buttons, SWT.PUSH);
        copySqlButton.setText("SQL 복사");
        copySqlButton.setToolTipText("아래 미리보기의 계정 발급 SQL 전체를 클립보드에 복사합니다 (실행 안 함).");
        copySqlButton.addListener(SWT.Selection, e -> {
            PgDbaOps.copyToClipboard(group.getShell(), sqlPreviewText.getText());
            setStatus("계정 발급 SQL을 클립보드에 복사했습니다 (실행 안 함).", false);
        });

        guideCopyButton = new Button(buttons, SWT.PUSH);
        guideCopyButton.setText("안내문 복사");
        guideCopyButton.setToolTipText("발급 안내문 템플릿으로 만든 안내문을 클립보드에 복사합니다 (메일/메신저로 전달).");
        guideCopyButton.addListener(SWT.Selection, e -> copyGuide());

        Button configButton = new Button(buttons, SWT.PUSH);
        configButton.setText("계정 양식·안내문 설정...");
        configButton.setToolTipText("계정 전용 설정 — 소속 접두어(rf, win), 계정 아이디/이메일 패턴, 기본 팀·만료일·초기 비밀번호, Comment 양식, 계정 발급 SQL 템플릿, 발급 안내문 템플릿 (로컬 JSON).");
        configButton.addListener(SWT.Selection, e -> openConfigDialog());
    }

    private void createAccountList(@NotNull Composite parent) {
        Composite listComposite = new Composite(parent, SWT.NONE);
        listComposite.setLayoutData(new GridData(GridData.FILL_BOTH));
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 0;
        layout.marginHeight = 2;
        listComposite.setLayout(layout);

        Label listTitle = new Label(listComposite, SWT.WRAP);
        listTitle.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        listTitle.setText("계정 목록 [조회 전용 SELECT] — pg_roles · pg_auth_members · pg_stat_activity 조회 결과입니다. "
            + "[계정 목록 새로고침]·[GRANT 역추적 보기]는 SELECT만 수행하고, [만료일 연장...]·[계정 회수 (영향도 확인)]는 확인 창을 거쳐 변경 SQL을 실행합니다.");

        Composite toolbar = new Composite(listComposite, SWT.NONE);
        toolbar.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout toolbarLayout = new GridLayout(8, false);
        toolbarLayout.marginWidth = 0;
        toolbarLayout.marginHeight = 0;
        toolbar.setLayout(toolbarLayout);

        new Label(toolbar, SWT.NONE).setText("검색");
        filterText = new Text(toolbar, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        GridData filterData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        filterData.widthHint = 160;
        filterText.setLayoutData(filterData);
        filterText.addListener(SWT.Modify, e -> applyAccountFilter());

        includeReservedCheck = new Button(toolbar, SWT.CHECK);
        includeReservedCheck.setText("예약 롤(rds_*/pg_*) 포함");
        includeReservedCheck.setToolTipText("조회 결과에 예약 롤(pg_*, rds_*)도 함께 표시합니다 (SELECT 조회만 바뀜).");
        includeReservedCheck.addListener(SWT.Selection, e -> {
            includeReserved = includeReservedCheck.getSelection();
            reload(true);
        });

        reloadButton = new Button(toolbar, SWT.PUSH);
        reloadButton.setText("계정 목록 새로고침");
        reloadButton.setToolTipText("조회 전용(SELECT) — 계정(로그인 롤)과 NOLOGIN 권한 롤 목록을 다시 읽습니다.");
        reloadButton.addListener(SWT.Selection, e -> reload(true));

        new Label(toolbar, SWT.NONE).setLayoutData(new GridData(GridData.FILL_HORIZONTAL));

        extendButton = new Button(toolbar, SWT.PUSH);
        extendButton.setText("만료일 연장...");
        extendButton.setToolTipText("변경 실행(DDL) — 선택한 계정의 VALID UNTIL을 지금부터 N일 뒤로 연장합니다. 실행 SQL: DO $$ EXECUTE format('ALTER ROLE %I VALID UNTIL %L', rolname, now() + interval 'N days') $$; 확인 창에서 SQL을 보여 준 뒤 별도 세션에서 실행합니다.");
        extendButton.addListener(SWT.Selection, e -> extendSelected());

        traceButton = new Button(toolbar, SWT.PUSH);
        traceButton.setText("GRANT 역추적 보기");
        traceButton.setToolTipText("조회 전용(SELECT) — pg_shdepend · pg_default_acl · pg_auth_members · pg_db_role_setting을 읽어 이 역할이 소유·권한을 가진 객체, 기본 권한, 멤버십, 역할별 설정을 보여 줍니다. 변경 없음.");
        traceButton.addListener(SWT.Selection, e -> showGrantTrace());

        revokeButton = new Button(toolbar, SWT.PUSH);
        revokeButton.setText("계정 회수 (영향도 확인)");
        revokeButton.setToolTipText("변경 실행(DDL, 되돌릴 수 없음) — 먼저 영향도(GRANT 역추적)를 보여 주고, 새 소유자를 입력하면 REASSIGN OWNED → DROP OWNED → DROP ROLE SQL을 확인 창에서 보여 준 뒤 실행합니다. 다른 DB의 객체는 그 DB에서 먼저 실행해야 합니다.");
        revokeButton.addListener(SWT.Selection, e -> revokeSelected());

        accountTable = new Table(listComposite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        accountTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        accountTable.setHeaderVisible(true);
        accountTable.setLinesVisible(true);
        String[] columns = {"롤명", "상태", "VALID UNTIL", "남은 일", "소속 롤 (member of)", "활성 세션", "코멘트"};
        int[] widths = {170, 90, 150, 70, 220, 70, 380};
        for (int i = 0; i < columns.length; i++) {
            TableColumn column = UIUtils.createTableColumn(accountTable, SWT.LEFT, columns[i]);
            column.setWidth(widths[i]);
        }
        accountTable.addListener(SWT.Selection, e -> updateActionButtons());
    }

    private void openConfigDialog() {
        // Reload from disk first so changes saved from the dashboard settings dialog are kept when saving.
        editor.reloadConfig();
        config = editor.getConfig();
        PgDbaDialogs.AccountTemplateSettingsDialog dialog = new PgDbaDialogs.AccountTemplateSettingsDialog(root.getShell(), config);
        if (dialog.open() == Window.OK && dialog.isSaved()) {
            editor.reloadConfig();
            config = editor.getConfig();
            applyConfigToForm(false);
            setStatus("계정 양식·안내문 설정을 저장했습니다.", false);
        }
    }

    private void applyConfigToForm(boolean overwriteFields) {
        PgDbaLocalStore.IssuerConfig cfg = config;
        if (cfg == null) {
            return;
        }
        List<String> prefixList = PgDbaLocalStore.sanitizeOrgPrefixes(cfg.orgPrefixes);
        String[] prefixes = prefixList.toArray(new String[0]);
        String currentPrefix = orgCombo.getText() == null ? "" : orgCombo.getText().trim();
        if (!Arrays.equals(orgCombo.getItems(), prefixes)) {
            orgCombo.setItems(prefixes);
            // Combo.setItems clears the editable text on Windows — restore it so reloads don't leave the combo blank.
            if (!currentPrefix.isEmpty()) {
                orgCombo.setText(currentPrefix);
            }
        }
        if ((overwriteFields || orgCombo.getText().trim().isEmpty()) && prefixes.length > 0) {
            orgCombo.setText(prefixes[0]);
            orgCombo.select(0);
        }
        if (overwriteFields) {
            if (teamText.getText().isEmpty() && cfg.defaultTeam != null) {
                teamText.setText(cfg.defaultTeam);
            }
            if (passwordText.getText().isEmpty() && cfg.defaultPassword != null && !cfg.defaultPassword.isEmpty()) {
                passwordText.setText(cfg.defaultPassword);
            }
            validDaysSpinner.setSelection(Math.max(1, Math.min(3650, cfg.defaultValidDays)));
            emailEdited = false;
            updateAutoEmail();
        }
        updateSqlPreview();
    }

    private void onIdentityChanged() {
        updateAutoEmail();
        updateSqlPreview();
    }

    private void updateAutoEmail() {
        if (emailEdited || config == null || emailText == null || emailText.isDisposed()) {
            return;
        }
        String email = buildEmail();
        updatingEmail = true;
        try {
            emailText.setText(email);
        } finally {
            updatingEmail = false;
        }
    }

    @NotNull
    private String prefix() {
        return orgCombo == null ? "" : orgCombo.getText().trim();
    }

    @NotNull
    private String employeeId() {
        return idText == null ? "" : idText.getText().trim();
    }

    @NotNull
    private String roleName() {
        String pattern = config == null ? "{prefix}_{id}" : config.rolePattern;
        return pattern.replace("{prefix}", prefix()).replace("{id}", employeeId()).trim();
    }

    @NotNull
    private String buildEmail() {
        if (config == null) {
            return "";
        }
        String pattern = config.emailPattern == null ? "{prefix}.{id}@{domain}" : config.emailPattern;
        return pattern.replace("{prefix}", prefix())
            .replace("{id}", employeeId())
            .replace("{domain}", config.emailDomain == null ? "" : config.emailDomain)
            .trim();
    }

    @NotNull
    private List<String> checkedRoles() {
        List<String> result = new ArrayList<>();
        for (GroupRole role : groupRoles) {
            if (checkedRoleNames.contains(role.name)) {
                result.add(role.name);
            }
        }
        for (String name : checkedRoleNames) {
            if (!result.contains(name)) {
                result.add(name);
            }
        }
        return result;
    }

    @NotNull
    private String fieldText(@Nullable Text field) {
        return field == null ? "" : field.getText().trim();
    }

    @NotNull
    private String renderComment() {
        PgDbaLocalStore.IssuerConfig cfg = config;
        String template = cfg == null || cfg.commentTemplate == null || cfg.commentTemplate.isBlank()
            ? PgDbaLocalStore.DEFAULT_COMMENT_TEMPLATE : cfg.commentTemplate;
        Map<String, String> values = new LinkedHashMap<>();
        values.put("prefix", prefix());
        values.put("id", employeeId());
        values.put("team", fieldText(teamText));
        values.put("name", fieldText(nameText));
        values.put("email", fieldText(emailText));
        String rendered = applyTemplate(template, values);
        // 빈 {team} 등으로 생긴 중복 공백과 앞뒤 공백을 정리한다.
        return rendered.replaceAll("\\s+", " ").trim();
    }

    @NotNull
    private String buildGrantBlock(@NotNull String roleIdent) {
        StringBuilder block = new StringBuilder();
        for (String granted : checkedRoles()) {
            if (block.length() > 0) {
                block.append('\n');
            }
            block.append("GRANT ").append(PgDbaSql.quoteIdent(granted)).append(" TO ").append(roleIdent).append(';');
        }
        if (block.length() == 0) {
            block.append("-- (권한 롤을 체크하면 GRANT 문이 여기에 추가됩니다)");
        }
        return block.toString();
    }

    @NotNull
    private static String applyTemplate(@NotNull String template, @NotNull Map<String, String> values) {
        Matcher matcher = TEMPLATE_TOKEN.matcher(template);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String replacement = values.get(matcher.group(1));
            matcher.appendReplacement(result,
                Matcher.quoteReplacement(replacement == null ? matcher.group(0) : replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    @NotNull
    private String buildCreateSql() {
        String role = roleName();
        String roleDisplay = role.isEmpty() ? "<아이디>" : role;
        String roleIdent = PgDbaSql.quoteIdent(roleDisplay);
        String roleLiteral = PgDbaSql.quoteLiteral(roleDisplay);
        String pw = passwordText == null ? "" : passwordText.getText();
        String passwordLiteral = PgDbaSql.quoteLiteral(pw.isEmpty() ? "<초기 비밀번호>" : pw);
        int days = validDaysSpinner == null ? 90 : validDaysSpinner.getSelection();
        String commentLiteral = PgDbaSql.quoteLiteral(renderComment());

        PgDbaServerInfo serverInfo = editor.getServerInfo();
        String dbName = serverInfo == null || serverInfo.databaseName == null ? "?" : serverInfo.databaseName;
        PgDbaLocalStore.IssuerConfig cfg = config;
        String template = cfg == null || cfg.sqlTemplate == null || cfg.sqlTemplate.isBlank()
            ? PgDbaLocalStore.DEFAULT_SQL_TEMPLATE : cfg.sqlTemplate;

        Map<String, String> values = new LinkedHashMap<>();
        values.put("db", dbName);
        values.put("role", roleIdent);
        values.put("roleLiteral", roleLiteral);
        values.put("password", passwordLiteral);
        values.put("comment", commentLiteral);
        values.put("validDays", String.valueOf(days));
        values.put("grantBlock", buildGrantBlock(roleIdent));

        String sql = applyTemplate(template, values);
        if (!sql.endsWith("\n")) {
            sql = sql + "\n";
        }
        return sql;
    }

    private void updateSqlPreview() {
        if (sqlPreviewText == null || sqlPreviewText.isDisposed()) {
            return;
        }
        String role = roleName();
        int days = validDaysSpinner == null ? 90 : validDaysSpinner.getSelection();
        roleIdPreview.setText("계정 아이디: " + (role.isEmpty() ? "-" : role)
            + " · 이메일: " + (emailText == null ? "" : emailText.getText().trim())
            + " · 유효기간: " + days + "일");
        sqlPreviewText.setText(buildCreateSql());
        boolean ready = !role.isEmpty() && !employeeId().isEmpty();
        boolean passwordReady = passwordText != null && !passwordText.getText().isEmpty();
        if (openEditorButton != null && !openEditorButton.isDisposed()) {
            openEditorButton.setEnabled(ready && passwordReady);
        }
        if (copySqlButton != null && !copySqlButton.isDisposed()) {
            copySqlButton.setEnabled(!role.isEmpty());
        }
        if (guideCopyButton != null && !guideCopyButton.isDisposed()) {
            guideCopyButton.setEnabled(ready);
        }
    }

    @NotNull
    private String buildGuideText() {
        PgDbaLocalStore.IssuerConfig cfg = config == null ? new PgDbaLocalStore.IssuerConfig() : config;
        String template = cfg.guideTemplate == null ? "" : cfg.guideTemplate;
        String service = cfg.serviceName == null || cfg.serviceName.isBlank() ? "데이터베이스" : cfg.serviceName;
        String team = teamText == null ? "" : teamText.getText().trim();
        return template
            .replace("{id}", roleName())
            .replace("{email}", emailText == null ? "" : emailText.getText().trim())
            .replace("{password}", passwordText == null ? "" : passwordText.getText())
            .replace("{valid_days}", String.valueOf(validDaysSpinner == null ? 90 : validDaysSpinner.getSelection()))
            .replace("{team}", team)
            .replace("{name}", nameText == null ? "" : nameText.getText().trim())
            .replace("{service}", service)
            .replace("{console_url}", cfg.consoleUrl == null ? "" : cfg.consoleUrl);
    }

    private void copyGuide() {
        String role = roleName();
        if (role.isEmpty() || employeeId().isEmpty()) {
            MessageDialog.openWarning(root.getShell(), "발급 안내문", "소속 접두어와 사번을 입력해 주세요.");
            return;
        }
        String guide = buildGuideText();
        PgDbaOps.copyToClipboard(root.getShell(), guide);
        setStatus("발급 안내문을 클립보드에 복사했습니다 — " + role + " (메일/메신저로 전달하세요).", false);
    }

    /**
     * Opens the generated account-issuance SQL in a new SQL editor tab. Nothing is executed here so that the user can
     * watch session state and error messages in their own SQL editor.
     */
    private void openCreateSqlInEditor() {
        String role = roleName();
        if (role.isEmpty() || employeeId().isEmpty()) {
            MessageDialog.openWarning(root.getShell(), "계정 발급 SQL", "소속 접두어와 사번을 입력해 주세요.");
            return;
        }
        if (passwordText.getText().isEmpty()) {
            MessageDialog.openWarning(root.getShell(), "계정 발급 SQL", "초기 비밀번호를 입력하거나 [로컬 설정 불러오기]로 불러와 주세요.");
            return;
        }
        PgDbaTarget target = requireTarget();
        String sql = buildCreateSql();
        PgDbaOps.openSqlConsole(target, "계정 발급 — " + role, sql);
        setStatus("계정 발급 SQL을 SQL 에디터로 열었습니다 — 자동 실행하지 않았습니다. 내용을 확인한 뒤 직접 실행하세요.", false);
    }

    @Nullable
    private AccountRow selectedAccount() {
        if (accountTable == null || accountTable.isDisposed()) {
            return null;
        }
        int index = accountTable.getSelectionIndex();
        if (index < 0) {
            return null;
        }
        TableItem item = accountTable.getItem(index);
        return item.getData() instanceof AccountRow row ? row : null;
    }

    private void updateActionButtons() {
        boolean selected = selectedAccount() != null;
        if (extendButton != null && !extendButton.isDisposed()) {
            extendButton.setEnabled(selected);
            traceButton.setEnabled(selected);
            revokeButton.setEnabled(selected);
        }
    }

    private void extendSelected() {
        AccountRow row = selectedAccount();
        if (row == null) {
            return;
        }
        PgDbaTarget target = requireTarget();
        int defaultDays = config == null ? 90 : config.defaultValidDays;
        InputDialog dialog = new InputDialog(root.getShell(), "만료일 연장 — " + row.rolname,
            "지금부터 며칠 뒤까지 유효하게 할까요? (VALID UNTIL)", String.valueOf(defaultDays), null);
        if (dialog.open() != Window.OK) {
            return;
        }
        int days;
        try {
            days = Integer.parseInt(dialog.getValue().trim());
        } catch (NumberFormatException e) {
            MessageDialog.openWarning(root.getShell(), "만료일 연장", "숫자를 입력해 주세요.");
            return;
        }
        if (days < 1 || days > 3650) {
            MessageDialog.openWarning(root.getShell(), "만료일 연장", "1 ~ 3650 사이의 일수를 입력해 주세요.");
            return;
        }
        String sql = "DO $$\nBEGIN\n    EXECUTE format('ALTER ROLE %I VALID UNTIL %L', "
            + PgDbaSql.quoteLiteral(row.rolname) + ", now() + interval '" + days + " days');\nEND\n$$;\n";
        boolean done = PgDbaOps.confirmAndExecute(root.getShell(), target, "만료일 연장 — " + row.rolname,
            "DDL 변경 — ALTER ROLE ... VALID UNTIL (만료일 연장)", sql,
            "VALID UNTIL은 비밀번호 인증에만 적용됩니다. 이미 맺힌 세션은 유지될 수 있습니다.", 30);
        if (done) {
            reload(true);
        }
    }

    @NotNull
    private static String roleOidExpr(@NotNull String rolname) {
        return "(SELECT oid FROM pg_catalog.pg_roles WHERE rolname = " + PgDbaSql.quoteLiteral(rolname) + ")";
    }

    @NotNull
    private String buildGrantTraceReport(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaTarget target, @NotNull String rolname) {
        StringBuilder report = new StringBuilder();
        report.append("■ 역할: ").append(rolname).append("\n");
        report.append("■ DB: ").append(target.database.getName()).append("\n\n");
        String oidExpr = roleOidExpr(rolname);

        appendSection(report, monitor, target, "1) pg_shdepend 요약 (클러스터 전체 — 소유/ACL/RLS/init 권한)",
            "SELECT coalesce(d.datname, '(shared / cluster-wide)') AS database, s.deptype,\n"
                + "       CASE s.deptype WHEN 'o' THEN 'owner' WHEN 'a' THEN 'ACL privilege' WHEN 'r' THEN 'RLS policy target'\n"
                + "                      WHEN 'i' THEN 'init privilege' ELSE s.deptype::text END AS dependency,\n"
                + "       count(*) AS cnt\n"
                + "FROM pg_catalog.pg_shdepend s LEFT JOIN pg_catalog.pg_database d ON d.oid = s.dbid\n"
                + "WHERE s.refclassid = 'pg_catalog.pg_authid'::regclass AND s.refobjid = " + oidExpr + "\n"
                + "GROUP BY 1, 2 ORDER BY 1, 2");

        appendSection(report, monitor, target, "2) 현재 DB 객체 의존성 상세 (pg_describe_object — 다른 DB는 건수만 표시)",
            "SELECT s.deptype, s.classid::regclass::text AS catalog, s.objsubid,\n"
                + "       pg_catalog.pg_describe_object(s.classid, s.objid, s.objsubid) AS object_desc\n"
                + "FROM pg_catalog.pg_shdepend s\n"
                + "WHERE s.dbid = (SELECT oid FROM pg_catalog.pg_database WHERE datname = current_database())\n"
                + "  AND s.refclassid = 'pg_catalog.pg_authid'::regclass AND s.refobjid = " + oidExpr + "\n"
                + "ORDER BY s.deptype, catalog, object_desc LIMIT 300");

        appendSection(report, monitor, target, "3) 기본 권한 (pg_default_acl — ALTER DEFAULT PRIVILEGES)",
            "SELECT d.defaclrole::regrole::text AS owner,\n"
                + "       CASE WHEN d.defaclnamespace = 0 THEN '(all schemas)' ELSE d.defaclnamespace::regnamespace::text END AS schema,\n"
                + "       d.defaclobjtype, CASE WHEN a.grantee = 0 THEN 'PUBLIC' ELSE a.grantee::regrole::text END AS grantee,\n"
                + "       a.privilege_type\n"
                + "FROM pg_catalog.pg_default_acl d CROSS JOIN LATERAL aclexplode(d.defaclacl) AS a\n"
                + "WHERE d.defaclrole = " + oidExpr + " OR a.grantee = " + oidExpr + "\n"
                + "ORDER BY 1, 2, 3 LIMIT 200");

        appendSection(report, monitor, target, "4) 멤버십 (member_of / granted_to)",
            "SELECT 'member_of' AS kind, g.rolname AS related\n"
                + "FROM pg_catalog.pg_auth_members m JOIN pg_catalog.pg_roles g ON g.oid = m.roleid WHERE m.member = " + oidExpr + "\n"
                + "UNION ALL\n"
                + "SELECT 'granted_to', g.rolname\n"
                + "FROM pg_catalog.pg_auth_members m JOIN pg_catalog.pg_roles g ON g.oid = m.member WHERE m.roleid = " + oidExpr + "\n"
                + "ORDER BY 1, 2");

        appendSection(report, monitor, target, "5) 역할/DB 단위 GUC 설정 (pg_db_role_setting)",
            "SELECT coalesce(d.datname, '(all dbs)') AS database, coalesce(r.rolname, '(all roles)') AS role, s.setconfig::text AS setconfig\n"
                + "FROM pg_catalog.pg_db_role_setting s LEFT JOIN pg_catalog.pg_database d ON d.oid = s.setdatabase\n"
                + "LEFT JOIN pg_catalog.pg_roles r ON r.oid = s.setrole\n"
                + "WHERE s.setrole = " + oidExpr + " OR s.setrole = 0\n"
                + "ORDER BY 1, 2");
        return report.toString();
    }

    private void appendSection(
        @NotNull StringBuilder report,
        @NotNull DBRProgressMonitor monitor,
        @NotNull PgDbaTarget target,
        @NotNull String title,
        @NotNull String sql
    ) {
        report.append("── ").append(title).append(" ──\n");
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "GRANT 역추적")) {
            PgDbaQueryService.Table table = session.query(sql, PgDbaConstants.DEFAULT_QUERY_TIMEOUT_MS);
            if (table.rowCount() == 0) {
                report.append("(0건)\n\n");
                return;
            }
            report.append(String.join(" | ", table.getColumns())).append("\n");
            for (int r = 0; r < table.rowCount(); r++) {
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < table.columnCount(); c++) {
                    Object value = table.get(r, c);
                    cells.add(value == null ? "NULL" : String.valueOf(value));
                }
                report.append(String.join(" | ", cells)).append("\n");
            }
            report.append("\n");
        } catch (Exception e) {
            report.append("(조회 실패: ").append(e.getMessage()).append(")\n\n");
        }
    }

    private void showGrantTrace() {
        final AccountRow row = selectedAccount();
        if (row == null) {
            return;
        }
        final PgDbaTarget target = requireTarget();
        try {
            final String report = UIUtils.runWithDialog(monitor -> buildGrantTraceReport(monitor, target, row.rolname));
            new PgDbaDialogs.TextDialog(root.getShell(), "GRANT 역추적 — " + row.rolname,
                "이 역할에 부여된 권한·소유·기본 권한·멤버십을 역추적한 결과입니다 (읽기 전용).",
                report, true).open();
        } catch (Exception e) {
            MessageDialog.openError(root.getShell(), "GRANT 역추적", String.valueOf(e.getMessage()));
        }
    }

    private void revokeSelected() {
        final AccountRow row = selectedAccount();
        if (row == null) {
            return;
        }
        final PgDbaTarget target = requireTarget();
        final String report;
        try {
            report = UIUtils.runWithDialog(monitor -> buildGrantTraceReport(monitor, target, row.rolname));
        } catch (Exception e) {
            MessageDialog.openError(root.getShell(), "계정 회수", String.valueOf(e.getMessage()));
            return;
        }

        String defaultOwner = editor.getServerInfo() == null || editor.getServerInfo().userName.isEmpty()
            ? "postgres" : editor.getServerInfo().userName;
        InputDialog ownerDialog = new InputDialog(root.getShell(), "계정 회수 — " + row.rolname,
            "영향도 요약\n\n" + PgDbaSql.truncate(report, 3000)
                + "\n\nREASSIGN OWNED BY 의 대상(새 소유자) 역할 이름을 입력하세요. (각 DB에서 먼저 실행해야 합니다)",
            defaultOwner, null);
        if (ownerDialog.open() != Window.OK) {
            return;
        }
        String newOwner = ownerDialog.getValue().trim();
        if (newOwner.isEmpty() || newOwner.equals(row.rolname)) {
            MessageDialog.openWarning(root.getShell(), "계정 회수", "새 소유자 역할 이름이 올바르지 않습니다.");
            return;
        }
        String sql = "-- 계정 회수 (현재 DB: " + target.database.getName() + ")\n"
            + "-- 다른 DB에도 소유/권한이 있으면 그 DB들에서 REASSIGN OWNED → DROP OWNED 를 먼저 실행한 뒤 마지막에 DROP ROLE 을 실행하세요.\n"
            + "-- CASCADE는 사용하지 않습니다.\n"
            + "REASSIGN OWNED BY " + PgDbaSql.quoteIdent(row.rolname) + " TO " + PgDbaSql.quoteIdent(newOwner) + ";\n"
            + "DROP OWNED BY " + PgDbaSql.quoteIdent(row.rolname) + ";\n"
            + "DROP ROLE " + PgDbaSql.quoteIdent(row.rolname) + ";\n";
        String warning = "DROP OWNED BY 는 이 롤이 소유한 객체를 삭제하고 권한을 회수합니다. 되돌릴 수 없습니다. "
            + (row.activeSessions > 0 ? "현재 활성 세션 " + row.activeSessions + "개 — 먼저 종료하세요. " : "")
            + "위 영향도 요약(GRANT 역추적)을 확인했는지 다시 확인하세요.";
        boolean done = PgDbaOps.confirmAndExecute(root.getShell(), target, "계정 회수 — " + row.rolname,
            "DDL 변경 — REASSIGN OWNED → DROP OWNED → DROP ROLE (되돌릴 수 없음)", sql, warning, 120);
        if (done) {
            reload(true);
        }
    }

    // ------------------------------------------------------------------ load

    @Override
    protected void loadData(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaServerInfo info, @NotNull PgDbaLocalStore.IssuerConfig cfg)
        throws Exception
    {
        PgDbaTarget target = requireTarget();
        List<GroupRole> roles = new ArrayList<>();
        List<AccountRow> accounts = new ArrayList<>();
        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "계정 감사")) {
            PgDbaQueryService.Table roleTable = session.query(
                "SELECT r.rolname, coalesce(shobj_description(r.oid, 'pg_authid'), '') AS comment\n"
                    + "FROM pg_catalog.pg_roles r\n"
                    + "WHERE NOT r.rolcanlogin\n"
                    + "  AND r.rolname NOT LIKE 'pg\\_%' AND r.rolname NOT LIKE 'rds\\_%'\n"
                    + "  AND r.rolname <> 'rdsadmin'\n"
                    + "ORDER BY (CASE WHEN r.rolname ~ '(readonly|readwrite|_ro$|_rw$|_read$|_write$)' THEN 0 ELSE 1 END), r.rolname",
                editor.getQueryTimeoutMs());
            for (int r = 0; r < roleTable.rowCount(); r++) {
                roles.add(new GroupRole(roleTable.getString(r, "rolname"), roleTable.getString(r, "comment")));
            }
            accounts.addAll(loadAccounts(session, includeReserved, editor.getQueryTimeoutMs()));
        }
        loadedRoles = roles;
        loadedAccounts = accounts;
    }

    @NotNull
    private List<AccountRow> loadAccounts(@NotNull PgDbaQueryService.DbSession session, boolean includeReserved, int timeoutMs) throws Exception {
        String sql = "SELECT r.rolname, r.rolsuper,\n"
            + "       CASE WHEN r.rolvaliduntil IS NULL OR r.rolvaliduntil = 'infinity'::timestamptz THEN 'never'\n"
            + "            WHEN r.rolvaliduntil < now() THEN 'expired'\n"
            + "            WHEN r.rolvaliduntil < now() + interval '30 days' THEN 'expiring'\n"
            + "            ELSE 'valid' END AS valid_state,\n"
            + "       CASE WHEN r.rolvaliduntil IS NULL OR r.rolvaliduntil = 'infinity'::timestamptz THEN '무기한'\n"
            + "            ELSE to_char(r.rolvaliduntil, 'YYYY-MM-DD HH24:MI') END AS valid_until,\n"
            + "       CASE WHEN r.rolvaliduntil IS NOT NULL AND r.rolvaliduntil <> 'infinity'::timestamptz\n"
            + "            THEN ceil(extract(epoch FROM (r.rolvaliduntil - now())) / 86400)::bigint END AS remaining_days,\n"
            + "       (SELECT count(*) FROM pg_catalog.pg_stat_activity a WHERE a.usename = r.rolname) AS active_sessions,\n"
            + "       (SELECT string_agg(g.rolname, ', ' ORDER BY g.rolname)\n"
            + "          FROM pg_catalog.pg_auth_members m JOIN pg_catalog.pg_roles g ON g.oid = m.roleid\n"
            + "         WHERE m.member = r.oid) AS member_of,\n"
            + "       coalesce(shobj_description(r.oid, 'pg_authid'), '') AS comment\n"
            + "FROM pg_catalog.pg_roles r\n"
            + "WHERE r.rolcanlogin\n"
            + (includeReserved ? "" : "  AND r.rolname <> 'rdsadmin' AND r.rolname NOT LIKE 'pg\\_%' AND r.rolname NOT LIKE 'rds\\_%'\n")
            + "ORDER BY (CASE WHEN r.rolvaliduntil IS NULL THEN 1 ELSE 0 END), r.rolvaliduntil NULLS LAST, r.rolname";
        PgDbaQueryService.Table table = session.query(sql, timeoutMs);
        List<AccountRow> result = new ArrayList<>();
        for (int r = 0; r < table.rowCount(); r++) {
            AccountRow row = new AccountRow();
            row.rolname = table.getString(r, "rolname");
            row.superuser = table.getBoolean(r, "rolsuper");
            row.validState = table.getString(r, "valid_state");
            row.validUntil = table.getString(r, "valid_until");
            Object remaining = table.get(r, "remaining_days");
            row.remainingDays = remaining == null ? 0 : PgDbaSql.parseLong(remaining, 0);
            row.activeSessions = table.getLong(r, "active_sessions");
            String memberOf = table.getStringOrNull(r, "member_of");
            row.memberOf = memberOf == null ? "" : memberOf;
            row.comment = table.getString(r, "comment");
            result.add(row);
        }
        return result;
    }

    @Override
    protected void applyData() {
        if (loadedRoles != null) {
            groupRoles.clear();
            groupRoles.addAll(loadedRoles);
        }
        // Drop checked names of roles that no longer exist, but never touch the rest (filtering works on the set).
        Set<String> availableRoleNames = new LinkedHashSet<>();
        for (GroupRole role : groupRoles) {
            availableRoleNames.add(role.name);
        }
        checkedRoleNames.retainAll(availableRoleNames);
        if (!formInitialized) {
            applyConfigToForm(true);
            formInitialized = true;
        } else {
            applyConfigToForm(false);
        }
        populateRoleTable();
        applyAccountFilter();
        updateActionButtons();
        setStatus("계정 " + loadedAccounts.size() + "개 · NOLOGIN 권한 롤 " + loadedRoles.size() + "개 · 갱신 " + PgDbaSql.nowText(), false);
    }

    private void populateRoleTable() {
        if (roleSetTable == null || roleSetTable.isDisposed()) {
            return;
        }
        roleSetTable.removeAll();
        String filter = roleSetFilterText == null || roleSetFilterText.isDisposed()
            ? "" : roleSetFilterText.getText().trim().toLowerCase(Locale.ROOT);
        for (GroupRole role : groupRoles) {
            if (!filter.isEmpty()) {
                String haystack = (role.name + " " + (role.comment == null ? "" : role.comment)).toLowerCase(Locale.ROOT);
                if (!haystack.contains(filter)) {
                    continue;
                }
            }
            TableItem item = new TableItem(roleSetTable, SWT.NONE);
            item.setText(0, role.name);
            item.setText(1, role.comment);
            item.setData(role.name);
            item.setChecked(checkedRoleNames.contains(role.name));
        }
        updateSqlPreview();
    }

    private void applyAccountFilter() {
        if (accountTable == null || accountTable.isDisposed()) {
            return;
        }
        String filter = filterText == null ? "" : filterText.getText().trim().toLowerCase(Locale.ROOT);
        accountTable.removeAll();
        int shown = 0;
        for (AccountRow row : loadedAccounts) {
            if (!filter.isEmpty()) {
                String haystack = (row.rolname + " " + row.comment + " " + row.memberOf).toLowerCase(Locale.ROOT);
                if (!haystack.contains(filter)) {
                    continue;
                }
            }
            TableItem item = new TableItem(accountTable, SWT.NONE);
            item.setText(0, row.rolname + (row.superuser ? " (superuser)" : ""));
            item.setText(1, PgDbaSql.roleStateLabel(row.validState));
            item.setText(2, row.validUntil);
            item.setText(3, row.remainingDays == 0 && "never".equals(row.validState) ? "-" : String.valueOf(row.remainingDays));
            item.setText(4, row.memberOf);
            item.setText(5, String.valueOf(row.activeSessions));
            item.setText(6, PgDbaSql.truncate(PgDbaSql.oneLine(row.comment), 160));
            item.setData(row);
            shown++;
        }
        if (shown > 0 && accountTable.getSelectionIndex() < 0) {
            accountTable.select(0);
        }
    }
}
