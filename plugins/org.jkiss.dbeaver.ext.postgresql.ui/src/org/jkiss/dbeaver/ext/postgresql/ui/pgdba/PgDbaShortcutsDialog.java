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

import org.eclipse.core.commands.ParameterizedCommand;
import org.eclipse.jface.bindings.Binding;
import org.eclipse.jface.bindings.Scheme;
import org.eclipse.jface.bindings.TriggerSequence;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.keys.IBindingService;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ui.dialogs.BaseDialog;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;

/**
 * PG DBA 단축키 안내 다이얼로그.
 * <p>
 * PG DBA 메뉴/도구에 연결된 커맨드의 현재 단축키를 Eclipse {@link IBindingService}에서 조회해
 * 커맨드 이름 · 단축키 · 짧은 설명 표로 보여 준다. 단축키가 비어 있는 커맨드는 "단축키 없음"으로
 * 구분해 표시하며, 여기서 새로운 단축키를 배정하지는 않는다.
 * 바인딩 서비스를 읽지 못하면 plugin.xml의 keyBinding 정의와 같은 값으로 대체해서 표시한다.
 */
public class PgDbaShortcutsDialog extends BaseDialog {

    private static final Log log = Log.getLog(PgDbaShortcutsDialog.class);

    private static final String L10N_BUNDLE = "OSGI-INF/l10n/bundle";
    private static final String DBEAVER_DEFAULT_SCHEME = "org.jkiss.dbeaver.defaultKeyScheme";

    private static final String KEY_BUTTON = "pgdba.shortcuts.button";
    private static final String KEY_BUTTON_TOOLTIP = "pgdba.shortcuts.button.tooltip";
    private static final String KEY_DIALOG_TITLE = "pgdba.shortcuts.dialog.title";
    private static final String KEY_DIALOG_HEADER = "pgdba.shortcuts.dialog.header";
    private static final String KEY_DIALOG_HINT = "pgdba.shortcuts.dialog.hint";
    private static final String KEY_SOURCE_BINDINGS = "pgdba.shortcuts.dialog.source.bindings";
    private static final String KEY_SOURCE_FALLBACK = "pgdba.shortcuts.dialog.source.fallback";
    private static final String KEY_COL_NAME = "pgdba.shortcuts.column.name";
    private static final String KEY_COL_KEYS = "pgdba.shortcuts.column.keys";
    private static final String KEY_COL_DESC = "pgdba.shortcuts.column.desc";
    private static final String KEY_NONE = "pgdba.shortcuts.none";
    private static final String KEY_SUMMARY = "pgdba.shortcuts.summary";
    private static final String KEY_CLOSE = "pgdba.shortcuts.close";

    private static final String CMD_QUICK_SEARCH = "org.jkiss.dbeaver.ext.postgresql.ui.quickSearch";
    private static final String CMD_GO_TO_DEFINITION = "org.jkiss.dbeaver.ext.postgresql.ui.goToDefinition";
    private static final String CMD_SHOW_DEPENDENTS = "org.jkiss.dbeaver.ext.postgresql.ui.showDependents";
    private static final String CMD_FORCE_FULL_REFRESH = "org.jkiss.dbeaver.ext.postgresql.ui.forceFullRefresh";

    private final List<ResolvedRow> rows = new ArrayList<>();
    private boolean bindingLookupOk;

    private Table table;
    private Font boldFont;

    public PgDbaShortcutsDialog(@Nullable Shell parentShell) {
        super(parentShell, msg(KEY_DIALOG_TITLE, "PG DBA 단축키 안내"), null);
    }

    @NotNull
    public static String buttonLabel() {
        return msg(KEY_BUTTON, "? 단축키 안내");
    }

    @NotNull
    public static String buttonTooltip() {
        return msg(KEY_BUTTON_TOOLTIP, "PG DBA 관련 단축키와 단축키가 비어 있는 커맨드를 보여 줍니다");
    }

    @Override
    protected Point getInitialSize() {
        Point size = super.getInitialSize();
        return new Point(Math.max(size.x, 920), Math.max(size.y, 620));
    }

    @Override
    protected void createButtonsForButtonBar(@NotNull Composite parent) {
        createButton(parent, IDialogConstants.CLOSE_ID, msg(KEY_CLOSE, "닫기"), false);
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
    protected void configureShell(@NotNull Shell shell) {
        super.configureShell(shell);
        attachEscapeHandler(shell);
    }

    private void attachEscapeHandler(@NotNull final Control control) {
        control.addTraverseListener(e -> {
            if (e.detail == SWT.TRAVERSE_ESCAPE) {
                e.doit = false;
                final Shell shell = getShell();
                if (shell != null && !shell.isDisposed()) {
                    shell.getDisplay().asyncExec(() -> {
                        if (!shell.isDisposed()) {
                            close();
                        }
                    });
                }
            }
        });
    }

    @Override
    @NotNull
    protected Composite createDialogArea(@NotNull Composite parent) {
        Composite area = super.createDialogArea(parent);
        GridData areaData = new GridData(GridData.FILL_BOTH);
        areaData.widthHint = 880;
        areaData.heightHint = 560;
        area.setLayoutData(areaData);

        resolveRows();

        Label header = new Label(area, SWT.WRAP);
        GridData headerData = new GridData(GridData.FILL_HORIZONTAL);
        headerData.widthHint = 820;
        header.setLayoutData(headerData);
        header.setText(msg(KEY_DIALOG_HEADER,
            "PG DBA 메뉴와 도구에 등록된 단축키입니다. 현재 값은 Eclipse 키 바인딩 설정에서 읽어 표시합니다."));

        Label hint = new Label(area, SWT.WRAP);
        GridData hintData = new GridData(GridData.FILL_HORIZONTAL);
        hintData.widthHint = 820;
        hint.setLayoutData(hintData);
        hint.setText(msg(KEY_DIALOG_HINT,
            "단축키는 Window > Preferences > General > Keys 에서 바꿀 수 있습니다. '단축키 없음'으로 표시된 커맨드에는 새 단축키를 배정하지 않았습니다."));
        hint.setForeground(area.getDisplay().getSystemColor(SWT.COLOR_DARK_GRAY));

        table = new Table(area, SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL | SWT.FULL_SELECTION | SWT.SINGLE);
        GridData tableData = new GridData(GridData.FILL_BOTH);
        tableData.heightHint = 380;
        table.setLayoutData(tableData);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        attachEscapeHandler(table);

        TableColumn colName = new TableColumn(table, SWT.LEFT);
        colName.setText(msg(KEY_COL_NAME, "커맨드"));
        TableColumn colKeys = new TableColumn(table, SWT.LEFT);
        colKeys.setText(msg(KEY_COL_KEYS, "단축키"));
        TableColumn colDesc = new TableColumn(table, SWT.LEFT);
        colDesc.setText(msg(KEY_COL_DESC, "설명"));
        colName.setWidth(270);
        colKeys.setWidth(150);
        colDesc.setWidth(420);

        int withKeys = 0;
        int withoutKeys = 0;
        final String noneText = msg(KEY_NONE, "단축키 없음");
        final Display display = table.getDisplay();
        boldFont = createBoldFont(table);
        table.addListener(SWT.Dispose, e -> {
            if (boldFont != null && !boldFont.isDisposed()) {
                boldFont.dispose();
            }
            boldFont = null;
        });

        for (ResolvedRow row : rows) {
            TableItem item = new TableItem(table, SWT.NONE);
            item.setText(0, row.getName());
            item.setText(2, row.getDescription());
            if (row.keys.isEmpty()) {
                withoutKeys++;
                item.setText(1, noneText);
                item.setForeground(1, display.getSystemColor(SWT.COLOR_GRAY));
            } else {
                withKeys++;
                item.setText(1, String.join(", ", row.keys));
                item.setForeground(1, display.getSystemColor(SWT.COLOR_DARK_BLUE));
                if (boldFont != null && !boldFont.isDisposed()) {
                    item.setFont(1, boldFont);
                }
            }
        }

        Label summary = new Label(area, SWT.NONE);
        summary.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        summary.setText(String.format(msg(KEY_SUMMARY, "총 %d개 · 단축키 %d개 · 단축키 없음 %d개"),
            rows.size(), withKeys, withoutKeys));

        Label source = new Label(area, SWT.WRAP);
        GridData sourceData = new GridData(GridData.FILL_HORIZONTAL);
        sourceData.widthHint = 820;
        source.setLayoutData(sourceData);
        source.setForeground(area.getDisplay().getSystemColor(SWT.COLOR_DARK_GRAY));
        if (bindingLookupOk) {
            source.setText(String.format(msg(KEY_SOURCE_BINDINGS, "조회: 활성 키 바인딩 (플랫폼 %s)"), SWT.getPlatform()));
        } else {
            source.setText(msg(KEY_SOURCE_FALLBACK, "키 바인딩 서비스를 읽지 못해 plugin.xml 정의값으로 표시합니다."));
        }

        table.addListener(SWT.Resize, e -> {
            if (table.isDisposed()) {
                return;
            }
            int clientWidth = table.getClientArea().width;
            if (clientWidth <= 0) {
                return;
            }
            int nameWidth = 270;
            int keyWidth = 150;
            colName.setWidth(nameWidth);
            colKeys.setWidth(keyWidth);
            colDesc.setWidth(Math.max(260, clientWidth - nameWidth - keyWidth - 24));
        });

        return area;
    }

    @Nullable
    private static Font createBoldFont(@NotNull Table table) {
        try {
            Font base = table.getFont();
            if (base != null && !base.isDisposed()) {
                org.eclipse.swt.graphics.FontData[] data = base.getFontData();
                for (org.eclipse.swt.graphics.FontData fd : data) {
                    fd.setStyle(fd.getStyle() | SWT.BOLD);
                }
                return new Font(table.getDisplay(), data);
            }
        } catch (Throwable e) {
            log.debug("Cannot create bold font for shortcuts table", e);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Binding lookup
    // ------------------------------------------------------------------

    private void resolveRows() {
        rows.clear();
        List<ShortcutEntry> entries = buildEntries();
        IBindingService bindingService = findBindingService();
        int failures = 0;
        for (ShortcutEntry entry : entries) {
            List<String> keys = null;
            if (bindingService != null) {
                keys = queryKeys(bindingService, entry.commandId);
                if (keys == null) {
                    failures++;
                }
            } else {
                failures++;
            }
            if (keys == null) {
                keys = fallbackKeys(entry.commandId);
            }
            rows.add(new ResolvedRow(entry, keys));
        }
        bindingLookupOk = bindingService != null && failures == 0;
    }

    @Nullable
    private static IBindingService findBindingService() {
        try {
            IWorkbench workbench = PlatformUI.getWorkbench();
            if (workbench == null) {
                return null;
            }
            IBindingService service = workbench.getService(IBindingService.class);
            if (service == null) {
                service = workbench.getAdapter(IBindingService.class);
            }
            return service;
        } catch (Throwable e) {
            log.debug("Cannot access the workbench binding service", e);
            return null;
        }
    }

    /**
     * Reads the currently registered key sequences of a command from the Eclipse binding service.
     *
     * @return formatted key sequences (may be empty when the command has no binding),
     *         or {@code null} when the binding service could not be read.
     */
    @Nullable
    private static List<String> queryKeys(@NotNull IBindingService bindingService, @NotNull String commandId) {
        try {
            LinkedHashSet<String> keys = new LinkedHashSet<>();

            // 1. Active bindings for the current context stack (what actually works right now).
            try {
                TriggerSequence[] active = bindingService.getActiveBindingsFor(commandId);
                if (active != null) {
                    for (TriggerSequence sequence : active) {
                        addFormatted(keys, sequence);
                    }
                }
            } catch (Throwable e) {
                log.debug("Cannot read active bindings for " + commandId, e);
            }

            // 2. All bindings of the active (or DBeaver default) scheme for this platform.
            String activeSchemeId = null;
            try {
                Scheme activeScheme = bindingService.getActiveScheme();
                if (activeScheme != null) {
                    activeSchemeId = activeScheme.getId();
                }
            } catch (Throwable e) {
                log.debug("Cannot read the active key scheme", e);
            }
            String platform = SWT.getPlatform();
            String locale = Locale.getDefault().toString();

            Binding[] bindings = bindingService.getBindings();
            if (bindings != null) {
                List<String> userKeys = new ArrayList<>();
                List<String> systemKeys = new ArrayList<>();
                for (Binding binding : bindings) {
                    if (binding == null) {
                        continue;
                    }
                    ParameterizedCommand command = binding.getParameterizedCommand();
                    if (command == null || !commandId.equals(command.getId())) {
                        continue;
                    }
                    String schemeId = binding.getSchemeId();
                    if (activeSchemeId != null && !activeSchemeId.equals(schemeId) && !DBEAVER_DEFAULT_SCHEME.equals(schemeId)) {
                        continue;
                    }
                    String bindingPlatform = binding.getPlatform();
                    if (bindingPlatform != null && !bindingPlatform.isEmpty() && !platform.equals(bindingPlatform)) {
                        continue;
                    }
                    String bindingLocale = binding.getLocale();
                    if (bindingLocale != null && !bindingLocale.isEmpty() && !locale.equals(bindingLocale)) {
                        continue;
                    }
                    String formatted = formatSequence(binding.getTriggerSequence());
                    if (formatted == null) {
                        continue;
                    }
                    if (binding.getType() == Binding.USER) {
                        userKeys.add(formatted);
                    } else {
                        systemKeys.add(formatted);
                    }
                }
                keys.addAll(userKeys);
                keys.addAll(systemKeys);
            }
            return new ArrayList<>(keys);
        } catch (Throwable e) {
            log.debug("Cannot read key bindings for " + commandId, e);
            return null;
        }
    }

    private static void addFormatted(@NotNull LinkedHashSet<String> keys, @Nullable TriggerSequence sequence) {
        String formatted = formatSequence(sequence);
        if (formatted != null) {
            keys.add(formatted);
        }
    }

    @Nullable
    private static String formatSequence(@Nullable TriggerSequence sequence) {
        if (sequence == null) {
            return null;
        }
        try {
            String text = sequence.format();
            if (text == null) {
                return null;
            }
            text = text.trim();
            return text.isEmpty() ? null : text;
        } catch (Throwable e) {
            log.debug("Cannot format trigger sequence", e);
            return null;
        }
    }

    /**
     * Fallback values matching the keyBinding definitions in plugin.xml.
     */
    @NotNull
    private static List<String> fallbackKeys(@NotNull String commandId) {
        List<String> keys = new ArrayList<>();
        boolean mac = "cocoa".equals(SWT.getPlatform());
        if (PgDbaConstants.CMD_OPEN.equals(commandId)) {
            keys.add(mac ? "Command+Option+D" : "Ctrl+Alt+D");
        } else if (CMD_QUICK_SEARCH.equals(commandId)) {
            keys.add(mac ? "Command+P" : "Ctrl+P");
        } else if (CMD_GO_TO_DEFINITION.equals(commandId)) {
            keys.add("F12");
        } else if (CMD_SHOW_DEPENDENTS.equals(commandId)) {
            keys.add("Shift+F12");
        } else if (CMD_FORCE_FULL_REFRESH.equals(commandId)) {
            keys.add(mac ? "Command+Shift+F5" : "Ctrl+Shift+F5");
        }
        return keys;
    }

    @NotNull
    private static List<ShortcutEntry> buildEntries() {
        List<ShortcutEntry> entries = new ArrayList<>();
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_OPEN,
            "pgdba.shortcuts.item.open.name", "PG DBA 대시보드 열기",
            "pgdba.shortcuts.item.open.desc", "6탭 통합 대시보드 열기"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_OPEN_ACCOUNTS,
            "pgdba.shortcuts.item.accounts.name", "계정 발급 · 관리 탭",
            "pgdba.shortcuts.item.accounts.desc", "계정 발급·VALID UNTIL·GRANT 역추적 탭으로 바로 열기"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_OPEN_BLOAT,
            "pgdba.shortcuts.item.bloat.name", "Dead Tuple · Vacuum · 인덱스 검진 탭",
            "pgdba.shortcuts.item.bloat.desc", "Dead Tuple·autovacuum·XID wraparound·인덱스 건강검진 탭으로 바로 열기"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_OPEN_LOCKS,
            "pgdba.shortcuts.item.locks.name", "블로킹 락 트리 · Idle/좀비 세션 탭",
            "pgdba.shortcuts.item.locks.desc", "pg_blocking_pids 락 트리·idle in transaction 세션·조치 샘플 SQL 탭으로 바로 열기"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_OPEN_SQLSTATS,
            "pgdba.shortcuts.item.sqlstats.name", "Top SQL 탭",
            "pgdba.shortcuts.item.sqlstats.desc", "pg_stat_statements 상위 SQL 탭으로 바로 열기"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_OPEN_AUDIT,
            "pgdba.shortcuts.item.audit.name", "미사용 객체 스냅샷 감사 · 보안 Lint 탭",
            "pgdba.shortcuts.item.audit.desc", "스냅샷 이후 사용 변화 감사·용량 회수 리포트·보안 Lint 탭으로 바로 열기"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_OPEN_BUFFERCACHE,
            "pgdba.shortcuts.item.buffercache.name", "버퍼 캐시 · 워밍 (pg_buffercache) 탭",
            "pgdba.shortcuts.item.buffercache.desc", "캐시 히트율·pg_buffercache 점유·업그레이드 전 기록·pg_prewarm 워밍 탭으로 바로 열기"));

        entries.add(new ShortcutEntry(
            CMD_QUICK_SEARCH,
            "pgdba.shortcuts.item.quickSearch.name", "빠른 객체 검색",
            "pgdba.shortcuts.item.quickSearch.desc", "PostgreSQL 테이블·뷰·함수·프로시저를 이름으로 검색"));
        entries.add(new ShortcutEntry(
            CMD_GO_TO_DEFINITION,
            "pgdba.shortcuts.item.goToDefinition.name", "정의로 이동",
            "pgdba.shortcuts.item.goToDefinition.desc", "SQL 에디터 커서 위치의 테이블·뷰·함수 열기"));
        entries.add(new ShortcutEntry(
            CMD_SHOW_DEPENDENTS,
            "pgdba.shortcuts.item.showDependents.name", "참조하는 객체 보기",
            "pgdba.shortcuts.item.showDependents.desc", "Shift+F12 — pg_depend로 이 객체를 참조하는 뷰·함수·트리거 조회 (FK 관계 포함)"));
        entries.add(new ShortcutEntry(
            CMD_FORCE_FULL_REFRESH,
            "pgdba.shortcuts.item.forceFullRefresh.name", "DDL·GRANT 완전 새로고침",
            "pgdba.shortcuts.item.forceFullRefresh.desc", "선택 객체의 캐시된 메타데이터(DDL·GRANT 등)를 지우고 다시 읽기"));

        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_SAFE_DDL,
            "pgdba.shortcuts.item.safeDdl.name", "안전 DDL 실행 (Safe DDL Runner)",
            "pgdba.shortcuts.item.safeDdl.desc", "락·긴 트랜잭션 사전 점검과 타임아웃 래핑 후 DDL 실행"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_EXPLAIN_ANALYZER,
            "pgdba.shortcuts.item.explainAnalyzer.name", "EXPLAIN 병목 분석",
            "pgdba.shortcuts.item.explainAnalyzer.desc", "실행계획 self-time 순위·추정 오차·spill 분석과 조언 카드"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_SESSION_STATUS,
            "pgdba.shortcuts.item.sessionStatus.name", "세션 상태 바 표시 (Role / Timeout)",
            "pgdba.shortcuts.item.sessionStatus.desc", "SQL 에디터 상단의 세션 상태 바 켜기/끄기"));
        entries.add(new ShortcutEntry(
            PgDbaConstants.CMD_TREE_LIGHT,
            "pgdba.shortcuts.item.treeLight.name", "트리 경량화 ON/OFF",
            "pgdba.shortcuts.item.treeLight.desc", "대량 객체 트리 경량화 설정 5개를 한 번에 켜기/끄기 (JVM 메모리 변경 없음)"));
        return entries;
    }

    // ------------------------------------------------------------------
    // Localization helper (plugin.xml l10n bundle)
    // ------------------------------------------------------------------

    @NotNull
    static String msg(@NotNull String key, @NotNull String fallback) {
        try {
            ResourceBundle bundle = ResourceBundle.getBundle(
                L10N_BUNDLE, Locale.getDefault(), PgDbaShortcutsDialog.class.getClassLoader());
            if (bundle.containsKey(key)) {
                String value = bundle.getString(key);
                if (value != null && !value.trim().isEmpty()) {
                    return value;
                }
            }
        } catch (Throwable e) {
            log.debug("Cannot read localization bundle key " + key, e);
        }
        return fallback;
    }

    private static final class ShortcutEntry {
        final String commandId;
        final String nameKey;
        final String nameDefault;
        final String descKey;
        final String descDefault;

        ShortcutEntry(
            @NotNull String commandId,
            @NotNull String nameKey,
            @NotNull String nameDefault,
            @NotNull String descKey,
            @NotNull String descDefault
        ) {
            this.commandId = commandId;
            this.nameKey = nameKey;
            this.nameDefault = nameDefault;
            this.descKey = descKey;
            this.descDefault = descDefault;
        }
    }

    private static final class ResolvedRow {
        final ShortcutEntry entry;
        final List<String> keys;

        ResolvedRow(@NotNull ShortcutEntry entry, @NotNull List<String> keys) {
            this.entry = entry;
            this.keys = keys;
        }

        @NotNull
        String getName() {
            return msg(entry.nameKey, entry.nameDefault);
        }

        @NotNull
        String getDescription() {
            return msg(entry.descKey, entry.descDefault);
        }
    }
}
