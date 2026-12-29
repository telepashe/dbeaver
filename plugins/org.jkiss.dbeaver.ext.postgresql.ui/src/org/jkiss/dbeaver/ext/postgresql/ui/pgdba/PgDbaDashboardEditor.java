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

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.runtime.AbstractJob;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.ui.IRefreshablePart;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.editors.SinglePageDatabaseEditor;

import java.util.ArrayList;
import java.util.List;

/**
 * PG DBA 통합 대시보드 — 6탭 + 공통 헤더 (연결/역할 배지 · 연결 포화도 · 실행 모드 · 새로고침).
 * <p>
 * 조회 전용 대시보드입니다. 탭 데이터는 대시보드를 열 때 자동으로 조회하지 않고, 탭 상단의
 * [불러오기 / 새로고침] 버튼이나 헤더의 [새로고침 (F5)]를 눌렀을 때만 조회합니다.
 */
public class PgDbaDashboardEditor extends SinglePageDatabaseEditor<PgDbaDashboardEditorInput> {

    private static final Log log = Log.getLog(PgDbaDashboardEditor.class);

    /** Target selected by the opening handler (active SQL editor / navigator selection). */
    private static volatile PgDbaTarget preferredTarget;

    public static void setPreferredTarget(@Nullable PgDbaTarget target) {
        preferredTarget = target;
    }

    private Composite topComposite;
    private Combo dataSourceCombo;
    private Button refreshButton;
    private Button treeLightButton;
    private Combo modeCombo;
    private Label badgeLabel;
    private Label saturationLabel;
    private Label lastRefreshLabel;
    private Label warningLabel;
    private CTabFolder tabFolder;
    private final CTabItem[] tabItems = new CTabItem[PgDbaConstants.TAB_IDS.length];
    private final PgDbaAbstractTab[] tabs = new PgDbaAbstractTab[PgDbaConstants.TAB_IDS.length];

    private final List<DBPDataSourceContainer> dataSources = new ArrayList<>();
    private volatile PgDbaTarget target;
    private volatile PgDbaServerInfo serverInfo;
    private volatile PgDbaLocalStore.IssuerConfig config = new PgDbaLocalStore.IssuerConfig();
    /**
     * Selected index of {@link #modeCombo}, mirrored into a plain field so that background jobs can read the
     * execution mode without touching SWT widgets ({@code modeCombo.getSelectionIndex()} on a non-UI thread
     * throws {@code SWTException: Invalid thread access}). Updated only on the UI thread.
     */
    private volatile int executionModeIndex = 0;
    private boolean headerLoading;
    private volatile boolean disposed;
    private int refreshGeneration;
    private int autoToken;
    private volatile boolean refreshingSuppressed;
    private final Runnable treeLightStateListener = this::updateTreeLightButtonSafe;

    @Override
    public void createEditorControl(Composite parent) {
        config = PgDbaLocalStore.loadConfig();
        parent.setLayout(new FillLayout());

        topComposite = new Composite(parent, SWT.NONE);
        GridLayout topLayout = new GridLayout(1, false);
        topLayout.marginWidth = 6;
        topLayout.marginHeight = 6;
        topLayout.verticalSpacing = 4;
        topComposite.setLayout(topLayout);

        createHeader(topComposite);
        PgDbaTreeLight.addListener(treeLightStateListener);
        updateTreeLightButton();

        tabFolder = new CTabFolder(topComposite, SWT.TOP | SWT.FLAT | SWT.BORDER);
        tabFolder.setLayoutData(new GridData(GridData.FILL_BOTH));
        for (int i = 0; i < PgDbaConstants.TAB_IDS.length; i++) {
            CTabItem item = new CTabItem(tabFolder, SWT.NONE);
            item.setText(PgDbaConstants.TAB_TITLES[i]);
            tabItems[i] = item;
        }
        tabFolder.setSelection(0);
        tabFolder.addListener(SWT.Selection, e -> onTabSelected());

        loadDataSources();
        PgDbaTarget preferred = preferredTarget;
        preferredTarget = null;
        if (preferred != null && preferred.dataSource != null && preferred.dataSource.getContainer().isConnected()) {
            target = preferred;
        }
        selectTargetInCombo();
        updateModeComboFromConfig();
        ensureTab(tabFolder.getSelectionIndex());
        updateHeader();

        if (target == null) {
            setWarning("연결된 PostgreSQL 데이터소스가 없습니다. 헤더의 연결 목록에서 선택하거나 먼저 PostgreSQL 연결을 열어 주세요.");
            setLastRefresh("연결 없음");
            refreshButton.setEnabled(!dataSources.isEmpty());
        } else {
            // Initial probe only updates the header (connection/role/saturation); tab data is loaded on demand.
            doRefresh(false);
        }
    }

    private void createHeader(@NotNull Composite parent) {
        Composite header = new Composite(parent, SWT.NONE);
        header.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        layout.verticalSpacing = 3;
        header.setLayout(layout);

        Composite row1 = new Composite(header, SWT.NONE);
        row1.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout row1Layout = new GridLayout(9, false);
        row1Layout.marginWidth = 0;
        row1Layout.marginHeight = 0;
        row1.setLayout(row1Layout);

        new Label(row1, SWT.NONE).setText("PG 연결:");
        dataSourceCombo = new Combo(row1, SWT.READ_ONLY | SWT.DROP_DOWN);
        GridData dsData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        dsData.widthHint = 240;
        dataSourceCombo.setLayoutData(dsData);
        dataSourceCombo.addListener(SWT.Selection, e -> onDataSourceSelected());

        refreshButton = new Button(row1, SWT.PUSH);
        refreshButton.setText("새로고침 (F5)");
        refreshButton.setToolTipText("서버 정보와 현재 탭을 다시 읽습니다 (SELECT만 수행)");
        refreshButton.addListener(SWT.Selection, e -> doRefresh(true));

        Label modeLabel = new Label(row1, SWT.NONE);
        modeLabel.setText("실행 모드:");
        modeCombo = new Combo(row1, SWT.READ_ONLY | SWT.DROP_DOWN);
        modeCombo.setItems("수동 (버튼으로만)", "자동 (주기 갱신)", "프로덕션 (수동 · 짧은 timeout)");
        modeCombo.setToolTipText("자동 갱신은 헤더 상태와 이미 불러온 탭만 다시 읽습니다. 아직 불러오지 않은 탭은 탭 안의 [불러오기 / 새로고침]을 눌러야 조회합니다. 감사 스냅샷은 자동으로 저장하지 않습니다.");
        modeCombo.addListener(SWT.Selection, e -> onModeChanged());

        Button configButton = new Button(row1, SWT.PUSH);
        configButton.setText("대시보드 동작 설정");
        configButton.setToolTipText("대시보드 전반 설정 — 실행 모드 기본값, 자동 갱신 주기, 조회 타임아웃(ms), 스냅샷 최소 관측 기간/보관 기간. 로컬 JSON에만 저장됩니다.");
        configButton.addListener(SWT.Selection, e -> openDashboardSettingsDialog());

        treeLightButton = new Button(row1, SWT.TOGGLE);
        treeLightButton.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        treeLightButton.addListener(SWT.Selection, e -> onTreeLightToggled());

        lastRefreshLabel = new Label(row1, SWT.NONE);
        GridData lastData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        lastRefreshLabel.setLayoutData(lastData);
        lastRefreshLabel.setText("마지막 갱신: -");

        Button shortcutsButton = new Button(row1, SWT.PUSH);
        shortcutsButton.setText(PgDbaShortcutsDialog.buttonLabel());
        shortcutsButton.setToolTipText(PgDbaShortcutsDialog.buttonTooltip());
        shortcutsButton.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, false, false));
        shortcutsButton.addListener(SWT.Selection, e -> openShortcutsDialog());

        Composite row2 = new Composite(header, SWT.NONE);
        row2.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout row2Layout = new GridLayout(3, false);
        row2Layout.marginWidth = 0;
        row2Layout.marginHeight = 0;
        row2.setLayout(row2Layout);

        badgeLabel = new Label(row2, SWT.NONE);
        Font base = badgeLabel.getFont();
        FontData[] data = base.getFontData();
        for (FontData fd : data) {
            fd.setStyle(SWT.BOLD);
        }
        Font bold = new Font(badgeLabel.getDisplay(), data);
        badgeLabel.setFont(bold);
        badgeLabel.addListener(SWT.Dispose, e -> bold.dispose());
        badgeLabel.setText("연결 대기");

        saturationLabel = new Label(row2, SWT.NONE);
        saturationLabel.setText("");
        saturationLabel.setToolTipText("pg_stat_activity 세션 수 / max_connections (헤더 우측 '새로고침 (F5)' 시점 값)");

        new Label(row2, SWT.NONE).setLayoutData(new GridData(GridData.FILL_HORIZONTAL));

        warningLabel = new Label(header, SWT.WRAP);
        GridData warnData = new GridData(GridData.FILL_HORIZONTAL);
        warnData.horizontalSpan = 1;
        warningLabel.setLayoutData(warnData);
        warningLabel.setForeground(header.getDisplay().getSystemColor(SWT.COLOR_DARK_RED));
        warningLabel.setText("");
        warningLabel.setToolTipText("");
    }

    private void loadDataSources() {
        dataSources.clear();
        dataSources.addAll(PgDbaTarget.listPostgresDataSourceContainers());
        dataSourceCombo.setItems(buildDataSourceItems());
    }

    /**
     * Re-reads the PostgreSQL data source list (names and connected state) into the header combo.
     * The previously selected connection is kept when it still exists. Must be called on the UI thread.
     */
    private void refreshDataSourceList() {
        int previousIndex = dataSourceCombo.getSelectionIndex();
        DBPDataSourceContainer previousSelection = previousIndex >= 0 && previousIndex < dataSources.size()
            ? dataSources.get(previousIndex)
            : null;
        PgDbaTarget currentTarget = target;
        loadDataSources();
        if (currentTarget != null) {
            selectTargetInCombo(currentTarget);
        } else if (previousSelection != null) {
            int index = indexOfContainer(previousSelection);
            if (index >= 0) {
                dataSourceCombo.select(index);
            }
        }
        if (refreshButton != null && !refreshButton.isDisposed()) {
            refreshButton.setEnabled(!dataSources.isEmpty());
        }
    }

    private void onTreeLightToggled() {
        if (treeLightButton == null || treeLightButton.isDisposed()) {
            return;
        }
        PgDbaTreeLight.setEnabled(treeLightButton.getSelection());
        updateTreeLightButton();
    }

    private void updateTreeLightButtonSafe() {
        if (disposed) {
            return;
        }
        UIUtils.syncExec(this::updateTreeLightButton);
    }

    private void updateTreeLightButton() {
        if (treeLightButton == null || treeLightButton.isDisposed()) {
            return;
        }
        boolean enabled = PgDbaTreeLight.isEnabled();
        treeLightButton.setSelection(enabled);
        treeLightButton.setText(PgDbaTreeLight.labelText(enabled));
        treeLightButton.setToolTipText(PgDbaTreeLight.tooltipText(enabled));
    }

    private String[] buildDataSourceItems() {
        String[] items = new String[dataSources.size()];
        for (int i = 0; i < dataSources.size(); i++) {
            DBPDataSourceContainer container = dataSources.get(i);
            items[i] = container.getName() + (container.isConnected() ? "" : " (미연결)");
        }
        return items;
    }

    private void selectTargetInCombo() {
        selectTargetInCombo(target);
    }

    /**
     * Selects the data source of {@code wanted} in the connection combo. Matching uses container identity first,
     * then container id/name, so it still works when a target came from an editor context (a different wrapper
     * instance or project) instead of the combo's own list. When the target is missing from the list, its container
     * is inserted at the top so the combo never appears blank while a connection is active.
     */
    private void selectTargetInCombo(@Nullable PgDbaTarget wanted) {
        int index = indexOfTarget(wanted);
        if (index < 0 && wanted != null && wanted.dataSource != null) {
            DBPDataSourceContainer container = wanted.dataSource.getContainer();
            if (container != null) {
                dataSources.add(0, container);
                dataSourceCombo.setItems(buildDataSourceItems());
                index = 0;
            }
        }
        if (index < 0 && !dataSources.isEmpty()) {
            index = 0;
        }
        if (index >= 0 && index < dataSourceCombo.getItemCount()) {
            dataSourceCombo.select(index);
        }
    }

    private int indexOfTarget(@Nullable PgDbaTarget wanted) {
        if (wanted == null || wanted.dataSource == null || wanted.dataSource.getContainer() == null) {
            return -1;
        }
        return indexOfContainer(wanted.dataSource.getContainer());
    }

    private int indexOfContainer(@Nullable DBPDataSourceContainer wantedContainer) {
        if (wantedContainer == null) {
            return -1;
        }
        String targetId = wantedContainer.getId();
        String targetName = wantedContainer.getName();
        for (int i = 0; i < dataSources.size(); i++) {
            DBPDataSourceContainer container = dataSources.get(i);
            if (container == wantedContainer
                || (targetId != null && targetId.equals(container.getId()))
                || (targetName != null && targetName.equals(container.getName()))) {
                return i;
            }
        }
        return -1;
    }

    private void updateModeComboFromConfig() {
        int index;
        if (PgDbaConstants.MODE_AUTO.equalsIgnoreCase(config.executionMode)) {
            index = 1;
        } else if (PgDbaConstants.MODE_PRODUCTION.equalsIgnoreCase(config.executionMode)) {
            index = 2;
        } else {
            index = 0;
        }
        executionModeIndex = index;
        if (modeCombo != null && !modeCombo.isDisposed()) {
            modeCombo.select(index);
        }
    }

    /**
     * Reads the execution mode from the UI-thread-maintained plain field only.
     * Safe to call from background jobs (never touches SWT widgets).
     */
    @NotNull
    public String getExecutionMode() {
        return switch (executionModeIndex) {
            case 1 -> PgDbaConstants.MODE_AUTO;
            case 2 -> PgDbaConstants.MODE_PRODUCTION;
            default -> PgDbaConstants.MODE_MANUAL;
        };
    }

    public int getQueryTimeoutMs() {
        if (PgDbaConstants.MODE_PRODUCTION.equals(getExecutionMode())) {
            return PgDbaConstants.SHORT_QUERY_TIMEOUT_MS;
        }
        PgDbaLocalStore.IssuerConfig cfg = config;
        int configured = cfg == null ? 0 : cfg.queryTimeoutMs;
        return configured > 0 ? configured : PgDbaConstants.DEFAULT_QUERY_TIMEOUT_MS;
    }

    private void onModeChanged() {
        if (modeCombo != null && !modeCombo.isDisposed()) {
            int index = modeCombo.getSelectionIndex();
            if (index >= 0) {
                executionModeIndex = index;
            }
        }
        config.executionMode = getExecutionMode();
        if (PgDbaConstants.MODE_AUTO.equals(config.executionMode)) {
            scheduleAutoRefresh();
        } else {
            autoToken++;
        }
    }

    private void onDataSourceSelected() {
        int index = dataSourceCombo.getSelectionIndex();
        if (index < 0 || index >= dataSources.size()) {
            return;
        }
        final DBPDataSourceContainer container = dataSources.get(index);
        if (!container.isConnected()) {
            setLastRefresh("연결하는 중...");
            AbstractJob job = new AbstractJob("PG DBA 연결") {
                @Override
                protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                    Throwable error = null;
                    try {
                        container.connect(monitor, false, false);
                    } catch (Throwable e) {
                        error = e;
                    }
                    final Throwable connectError = error;
                    UIUtils.asyncExec(() -> {
                        if (disposed || topComposite == null || topComposite.isDisposed()) {
                            return;
                        }
                        if (connectError != null) {
                            setWarning("연결 실패: " + message(connectError));
                            setLastRefresh("연결 실패");
                            return;
                        }
                        if (!(container.getDataSource() instanceof PostgreDataSource selected)) {
                            setWarning("연결했지만 PostgreSQL 데이터소스를 찾을 수 없습니다: " + container.getName());
                            setLastRefresh("연결 실패");
                            return;
                        }
                        loadDataSources();
                        target = PgDbaTarget.of(selected, selected.getDefaultInstance(), target == null ? null : target.defaultSchema);
                        selectTargetInCombo();
                        serverInfo = null;
                        resetTabs();
                        doRefresh(false);
                    });
                    return Status.OK_STATUS;
                }
            };
            job.setUser(false);
            job.schedule();
        } else if (container.getDataSource() instanceof PostgreDataSource selected) {
            target = PgDbaTarget.of(selected, selected.getDefaultInstance(), target == null ? null : target.defaultSchema);
            selectTargetInCombo();
            serverInfo = null;
            resetTabs();
            doRefresh(false);
        }
    }

    private void openShortcutsDialog() {
        try {
            new PgDbaShortcutsDialog(getSite().getShell()).open();
        } catch (Throwable e) {
            log.error("Error opening PG DBA shortcuts dialog", e);
            try {
                MessageDialog.openError(
                    getSite().getShell(),
                    PgDbaShortcutsDialog.buttonLabel(),
                    "단축키 안내를 표시하지 못했습니다: " + message(e));
            } catch (Throwable ignored) {
                // Nothing else to show
            }
        }
    }

    private void openDashboardSettingsDialog() {
        // Always start from the file so settings changed in the account-tab dialog are not overwritten.
        config = PgDbaLocalStore.loadConfig();
        PgDbaDialogs.DashboardSettingsDialog dialog = new PgDbaDialogs.DashboardSettingsDialog(getSite().getShell(), config);
        if (dialog.open() == org.eclipse.jface.window.Window.OK && dialog.isSaved()) {
            config = PgDbaLocalStore.loadConfig();
            updateModeComboFromConfig();
            PgDbaAbstractTab tab = currentTab();
            if (tab != null && serverInfo != null) {
                // Settings save does not trigger a load of a tab that was not loaded yet.
                tab.refreshIfLoaded(false);
            }
        }
    }

    public void refreshAll() {
        doRefresh(true);
    }

    public void reloadConfig() {
        config = PgDbaLocalStore.loadConfig();
    }

    public void selectTarget(@NotNull PgDbaTarget newTarget) {
        if (topComposite == null || topComposite.isDisposed() || newTarget.dataSource == null) {
            return;
        }
        loadDataSources();
        selectTargetInCombo(newTarget);
        if (target == null || target.dataSource != newTarget.dataSource || target.database != newTarget.database) {
            target = newTarget;
            serverInfo = null;
            resetTabs();
            doRefresh(false);
        }
    }

    /**
     * Resets every created tab to the "not loaded yet" state (used when the connection/database changes).
     */
    private void resetTabs() {
        for (PgDbaAbstractTab tab : tabs) {
            if (tab != null) {
                try {
                    tab.resetState();
                } catch (RuntimeException e) {
                    log.debug("Error resetting tab", e);
                }
            }
        }
    }

    private void doRefresh(boolean userTriggered) {
        if (disposed || topComposite == null || topComposite.isDisposed()) {
            return;
        }
        if (Display.getCurrent() == null) {
            // The connection list refresh touches SWT widgets, so bounce to the UI thread when needed.
            UIUtils.syncExec(() -> doRefresh(userTriggered));
            return;
        }
        // Refresh the connection combo (names + connected state) before probing, so connections opened or
        // closed elsewhere show up when the user presses F5 / 새로고침.
        refreshDataSourceList();
        if (headerLoading) {
            return;
        }
        PgDbaTarget currentTarget = target;
        if (currentTarget == null) {
            if (userTriggered) {
                if (dataSources.isEmpty()) {
                    setWarning("등록된 PostgreSQL 연결이 없습니다. 먼저 PostgreSQL 연결을 만들어 주세요.");
                    setLastRefresh("연결 없음");
                } else {
                    setWarning("연결을 선택해 주세요. 헤더의 'PG 연결' 목록에서 연결할 PostgreSQL 데이터소스를 선택하면 조회를 시작합니다.");
                    setLastRefresh("연결 선택 대기");
                }
            }
            return;
        }
        headerLoading = true;
        final int generation = ++refreshGeneration;
        setLastRefresh("갱신 중...");
        refreshButton.setEnabled(false);
        AbstractJob job = new AbstractJob("PG DBA 서버 정보") {
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                PgDbaServerInfo probed = null;
                Throwable error = null;
                try (PgDbaQueryService.DbSession dbSession = PgDbaQueryService.open(monitor, currentTarget.database, "서버 정보")) {
                    probed = PgDbaServerInfo.probe(monitor, currentTarget.dataSource, currentTarget.database, dbSession);
                } catch (Throwable e) {
                    error = e;
                }
                final PgDbaServerInfo info = probed;
                final Throwable probeError = error;
                UIUtils.asyncExec(() -> {
                    headerLoading = false;
                    if (disposed || topComposite == null || topComposite.isDisposed()) {
                        return;
                    }
                    refreshButton.setEnabled(true);
                    if (probeError != null) {
                        setLastRefresh("오류: " + message(probeError));
                        setWarning("서버 정보 조회 실패: " + message(probeError));
                        return;
                    }
                    if (generation != refreshGeneration) {
                        return;
                    }
                    serverInfo = info;
                    updateHeader();
                    setLastRefresh("마지막 갱신: " + PgDbaSql.nowText());
                    int index = tabFolder.getSelectionIndex();
                    if (index >= 0) {
                        ensureTab(index);
                        PgDbaAbstractTab tab = tabs[index];
                        if (tab != null) {
                            // Tabs never auto-load on dashboard open: a user-triggered refresh (header button)
                            // loads the current tab, while auto refresh / initial probe only reloads tabs that
                            // were already loaded.
                            tab.refreshIfLoaded(userTriggered);
                        }
                    }
                    scheduleAutoRefresh();
                });
                return Status.OK_STATUS;
            }
        };
        job.setUser(false);
        job.schedule();
    }

    private void scheduleAutoRefresh() {
        autoToken++;
        if (disposed || !PgDbaConstants.MODE_AUTO.equals(getExecutionMode()) || topComposite == null || topComposite.isDisposed()) {
            return;
        }
        int seconds = Math.max(5, config.autoRefreshSeconds);
        final int token = autoToken;
        Display display = topComposite.getDisplay();
        display.timerExec(seconds * 1000, () -> {
            if (disposed || token != autoToken || !PgDbaConstants.MODE_AUTO.equals(getExecutionMode())) {
                return;
            }
            if (refreshingSuppressed || headerLoading) {
                scheduleAutoRefresh();
                return;
            }
            doRefresh(false);
        });
    }

    public void setRefreshingSuppressed(boolean suppressed) {
        this.refreshingSuppressed = suppressed;
    }

    private void onTabSelected() {
        int index = tabFolder.getSelectionIndex();
        if (index < 0) {
            return;
        }
        ensureTab(index);
        PgDbaAbstractTab tab = tabs[index];
        if (tab != null && serverInfo != null) {
            tab.refreshIfLoaded(false);
        }
    }

    private void ensureTab(int index) {
        if (index < 0 || index >= tabs.length || tabItems[index].getControl() != null) {
            return;
        }
        PgDbaAbstractTab tab = switch (index) {
            case 0 -> new PgDbaAccountsTab(this);
            case 1 -> new PgDbaBloatTab(this);
            case 2 -> new PgDbaLockTab(this);
            case 3 -> new PgDbaStatementsTab(this);
            case 4 -> new PgDbaAuditTab(this);
            case 5 -> new PgDbaBufferCacheTab(this);
            default -> new PgDbaAccountsTab(this);
        };
        tabs[index] = tab;
        Control control = tab.createControl(tabFolder);
        tabItems[index].setControl(control);
    }

    @Nullable
    private PgDbaAbstractTab currentTab() {
        int index = tabFolder == null || tabFolder.isDisposed() ? -1 : tabFolder.getSelectionIndex();
        if (index < 0) {
            return null;
        }
        ensureTab(index);
        return tabs[index];
    }

    public void selectTab(@NotNull String tabId) {
        if (tabFolder == null || tabFolder.isDisposed()) {
            return;
        }
        int index = PgDbaConstants.tabIndex(tabId);
        tabFolder.setSelection(index);
        onTabSelected();
    }

    private void updateHeader() {
        PgDbaServerInfo info = serverInfo;
        if (info == null) {
            badgeLabel.setText("연결 대기");
            saturationLabel.setText("");
            return;
        }
        PgDbaTarget currentTarget = target;
        String connName = currentTarget != null && currentTarget.dataSource != null && currentTarget.dataSource.getContainer() != null
            ? currentTarget.dataSource.getContainer().getName()
            : (info.dataSource != null && info.dataSource.getContainer() != null ? info.dataSource.getContainer().getName() : "?");
        StringBuilder badge = new StringBuilder();
        badge.append("연결 ").append(connName).append(" / ").append(info.databaseName)
            .append("  ·  ").append(info.getRoleLabel())
            .append("  ·  ").append(info.getPlatformLabel())
            .append("  ·  접속 계정 ").append(info.userName)
            .append("  ·  v").append(PgDbaSql.truncate(info.serverVersion, 40));
        if (info.txReadOnly) {
            badge.append("  ·  read_only");
        }
        badgeLabel.setText(badge.toString());
        badgeLabel.setToolTipText("데이터소스 " + connName + " / DB " + info.databaseName
            + " (" + info.serverAddr + ") · " + info.getRoleLabel()
            + " · 접속 계정 " + info.userName
            + (info.probedAt == null || info.probedAt.isEmpty() ? "" : " · 상태 조회 시각 " + info.probedAt));
        StringBuilder saturation = new StringBuilder(info.getConnectionSaturationLabel());
        if (info.waitingCount > 0) {
            saturation.append(" · lock 대기 ").append(info.waitingCount);
        }
        if (info.probedAt != null && !info.probedAt.isEmpty()) {
            saturation.append(" · ").append(info.probedAt).append(" 갱신");
        }
        saturationLabel.setText(saturation.toString());
        saturationLabel.setToolTipText("연결 " + connName + " / " + info.databaseName + " (" + info.serverAddr + ")\n"
            + "pg_stat_activity 세션 수 / max_connections\n"
            + "max_connections=" + info.maxConnections
            + ", reserved=" + info.reservedConnections
            + ", active=" + info.activeCount
            + ", idle=" + info.idleCount
            + ", idle in tx=" + info.idleInTxCount
            + ", lock 대기=" + info.waitingCount
            + (info.probedAt == null || info.probedAt.isEmpty() ? "" : "\n값 갱신 시각: " + info.probedAt));

        List<String> warnings = new ArrayList<>();
        if (info.inRecovery) {
            warnings.add("Reader(복구 중) 연결입니다 — 통계가 Writer와 다르며 미사용 판정은 Writer에서만 확정됩니다.");
        }
        if (info.txReadOnly) {
            warnings.add("현재 세션이 read_only 입니다.");
        }
        if (info.trackFunctions == null || "none".equalsIgnoreCase(info.trackFunctions)) {
            warnings.add("track_functions=none — 함수 사용 통계를 판정할 수 없습니다.");
        }
        if (info.statsReset != null && info.observedDays < 1.0) {
            warnings.add("stats_reset이 24시간 이내입니다 — 미사용 판정은 보류됩니다.");
        }
        if (info.getXidAgePercent() >= 80.0) {
            warnings.add(String.format("XID Wraparound 위험: age(datfrozenxid)=%d (autovacuum_freeze_max_age의 %.0f%%)",
                info.datfrozenxidAge, info.getXidAgePercent()));
        }
        setWarning(String.join("  ", warnings));
    }

    private void setWarning(@Nullable String text) {
        if (warningLabel == null || warningLabel.isDisposed()) {
            return;
        }
        String value = text == null ? "" : text;
        warningLabel.setText(value);
        warningLabel.getParent().layout(true, true);
    }

    private void setLastRefresh(@NotNull String text) {
        if (lastRefreshLabel != null && !lastRefreshLabel.isDisposed()) {
            lastRefreshLabel.setText(text);
        }
    }

    @Nullable
    public PgDbaTarget getTarget() {
        return target;
    }

    @Nullable
    public PgDbaServerInfo getServerInfo() {
        return serverInfo;
    }

    @NotNull
    public PgDbaLocalStore.IssuerConfig getConfig() {
        return config;
    }

    @Override
    public void setFocus() {
        if (topComposite != null && !topComposite.isDisposed()) {
            topComposite.setFocus();
        }
    }

    @Override
    public IRefreshablePart.RefreshResult refreshPart(Object source, boolean force) {
        doRefresh(true);
        return IRefreshablePart.RefreshResult.REFRESHED;
    }

    @Override
    public void dispose() {
        disposed = true;
        autoToken++;
        PgDbaTreeLight.removeListener(treeLightStateListener);
        for (PgDbaAbstractTab tab : tabs) {
            if (tab != null) {
                try {
                    tab.dispose();
                } catch (RuntimeException e) {
                    log.debug("Error disposing tab", e);
                }
            }
        }
        super.dispose();
    }

    @NotNull
    private static String message(@NotNull Throwable error) {
        if (error instanceof DBException && error.getMessage() != null) {
            return error.getMessage();
        }
        return error.getMessage() == null ? error.toString() : error.getMessage();
    }

    protected void showInfo(@NotNull String title, @NotNull String text) {
        MessageDialog.openInformation(getSite().getShell(), title, text);
    }
}
