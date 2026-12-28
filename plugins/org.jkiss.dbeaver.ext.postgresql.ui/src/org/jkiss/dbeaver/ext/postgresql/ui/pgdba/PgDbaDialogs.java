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
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.dialogs.BaseDialog;

import java.io.IOException;
import java.util.Arrays;

/**
 * Small reusable dialogs of the PG DBA tools.
 */
public final class PgDbaDialogs {

    private static final Log log = Log.getLog(PgDbaDialogs.class);

    private PgDbaDialogs() {
    }

    /**
     * Read-only text preview dialog with a copy button.
     */
    public static class TextDialog extends BaseDialog {
        private final String text;
        private final String hint;
        private final boolean monospace;
        private Text textControl;
        private Button copyButton;

        public TextDialog(@Nullable Shell parentShell, @NotNull String title, @Nullable String hint, @NotNull String text, boolean monospace) {
            super(parentShell, title, null);
            this.text = text;
            this.hint = hint;
            this.monospace = monospace;
        }

        @Override
        protected Point getInitialSize() {
            Point size = super.getInitialSize();
            return new Point(Math.max(size.x, 900), Math.max(size.y, 620));
        }

        @Override
        protected void createButtonsForButtonBar(@NotNull Composite parent) {
            createButton(parent, IDialogConstants.CLOSE_ID, IDialogConstants.CLOSE_LABEL, false);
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
            GridData data = new GridData(GridData.FILL_BOTH);
            data.widthHint = 820;
            data.heightHint = 480;
            area.setLayoutData(data);

            Composite top = new Composite(area, SWT.NONE);
            top.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
            GridLayout topLayout = new GridLayout(2, false);
            topLayout.marginHeight = 0;
            topLayout.marginWidth = 0;
            top.setLayout(topLayout);
            if (hint != null && !hint.isEmpty()) {
                Label hintLabel = new Label(top, SWT.WRAP);
                GridData hintData = new GridData(GridData.FILL_HORIZONTAL);
                hintData.widthHint = 640;
                hintLabel.setLayoutData(hintData);
                hintLabel.setText(hint);
            } else {
                new Label(top, SWT.NONE).setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
            }
            copyButton = new Button(top, SWT.PUSH);
            copyButton.setText("복사");
            copyButton.addListener(SWT.Selection, e -> copyToClipboard());

            textControl = new Text(area, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
            textControl.setLayoutData(new GridData(GridData.FILL_BOTH));
            textControl.setText(text);
            if (monospace) {
                UIUtils.applyMonospaceFont(textControl);
            }
            return area;
        }

        private void copyToClipboard() {
            UIUtils.setClipboardContents(getShell().getDisplay(), TextTransfer.getInstance(), text);
            if (copyButton != null && !copyButton.isDisposed()) {
                copyButton.setText("복사됨");
                copyButton.setEnabled(false);
            }
        }
    }

    public static void showText(@Nullable Shell shell, @NotNull String title, @Nullable String hint, @NotNull String text) {
        new TextDialog(shell, title, hint, text, true).open();
    }

    public static void copyText(@Nullable Shell shell, @NotNull String text) {
        UIUtils.setClipboardContents(shell == null ? UIUtils.getDisplay() : shell.getDisplay(), TextTransfer.getInstance(), text);
    }

    // ------------------------------------------------------------------
    // Shared form helpers
    // ------------------------------------------------------------------

    private static void addSectionLabel(@NotNull Composite parent, @NotNull String text) {
        Label label = new Label(parent, SWT.NONE);
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1);
        label.setLayoutData(data);
        label.setText(text);
    }

    private static Text addTextField(Composite form, String label, @Nullable String value, int width, int span) {
        Label l = new Label(form, SWT.NONE);
        l.setText(label);
        l.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 1, 1));
        Text text = new Text(form, SWT.SINGLE | SWT.BORDER);
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false, span == 3 ? 3 : 1, 1);
        data.widthHint = width * 8;
        text.setLayoutData(data);
        text.setText(value == null ? "" : value);
        if (span == 1) {
            new Label(form, SWT.NONE);
            new Label(form, SWT.NONE);
        }
        return text;
    }

    private static Spinner addSpinner(Composite form, String label, int value, int min, int max) {
        Label l = new Label(form, SWT.NONE);
        l.setText(label);
        l.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 1, 1));
        Spinner spinner = new Spinner(form, SWT.BORDER);
        spinner.setMinimum(min);
        spinner.setMaximum(max);
        spinner.setSelection(Math.max(min, Math.min(max, value)));
        GridData data = new GridData(SWT.LEFT, SWT.CENTER, false, false, 3, 1);
        spinner.setLayoutData(data);
        return spinner;
    }

    // ------------------------------------------------------------------
    // Dashboard-wide settings dialog (header button: 대시보드 동작 설정...)
    // ------------------------------------------------------------------

    /**
     * Dashboard-wide settings kept in local account-issuer-config.json: default execution mode, auto refresh period,
     * query timeout and snapshot thresholds. Account issuance template fields live in
     * {@link AccountTemplateSettingsDialog}.
     */
    public static class DashboardSettingsDialog extends BaseDialog {
        private final PgDbaLocalStore.IssuerConfig config;
        private boolean saved;

        private Spinner queryTimeoutSpinner;
        private Spinner minObserveSpinner;
        private Spinner retentionSpinner;
        private Combo executionModeCombo;
        private Spinner autoRefreshSpinner;
        private Button autoCaptureCheck;

        public DashboardSettingsDialog(@Nullable Shell parentShell, @NotNull PgDbaLocalStore.IssuerConfig config) {
            super(parentShell, "PG DBA 대시보드 동작 설정 (로컬 JSON)", null);
            this.config = config;
        }

        public boolean isSaved() {
            return saved;
        }

        @Override
        protected Point getInitialSize() {
            Point size = super.getInitialSize();
            return new Point(Math.max(size.x, 760), Math.max(size.y, 520));
        }

        @Override
        protected void createButtonsForButtonBar(@NotNull Composite parent) {
            createButton(parent, IDialogConstants.OK_ID, "저장", true);
            createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
        }

        @Override
        protected void okPressed() {
            config.snapshotMinObserveDays = minObserveSpinner.getSelection();
            config.snapshotRetentionDays = retentionSpinner.getSelection();
            config.autoCaptureDaily = autoCaptureCheck.getSelection();
            config.autoRefreshSeconds = autoRefreshSpinner.getSelection();
            config.queryTimeoutMs = queryTimeoutSpinner.getSelection();
            String mode = executionModeCombo.getText();
            config.executionMode = mode.startsWith("자동") ? PgDbaConstants.MODE_AUTO
                : mode.startsWith("프로덕션") ? PgDbaConstants.MODE_PRODUCTION : PgDbaConstants.MODE_MANUAL;
            try {
                PgDbaLocalStore.saveConfig(config);
                saved = true;
            } catch (IOException e) {
                log.error("Can't save PG DBA config", e);
                MessageDialog.openError(getShell(), "PG DBA 설정", "로컬 설정 파일을 저장하지 못했습니다.\n" + e.getMessage());
                return;
            }
            super.okPressed();
        }

        @Override
        @NotNull
        protected Composite createDialogArea(@NotNull Composite parent) {
            Composite area = super.createDialogArea(parent);
            GridData data = new GridData(GridData.FILL_BOTH);
            data.widthHint = 700;
            data.heightHint = 420;
            area.setLayoutData(data);

            Label info = new Label(area, SWT.WRAP);
            GridData infoData = new GridData(GridData.FILL_HORIZONTAL);
            infoData.widthHint = 660;
            info.setLayoutData(infoData);
            info.setText("저장 위치: " + PgDbaLocalStore.configFile()
                + "\n대시보드 전반(실행 모드·자동 갱신·조회 타임아웃·스냅샷 임계치) 설정입니다. 계정 발급 양식과 안내문 템플릿은"
                + " 계정 탭의 [계정 양식·안내문 설정...]에서 따로 바꿉니다. 이 PC의 로컬 파일에만 저장됩니다.");

            Composite form = new Composite(area, SWT.NONE);
            form.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
            GridLayout layout = new GridLayout(4, false);
            layout.marginHeight = 0;
            layout.marginWidth = 0;
            form.setLayout(layout);

            addSectionLabel(form, "── 실행 · 갱신 ──");

            Label modeLabel = new Label(form, SWT.NONE);
            modeLabel.setText("실행 모드 기본값");
            executionModeCombo = new Combo(form, SWT.READ_ONLY | SWT.DROP_DOWN);
            executionModeCombo.setItems("수동 (버튼으로만 갱신)", "자동 (주기 갱신)", "프로덕션 (수동 · 짧은 timeout)");
            executionModeCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false, 3, 1));
            executionModeCombo.setToolTipText("프로덕션 모드에서는 조회 타임아웃이 5초 고정으로 짧아집니다.");
            if (PgDbaConstants.MODE_AUTO.equals(config.executionMode)) {
                executionModeCombo.select(1);
            } else if (PgDbaConstants.MODE_PRODUCTION.equals(config.executionMode)) {
                executionModeCombo.select(2);
            } else {
                executionModeCombo.select(0);
            }

            autoRefreshSpinner = addSpinner(form, "자동 갱신 주기(초)", config.autoRefreshSeconds <= 0 ? 15 : config.autoRefreshSeconds, 5, 3600);
            autoRefreshSpinner.setToolTipText("자동 모드에서만 동작합니다. 실행 중인 작업이 있으면 건너뜁니다.");

            queryTimeoutSpinner = addSpinner(form, "조회 타임아웃(ms)", config.queryTimeoutMs <= 0 ? PgDbaConstants.DEFAULT_QUERY_TIMEOUT_MS : config.queryTimeoutMs, 1000, 120000);
            queryTimeoutSpinner.setToolTipText("대시보드 탭 조회(SELECT)에 적용하는 statement_timeout(ms). 프로덕션 모드에서는 5000ms 고정입니다.");

            addSectionLabel(form, "── 스냅샷 감사 임계치 ──");

            minObserveSpinner = addSpinner(form, "스냅샷 최소 관측 기간(일)", config.snapshotMinObserveDays, 1, 365);
            minObserveSpinner.setToolTipText("이 기간보다 짧게 관측된 데이터는 미사용 판정을 보류합니다.");
            retentionSpinner = addSpinner(form, "스냅샷 보관 기간(일)", config.snapshotRetentionDays, 1, 3650);
            retentionSpinner.setToolTipText("보관 기간이 지난 로컬 JSON 스냅샷을 정리합니다.");

            autoCaptureCheck = new Button(form, SWT.CHECK);
            autoCaptureCheck.setText("자동 스냅샷 캡처 (1일 1회, 대시보드 연결 시 · 꺼 두면 수동 전용)");
            autoCaptureCheck.setSelection(config.autoCaptureDaily);
            autoCaptureCheck.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 4, 1));
            return area;
        }
    }

    // ------------------------------------------------------------------
    // Account template / guide dialog (Tab 1 button: 계정 양식·안내문 설정...)
    // ------------------------------------------------------------------

    /**
     * Account issuance template settings kept in local account-issuer-config.json: org prefixes, role/e-mail patterns,
     * default password/team, VALID UNTIL default days and the issuance guide template.
     */
    public static class AccountTemplateSettingsDialog extends BaseDialog {
        private final PgDbaLocalStore.IssuerConfig config;
        private boolean saved;

        private Text prefixesText;
        private Text rolePatternText;
        private Text emailPatternText;
        private Text emailDomainText;
        private Text defaultPasswordText;
        private Text defaultTeamText;
        private Text serviceNameText;
        private Text consoleUrlText;
        private Text commentTemplateText;
        private Spinner validDaysSpinner;
        private Text guideTemplateText;
        private Text sqlTemplateText;

        public AccountTemplateSettingsDialog(@Nullable Shell parentShell, @NotNull PgDbaLocalStore.IssuerConfig config) {
            super(parentShell, "PG DBA 계정 양식 · 안내문 설정 (로컬 JSON)", null);
            this.config = config;
        }

        public boolean isSaved() {
            return saved;
        }

        @Override
        protected Point getInitialSize() {
            Point size = super.getInitialSize();
            return new Point(Math.max(size.x, 920), Math.max(size.y, 880));
        }

        @Override
        protected void createButtonsForButtonBar(@NotNull Composite parent) {
            createButton(parent, IDialogConstants.OK_ID, "저장", true);
            createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
        }

        @Override
        protected void okPressed() {
            config.orgPrefixes = PgDbaLocalStore.sanitizeOrgPrefixes(Arrays.asList(prefixesText.getText().split(",")));
            config.rolePattern = rolePatternText.getText().trim();
            config.emailPattern = emailPatternText.getText().trim();
            config.emailDomain = emailDomainText.getText().trim();
            config.defaultPassword = defaultPasswordText.getText();
            config.defaultTeam = defaultTeamText.getText().trim();
            config.serviceName = serviceNameText.getText().trim();
            config.consoleUrl = consoleUrlText.getText().trim();
            config.defaultValidDays = validDaysSpinner.getSelection();
            config.commentTemplate = commentTemplateText.getText().trim();
            if (config.commentTemplate.isEmpty()) {
                config.commentTemplate = PgDbaLocalStore.DEFAULT_COMMENT_TEMPLATE;
            }
            config.sqlTemplate = sqlTemplateText.getText().strip();
            if (config.sqlTemplate.isEmpty()) {
                config.sqlTemplate = PgDbaLocalStore.DEFAULT_SQL_TEMPLATE;
            }
            config.guideTemplate = guideTemplateText.getText();
            try {
                PgDbaLocalStore.saveConfig(config);
                saved = true;
            } catch (IOException e) {
                log.error("Can't save PG DBA config", e);
                MessageDialog.openError(getShell(), "PG DBA 설정", "로컬 설정 파일을 저장하지 못했습니다.\n" + e.getMessage());
                return;
            }
            super.okPressed();
        }

        @Override
        @NotNull
        protected Composite createDialogArea(@NotNull Composite parent) {
            Composite area = super.createDialogArea(parent);
            GridData data = new GridData(GridData.FILL_BOTH);
            data.widthHint = 860;
            data.heightHint = 780;
            area.setLayoutData(data);

            Label info = new Label(area, SWT.WRAP);
            GridData infoData = new GridData(GridData.FILL_HORIZONTAL);
            infoData.widthHint = 820;
            info.setLayoutData(infoData);
            info.setText("저장 위치: " + PgDbaLocalStore.configFile()
                + "\n계정 발급(SQL 추출·안내문)에만 쓰이는 양식입니다. 소속 접두어·사내 도메인·초기 비밀번호·Comment 양식·SQL 템플릿·안내문 템플릿은 이 PC의 이 파일에만 저장됩니다 (플러그인 코드/리포지토리에 포함되지 않음).");

            Composite form = new Composite(area, SWT.NONE);
            form.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
            GridLayout layout = new GridLayout(4, false);
            layout.marginHeight = 0;
            layout.marginWidth = 0;
            form.setLayout(layout);

            addSectionLabel(form, "── 계정 식별 · 기본값 ──");

            prefixesText = addTextField(form, "소속 접두어 (쉼표 구분)", String.join(", ", config.orgPrefixes), 40, 3);
            prefixesText.setToolTipText("계정 발급 탭의 '소속 접두어' 콤보박스에 이 목록이 그대로 표시됩니다 (예: rf, win).");
            rolePatternText = addTextField(form, "계정 아이디 패턴", config.rolePattern, 20, 1);
            rolePatternText.setToolTipText("사용 가능: {prefix}, {id}");
            emailPatternText = addTextField(form, "이메일 패턴", config.emailPattern, 20, 1);
            emailPatternText.setToolTipText("사용 가능: {prefix}, {id}, {domain}");
            emailDomainText = addTextField(form, "이메일 도메인", config.emailDomain, 30, 1);
            defaultPasswordText = addTextField(form, "기본 초기 비밀번호", config.defaultPassword, 30, 1);
            defaultTeamText = addTextField(form, "기본 팀", config.defaultTeam, 30, 1);

            Label commentLabel = new Label(form, SWT.NONE);
            commentLabel.setText("Comment 양식");
            commentLabel.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 1, 1));
            commentTemplateText = new Text(form, SWT.SINGLE | SWT.BORDER);
            GridData commentData = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
            commentData.widthHint = 200;
            commentTemplateText.setLayoutData(commentData);
            commentTemplateText.setText(config.commentTemplate == null ? PgDbaLocalStore.DEFAULT_COMMENT_TEMPLATE : config.commentTemplate);
            commentTemplateText.setToolTipText("COMMENT ON ROLE 문구 양식 — 사용 가능: {prefix}, {id}, {team}, {name}, {email}. 기본값: " + PgDbaLocalStore.DEFAULT_COMMENT_TEMPLATE);
            Button commentResetButton = new Button(form, SWT.PUSH);
            commentResetButton.setText("기본값 복원");
            commentResetButton.setToolTipText("Comment 양식을 기본값(" + PgDbaLocalStore.DEFAULT_COMMENT_TEMPLATE + ")으로 되돌립니다.");
            commentResetButton.addListener(SWT.Selection, e -> commentTemplateText.setText(PgDbaLocalStore.DEFAULT_COMMENT_TEMPLATE));

            serviceNameText = addTextField(form, "서비스 이름 (안내문 {service})", config.serviceName, 30, 1);
            consoleUrlText = addTextField(form, "콘솔/접속 URL (안내문 참고용)", config.consoleUrl, 40, 3);

            validDaysSpinner = addSpinner(form, "VALID UNTIL 기본 일수", config.defaultValidDays, 1, 3650);

            Label guideLabel = new Label(area, SWT.NONE);
            guideLabel.setText("발급 안내문 템플릿 — 사용 가능한 치환자: {id}, {email}, {password}, {valid_days}, {team}, {name}, {service}, {console_url}");
            guideTemplateText = new Text(area, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
            GridData guideData = new GridData(GridData.FILL_HORIZONTAL);
            guideData.heightHint = 130;
            guideTemplateText.setLayoutData(guideData);
            guideTemplateText.setText(config.guideTemplate);

            Composite sqlHeader = new Composite(area, SWT.NONE);
            sqlHeader.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
            GridLayout sqlHeaderLayout = new GridLayout(2, false);
            sqlHeaderLayout.marginWidth = 0;
            sqlHeaderLayout.marginHeight = 0;
            sqlHeader.setLayout(sqlHeaderLayout);

            Label sqlLabel = new Label(sqlHeader, SWT.WRAP);
            GridData sqlLabelData = new GridData(GridData.FILL_HORIZONTAL);
            sqlLabelData.widthHint = 600;
            sqlLabel.setLayoutData(sqlLabelData);
            sqlLabel.setText("계정 발급 SQL 템플릿 — 사용 가능한 치환자: {role}(따옴표 처리된 아이디), {roleLiteral}(문자열 리터럴), "
                + "{password}·{comment}(문자열 리터럴), {validDays}(일수), {grantBlock}(GRANT 문 블록), {db}(대상 DB 이름)");

            Button sqlResetButton = new Button(sqlHeader, SWT.PUSH);
            sqlResetButton.setText("기본값 복원");
            sqlResetButton.setToolTipText("계정 발급 SQL 템플릿을 기본값으로 되돌립니다.");
            sqlResetButton.addListener(SWT.Selection, e -> sqlTemplateText.setText(PgDbaLocalStore.DEFAULT_SQL_TEMPLATE));

            sqlTemplateText = new Text(area, SWT.MULTI | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
            GridData sqlData = new GridData(GridData.FILL_HORIZONTAL);
            sqlData.widthHint = 760;
            sqlData.heightHint = 180;
            sqlTemplateText.setLayoutData(sqlData);
            UIUtils.applyMonospaceFont(sqlTemplateText);
            sqlTemplateText.setText(config.sqlTemplate == null ? PgDbaLocalStore.DEFAULT_SQL_TEMPLATE : config.sqlTemplate);
            sqlTemplateText.setToolTipText("계정 발급 SQL 전체 템플릿입니다. 미리보기·복사·SQL 에디터로 열기 전에 위 치환자가 실제 값(따옴표 처리 포함)으로 바뀝니다.");
            return area;
        }
    }
}
