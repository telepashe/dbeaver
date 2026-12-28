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
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.ui.UIUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tab 6 — 버퍼 캐시 · 워밍 (pg_buffercache).
 * <p>
 * 조회 전용(SELECT) + 로컬 JSON 스냅샷 저장 + 샘플 SQL 생성/복사만 수행한다.
 * <ul>
 *   <li>캐시 히트 비율: pg_stat_database(DB 전체), pg_statio_user_tables(테이블별)</li>
 *   <li>pg_buffercache 점유 현황: 공유 버퍼에 올라온 상위 테이블·인덱스 (확장 미설치 시 안내)</li>
 *   <li>업그레이드 전 캐시 기록: 핫 릴레이션 목록을 로컬 JSON(buffercache-&lt;db&gt;-&lt;timestamp&gt;.json)으로 저장</li>
 *   <li>업그레이드 후 캐시 워밍: 저장된 스냅샷으로 pg_prewarm SQL을 만들어 복사하거나 SQL 에디터로 열기</li>
 * </ul>
 */
public class PgDbaBufferCacheTab extends PgDbaAbstractTab {

    private static final Pattern STAMP_PATTERN = Pattern.compile("(\\d{4})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})(\\d{2})");

    private static final class HitRow {
        String schema = "";
        String table = "";
        long heapRead;
        long heapHit;
        Double heapHitPct;
        long idxRead;
        long idxHit;
        Double idxHitPct;
        Double totalHitPct;
        long totalBlocks;
    }

    public static final class RelationCacheEntry {
        public String schema = "";
        public String relation = "";
        public String relkind = "";
        public long buffers;
        public long bytes;
        public double pct;

        @NotNull
        public String qualifiedName() {
            return schema + "." + relation;
        }

        @NotNull
        public String kindLabel() {
            return PgDbaBufferCacheTab.relkindLabel(relkind);
        }
    }

    public static final class BufferCacheSnapshot {
        public int schemaVersion = 1;
        public String capturedAt = "";
        public String database = "";
        public String serverVersion = "";
        public String userName = "";
        public String roleLabel = "";
        public long totalBuffers;
        public long dbBuffers;
        public long blockSize = 8192;
        public String sharedBuffers = "";
        public long blksHit;
        public long blksRead;
        /** -1 when blks_hit + blks_read = 0 (not computable yet). */
        public double dbHitRatioPct = -1;
        public boolean pgBuffercacheInstalled;
        public boolean pgPrewarmInstalled;
        /** Schema where the pg_buffercache extension is installed (detected from pg_extension / pg_namespace). */
        public String pgBuffercacheSchema = "";
        /** Schema where the pg_prewarm extension is installed. */
        public String pgPrewarmSchema = "";
        public List<RelationCacheEntry> relations = new ArrayList<>();
    }

    private volatile BufferCacheSnapshot currentSnapshot;
    private volatile List<HitRow> loadedHitRows = new ArrayList<>();
    private volatile List<RelationCacheEntry> loadedRelations = new ArrayList<>();
    private volatile String infoText = "";
    private volatile boolean hasBuffercache;
    private volatile boolean hasPrewarm;
    private volatile String buffercacheSchema = "";
    private volatile String prewarmSchema = "";
    private BufferCacheSnapshot displayedSnapshot;
    private final List<Path> snapshotFiles = new ArrayList<>();
    private boolean updatingSnapshotCombo;

    // controls
    private Label infoLabel;
    private Label bufferSummaryLabel;
    private Table hitTable;
    private Table bufferTable;
    private Combo snapshotCombo;
    private Text warmSqlPreview;
    private Label snapshotInfoLabel;
    private Label prewarmStatusLabel;

    public PgDbaBufferCacheTab(@NotNull PgDbaDashboardEditor editor) {
        super(editor, PgDbaConstants.TAB_BUFFERCACHE, "버퍼 캐시 · 워밍 (pg_buffercache)");
    }

    @Override
    protected void createContent(@NotNull Composite parent) {
        PgDbaOps.createTabBanner(parent,
            "버퍼 캐시 히트 비율 · pg_buffercache 점유 현황 · 업그레이드 전 캐시 기록 · 업그레이드 후 pg_prewarm 워밍 SQL",
            false,
            "모든 조회는 SELECT 전용이며 pg_buffercache·pg_prewarm 확장 설치는 안내만 합니다. 업그레이드 전 캐시 기록은 이 PC의 로컬 JSON으로 저장하고, "
                + "업그레이드 후에는 저장된 목록으로 pg_prewarm SQL을 만들어 복사하거나 SQL 에디터로 엽니다 (대시보드에서 직접 실행하지 않음).",
            "불러오기 / 새로고침", () -> reload(true));

        infoLabel = new Label(parent, SWT.WRAP);
        GridData infoData = new GridData(GridData.FILL_HORIZONTAL);
        infoData.widthHint = 600;
        infoLabel.setLayoutData(infoData);
        infoLabel.setText(IDLE_STATUS);

        CTabFolder subFolder = new CTabFolder(parent, SWT.TOP | SWT.FLAT);
        subFolder.setLayoutData(new GridData(GridData.FILL_BOTH));
        subFolder.setSimple(true);

        CTabItem cacheItem = new CTabItem(subFolder, SWT.NONE);
        cacheItem.setText("캐시 현황 — 히트율 · pg_buffercache 점유");
        cacheItem.setControl(createCacheComposite(subFolder));

        CTabItem warmItem = new CTabItem(subFolder, SWT.NONE);
        warmItem.setText("업그레이드 전 기록 · 후 워밍 (pg_prewarm)");
        warmItem.setControl(createWarmComposite(subFolder));

        subFolder.setSelection(0);
    }

    private Composite createCacheComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        composite.setLayout(layout);

        SashForm sash = new SashForm(composite, SWT.VERTICAL);
        sash.setLayoutData(new GridData(GridData.FILL_BOTH));

        Composite hitComposite = new Composite(sash, SWT.NONE);
        GridLayout hitLayout = new GridLayout(1, false);
        hitLayout.marginWidth = 0;
        hitLayout.marginHeight = 0;
        hitComposite.setLayout(hitLayout);

        Label hitHint = new Label(hitComposite, SWT.WRAP);
        hitHint.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        hitHint.setText("테이블별 버퍼 캐시 히트율 (pg_statio_user_tables) — DB 전체 히트율은 위 요약 줄에 표시됩니다. hit %가 낮은 테이블은 캐시 미스(디스크 읽기)가 많다는 뜻입니다.");

        hitTable = new Table(hitComposite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        hitTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        hitTable.setHeaderVisible(true);
        hitTable.setLinesVisible(true);
        String[] hitColumns = {"스키마", "테이블", "heap hit %", "heap read", "heap hit", "idx hit %", "idx read", "idx hit", "전체 hit %", "전체 블록"};
        int[] hitWidths = {110, 200, 80, 85, 90, 80, 85, 90, 85, 90};
        for (int i = 0; i < hitColumns.length; i++) {
            UIUtils.createTableColumn(hitTable, SWT.LEFT, hitColumns[i]).setWidth(hitWidths[i]);
        }

        Composite bufferComposite = new Composite(sash, SWT.NONE);
        GridLayout bufferLayout = new GridLayout(1, false);
        bufferLayout.marginWidth = 0;
        bufferLayout.marginHeight = 0;
        bufferComposite.setLayout(bufferLayout);

        bufferSummaryLabel = new Label(bufferComposite, SWT.WRAP);
        GridData summaryData = new GridData(GridData.FILL_HORIZONTAL);
        summaryData.widthHint = 700;
        bufferSummaryLabel.setLayoutData(summaryData);
        bufferSummaryLabel.setText("pg_buffercache 점유 현황 — [불러오기 / 새로고침]을 누르면 조회합니다.");

        bufferTable = new Table(bufferComposite, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        bufferTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        bufferTable.setHeaderVisible(true);
        bufferTable.setLinesVisible(true);
        String[] bufferColumns = {"스키마", "릴레이션", "종류", "버퍼 블록", "크기", "점유 %"};
        int[] bufferWidths = {130, 240, 110, 100, 100, 80};
        for (int i = 0; i < bufferColumns.length; i++) {
            UIUtils.createTableColumn(bufferTable, SWT.LEFT, bufferColumns[i]).setWidth(bufferWidths[i]);
        }

        sash.setWeights(45, 55);
        return composite;
    }

    private Composite createWarmComposite(@NotNull Composite parent) {
        Composite composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 4;
        layout.marginHeight = 4;
        layout.verticalSpacing = 4;
        composite.setLayout(layout);

        Label guide = new Label(composite, SWT.WRAP);
        GridData guideData = new GridData(GridData.FILL_HORIZONTAL);
        guideData.widthHint = 700;
        guide.setLayoutData(guideData);
        guide.setText("업그레이드 전: [현재 캐시 스냅샷 저장]으로 지금 핫 릴레이션 목록을 로컬 JSON에 기록합니다. "
            + "업그레이드 후: 아래 목록에서 저장된 스냅샷을 고르고 [pg_prewarm SQL 복사] 또는 [pg_prewarm SQL 에디터로 열기]로 워밍 SQL을 만들어 SQL 에디터에서 실행하세요.");

        Composite row1 = new Composite(composite, SWT.NONE);
        row1.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout row1Layout = new GridLayout(4, false);
        row1Layout.marginWidth = 0;
        row1Layout.marginHeight = 0;
        row1.setLayout(row1Layout);

        Button saveButton = new Button(row1, SWT.PUSH);
        saveButton.setText("현재 캐시 스냅샷 저장");
        saveButton.setToolTipText("로컬 저장 — 현재 조회한 pg_buffercache 핫 릴레이션 목록을 이 PC의 .dbeaver-pg-lite/buffercache-<db>-<timestamp>.json 으로 저장합니다 (DB 변경 없음).");
        saveButton.addListener(SWT.Selection, e -> saveSnapshot());

        new Label(row1, SWT.NONE).setText("저장된 스냅샷");

        snapshotCombo = new Combo(row1, SWT.READ_ONLY | SWT.DROP_DOWN);
        GridData comboData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        comboData.widthHint = 360;
        snapshotCombo.setLayoutData(comboData);
        snapshotCombo.setToolTipText("저장된 버퍼 캐시 스냅샷을 고르면 그 목록을 아래 표와 pg_prewarm SQL 미리보기에 표시합니다.");
        snapshotCombo.addListener(SWT.Selection, e -> {
            if (!updatingSnapshotCombo) {
                loadSelectedSnapshot();
            }
        });

        Label comboHint = new Label(row1, SWT.NONE);
        comboHint.setText("선택하면 즉시 표시");

        Composite row2 = new Composite(composite, SWT.NONE);
        row2.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        GridLayout row2Layout = new GridLayout(3, false);
        row2Layout.marginWidth = 0;
        row2Layout.marginHeight = 0;
        row2.setLayout(row2Layout);

        Button copyWarmButton = new Button(row2, SWT.PUSH);
        copyWarmButton.setText("pg_prewarm SQL 복사");
        copyWarmButton.setToolTipText("복사 전용(실행 안 함) — 아래 미리보기의 SELECT pg_prewarm('schema.table', 'buffer'); SQL 전체를 클립보드에 복사합니다.");
        copyWarmButton.addListener(SWT.Selection, e -> copyWarmSql());

        Button openWarmButton = new Button(row2, SWT.PUSH);
        openWarmButton.setText("pg_prewarm SQL 에디터로 열기");
        openWarmButton.setToolTipText("조회·복사 전용(자동 실행 없음) — pg_prewarm 워밍 SQL을 새 SQL 에디터 탭으로 엽니다. 실행 전 내용을 확인하고 시간을 두고 나눠 실행하세요.");
        openWarmButton.addListener(SWT.Selection, e -> openWarmSqlInEditor());

        prewarmStatusLabel = new Label(row2, SWT.WRAP);
        GridData prewarmData = new GridData(GridData.FILL_HORIZONTAL);
        prewarmData.widthHint = 420;
        prewarmStatusLabel.setLayoutData(prewarmData);
        prewarmStatusLabel.setText("");

        snapshotInfoLabel = new Label(composite, SWT.WRAP);
        GridData snapInfoData = new GridData(GridData.FILL_HORIZONTAL);
        snapInfoData.widthHint = 700;
        snapshotInfoLabel.setLayoutData(snapInfoData);
        snapshotInfoLabel.setText("");

        warmSqlPreview = new Text(composite, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        warmSqlPreview.setLayoutData(new GridData(GridData.FILL_BOTH));
        UIUtils.applyMonospaceFont(warmSqlPreview);
        warmSqlPreview.setText("먼저 [불러오기 / 새로고침]으로 현재 캐시를 조회하거나, [현재 캐시 스냅샷 저장]으로 기록을 만드세요.");
        return composite;
    }

    // ---------------------------------------------------------------- actions

    private void saveSnapshot() {
        BufferCacheSnapshot snap = currentSnapshot;
        if (snap == null) {
            MessageDialog.openInformation(root.getShell(), "버퍼 캐시 스냅샷 저장", "먼저 [불러오기 / 새로고침]으로 현재 버퍼 캐시를 조회하세요.");
            return;
        }
        if (!hasBuffercache) {
            MessageDialog.openInformation(root.getShell(), "버퍼 캐시 스냅샷 저장",
                "pg_buffercache 확장이 설치되어 있지 않아 기록할 캐시 목록이 없습니다.\nSQL 에디터에서 CREATE EXTENSION pg_buffercache; 를 실행한 뒤 다시 조회하세요.");
            return;
        }
        snap.capturedAt = PgDbaSql.nowIso();
        try {
            Path file = PgDbaLocalStore.saveBufferCacheSnapshot(snap.database, PgDbaLocalStore.toJson(snap));
            updatingSnapshotCombo = true;
            try {
                refreshSnapshotCombo(file.getFileName().toString());
            } finally {
                updatingSnapshotCombo = false;
            }
            displayedSnapshot = snap;
            updateBufferSummary();
            updateSnapshotInfo();
            updateWarmSql();
            setStatus("버퍼 캐시 스냅샷 저장: " + file.getFileName() + " · 릴레이션 " + snap.relations.size() + "개", false);
        } catch (IOException e) {
            MessageDialog.openError(root.getShell(), "버퍼 캐시 스냅샷 저장", "스냅샷 파일을 저장하지 못했습니다.\n" + e.getMessage());
        }
    }

    private void refreshSnapshotCombo(@Nullable String selectFileName) {
        if (snapshotCombo == null || snapshotCombo.isDisposed()) {
            return;
        }
        snapshotFiles.clear();
        snapshotCombo.removeAll();
        String db = currentDatabaseName();
        if (!db.isEmpty()) {
            snapshotFiles.addAll(PgDbaLocalStore.listBufferCacheSnapshots(db));
        }
        for (Path file : snapshotFiles) {
            snapshotCombo.add(describeSnapshotFile(file));
        }
        if (snapshotFiles.isEmpty()) {
            return;
        }
        int selectIndex = snapshotFiles.size() - 1;
        if (selectFileName != null) {
            for (int i = 0; i < snapshotFiles.size(); i++) {
                if (snapshotFiles.get(i).getFileName().toString().equals(selectFileName)) {
                    selectIndex = i;
                    break;
                }
            }
        }
        snapshotCombo.select(selectIndex);
    }

    private void loadSelectedSnapshot() {
        int index = snapshotCombo == null || snapshotCombo.isDisposed() ? -1 : snapshotCombo.getSelectionIndex();
        if (index < 0 || index >= snapshotFiles.size()) {
            return;
        }
        Path file = snapshotFiles.get(index);
        BufferCacheSnapshot snap = readSnapshot(file);
        if (snap == null) {
            MessageDialog.openWarning(root.getShell(), "버퍼 캐시 스냅샷", "스냅샷 파일을 읽지 못했습니다: " + file);
            return;
        }
        displayedSnapshot = snap;
        fillBufferTable(snap.relations);
        updateBufferSummary();
        updateSnapshotInfo();
        updateWarmSql();
        setStatus("저장된 스냅샷 표시 — " + file.getFileName() + " · 릴레이션 " + snap.relations.size() + "개", false);
    }

    private void copyWarmSql() {
        if (warmSqlPreview == null || warmSqlPreview.isDisposed()) {
            return;
        }
        BufferCacheSnapshot snap = displayedSnapshot;
        if (snap == null) {
            MessageDialog.openInformation(root.getShell(), "pg_prewarm SQL", "먼저 캐시를 조회하거나 저장된 스냅샷을 선택하세요.");
            return;
        }
        PgDbaOps.copyToClipboard(root.getShell(), warmSqlPreview.getText());
        setStatus("pg_prewarm 워밍 SQL을 클립보드에 복사했습니다 (실행 안 함) — 릴레이션 " + snap.relations.size() + "개", false);
    }

    private void openWarmSqlInEditor() {
        BufferCacheSnapshot snap = displayedSnapshot;
        if (snap == null || snap.relations.isEmpty()) {
            MessageDialog.openInformation(root.getShell(), "pg_prewarm SQL", "먼저 캐시를 조회·저장하거나 저장된 스냅샷을 선택하세요.");
            return;
        }
        PgDbaOps.openSqlConsole(requireTarget(), "pg_prewarm 캐시 워밍 — " + snap.database, buildPrewarmSql(snap));
        setStatus("pg_prewarm 워밍 SQL을 SQL 에디터로 열었습니다 — 자동 실행하지 않았습니다. 확인 후 직접 실행하세요.", false);
    }

    // --------------------------------------------------------------- display

    private void fillHitTable(@NotNull List<HitRow> rows) {
        if (hitTable == null || hitTable.isDisposed()) {
            return;
        }
        hitTable.removeAll();
        for (HitRow row : rows) {
            TableItem item = new TableItem(hitTable, SWT.NONE);
            item.setText(0, row.schema);
            item.setText(1, row.table);
            item.setText(2, pctText(row.heapHitPct));
            item.setText(3, PgDbaSql.number(row.heapRead));
            item.setText(4, PgDbaSql.number(row.heapHit));
            item.setText(5, pctText(row.idxHitPct));
            item.setText(6, PgDbaSql.number(row.idxRead));
            item.setText(7, PgDbaSql.number(row.idxHit));
            item.setText(8, pctText(row.totalHitPct));
            item.setText(9, PgDbaSql.number(row.totalBlocks));
            item.setData(row);
        }
    }

    private void fillBufferTable(@NotNull List<RelationCacheEntry> entries) {
        if (bufferTable == null || bufferTable.isDisposed()) {
            return;
        }
        bufferTable.removeAll();
        for (RelationCacheEntry entry : entries) {
            TableItem item = new TableItem(bufferTable, SWT.NONE);
            item.setText(0, entry.schema);
            item.setText(1, entry.relation);
            item.setText(2, entry.kindLabel());
            item.setText(3, PgDbaSql.number(entry.buffers));
            item.setText(4, PgDbaSql.bytes(entry.bytes));
            item.setText(5, String.format(Locale.ROOT, "%.2f%%", entry.pct));
            item.setData(entry);
        }
    }

    private void updateBufferSummary() {
        if (bufferSummaryLabel == null || bufferSummaryLabel.isDisposed()) {
            return;
        }
        if (!loaded) {
            bufferSummaryLabel.setText("pg_buffercache 점유 현황 — [불러오기 / 새로고침]을 누르면 조회합니다.");
            return;
        }
        BufferCacheSnapshot snap = displayedSnapshot;
        if (snap == null) {
            bufferSummaryLabel.setText(hasBuffercache
                ? "pg_buffercache 점유 현황 — [불러오기 / 새로고침]을 누르면 조회합니다."
                : "pg_buffercache 확장이 설치되어 있지 않습니다 — SQL 에디터에서 CREATE EXTENSION pg_buffercache; 를 실행한 뒤 [불러오기 / 새로고침]을 다시 누르세요.");
            return;
        }
        if (!snap.pgBuffercacheInstalled) {
            bufferSummaryLabel.setText("pg_buffercache 확장이 설치되어 있지 않아 점유 현황이 없습니다 — SQL 에디터에서 CREATE EXTENSION pg_buffercache; 를 실행한 뒤 다시 조회하세요.");
            return;
        }
        String bcSchema = snap.pgBuffercacheSchema == null ? "" : snap.pgBuffercacheSchema.trim();
        bufferSummaryLabel.setText("공유 버퍼 전체 " + PgDbaSql.number(snap.totalBuffers) + "개 블록 (block " + snap.blockSize + " B, shared_buffers="
            + snap.sharedBuffers + ") · 현재 DB " + PgDbaSql.number(snap.dbBuffers) + "개 블록 (" + PgDbaSql.bytes(snap.dbBuffers * Math.max(1, snap.blockSize))
            + ") · 상위 " + snap.relations.size() + "개 릴레이션"
            + (bcSchema.isEmpty() ? "" : " · pg_buffercache 스키마 " + bcSchema)
            + " · 스냅샷 시각 " + formatStamp(snap.capturedAt));
    }

    private void updateSnapshotInfo() {
        if (snapshotInfoLabel == null || snapshotInfoLabel.isDisposed()) {
            return;
        }
        BufferCacheSnapshot snap = displayedSnapshot;
        if (snap == null) {
            snapshotInfoLabel.setText("");
            return;
        }
        StringBuilder text = new StringBuilder();
        text.append("스냅샷: ").append(formatStamp(snap.capturedAt))
            .append(" · DB ").append(snap.database)
            .append(" · ").append(snap.roleLabel)
            .append(" · v").append(PgDbaSql.truncate(snap.serverVersion, 40))
            .append(" · 릴레이션 ").append(snap.relations.size()).append("개");
        if (snap.dbHitRatioPct >= 0) {
            text.append(String.format(Locale.ROOT, " · 캐시 히트율 %.2f%%", snap.dbHitRatioPct));
        }
        text.append("\n저장 폴더: ").append(PgDbaLocalStore.rootDir())
            .append("  (파일명: buffercache-").append(PgDbaLocalStore.safeName(snap.database)).append("-<timestamp>.json)");
        snapshotInfoLabel.setText(text.toString());
    }

    private void updatePrewarmStatus() {
        if (prewarmStatusLabel == null || prewarmStatusLabel.isDisposed()) {
            return;
        }
        if (!loaded) {
            prewarmStatusLabel.setText("pg_prewarm 확장 설치 여부와 워밍 SQL은 [불러오기 / 새로고침] 후 표시됩니다.");
            return;
        }
        if (hasPrewarm) {
            String schema = prewarmSchema == null ? "" : prewarmSchema.trim();
            prewarmStatusLabel.setText("pg_prewarm 확장: 설치됨" + (schema.isEmpty() ? "" : " (스키마 " + schema + ")")
                + " — 아래 SQL을 복사하거나 SQL 에디터로 열어 직접 실행하세요 (대시보드에서는 실행하지 않습니다).");
        } else {
            prewarmStatusLabel.setText("pg_prewarm 확장: 미설치 — SQL 에디터에서 CREATE EXTENSION IF NOT EXISTS pg_prewarm; 를 먼저 실행한 뒤 워밍 SQL을 실행하세요.");
        }
    }

    private void updateWarmSql() {
        if (warmSqlPreview == null || warmSqlPreview.isDisposed()) {
            return;
        }
        BufferCacheSnapshot snap = displayedSnapshot;
        if (snap == null) {
            warmSqlPreview.setText("먼저 [불러오기 / 새로고침]으로 현재 캐시를 조회하거나, [현재 캐시 스냅샷 저장]으로 기록을 만드세요.");
            return;
        }
        warmSqlPreview.setText(buildPrewarmSql(snap));
    }

    @NotNull
    private String buildPrewarmSql(@NotNull BufferCacheSnapshot snap) {
        String prewarmSchemaName = snap.pgPrewarmSchema == null ? "" : snap.pgPrewarmSchema.trim();
        if (prewarmSchemaName.isEmpty() && prewarmSchema != null) {
            prewarmSchemaName = prewarmSchema.trim();
        }
        String functionRef = prewarmSchemaName.isEmpty() ? "pg_prewarm" : PgDbaSql.quoteIdent(prewarmSchemaName) + ".pg_prewarm";
        StringBuilder sql = new StringBuilder();
        sql.append("-- pg_prewarm 캐시 워밍 SQL — 자동 실행하지 않았습니다. 업그레이드(승격) 후 SQL 에디터에서 검토한 뒤 직접 실행하세요.\n");
        sql.append("-- 스냅샷: ").append(formatStamp(snap.capturedAt)).append(" · DB ").append(snap.database)
            .append(" · 릴레이션 ").append(snap.relations.size()).append("개\n");
        if (!prewarmSchemaName.isEmpty()) {
            sql.append("-- pg_prewarm 설치 스키마: ").append(prewarmSchemaName).append(" → ").append(functionRef).append("(...) 로 호출\n");
        } else {
            sql.append("-- pg_prewarm 확장이 설치되어 있지 않습니다(또는 설치 스키마를 알 수 없음) — 먼저 SQL 에디터에서: CREATE EXTENSION IF NOT EXISTS pg_prewarm;\n");
        }
        sql.append("-- pg_prewarm 은 shared buffer 에 블록을 적재합니다. 전체를 한 번에 실행하면 I/O 부하가 크므로 시간을 두고 나눠 실행하세요.\n\n");
        int count = 0;
        for (RelationCacheEntry entry : snap.relations) {
            if (entry == null || entry.schema == null || entry.schema.isEmpty() || entry.relation == null || entry.relation.isEmpty()) {
                continue;
            }
            sql.append("SELECT ").append(functionRef).append("(").append(PgDbaSql.quoteLiteral(entry.qualifiedName()))
                .append("::regclass, 'buffer');\n");
            count++;
            if (count >= 300) {
                sql.append("-- ... (상위 300개까지만 포함)\n");
                break;
            }
        }
        if (count == 0) {
            sql.append("-- (스냅샷에 릴레이션이 없습니다)\n");
        }
        return sql.toString();
    }

    // ------------------------------------------------------------------ load

    @Override
    protected void loadData(@NotNull DBRProgressMonitor monitor, @NotNull PgDbaServerInfo info, @NotNull PgDbaLocalStore.IssuerConfig cfg)
        throws Exception
    {
        PgDbaTarget target = requireTarget();
        int timeoutMs = editor.getQueryTimeoutMs();
        List<HitRow> hitRows = new ArrayList<>();
        List<RelationCacheEntry> cacheRelations = new ArrayList<>();
        StringBuilder summary = new StringBuilder();

        BufferCacheSnapshot snap = new BufferCacheSnapshot();
        snap.capturedAt = PgDbaSql.nowIso();
        snap.database = target.database.getName();
        snap.serverVersion = info.serverVersion;
        snap.userName = info.userName;
        snap.roleLabel = info.getRoleLabel();
        String buffercacheSchemaName = "";
        String prewarmSchemaName = "";
        boolean buffercache = false;
        boolean prewarm = false;

        try (PgDbaQueryService.DbSession session = PgDbaQueryService.open(monitor, target.database, "버퍼 캐시")) {
            // extension installation schemas — extensions are usually installed in public, not pg_catalog
            try {
                PgDbaQueryService.Table ext = session.query(
                    "SELECT e.extname, n.nspname\n"
                        + "FROM pg_catalog.pg_extension e\n"
                        + "JOIN pg_catalog.pg_namespace n ON n.oid = e.extnamespace\n"
                        + "WHERE e.extname IN ('pg_buffercache', 'pg_prewarm')",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                for (int r = 0; r < ext.rowCount(); r++) {
                    String extname = ext.getString(r, "extname");
                    String nspname = ext.getString(r, "nspname");
                    if ("pg_buffercache".equals(extname)) {
                        buffercacheSchemaName = nspname;
                    } else if ("pg_prewarm".equals(extname)) {
                        prewarmSchemaName = nspname;
                    }
                }
            } catch (Exception e) {
                summary.append("확장 설치 스키마 조회 실패: ").append(e.getMessage()).append("\n");
            }
            boolean buffercacheInstalled = buffercacheSchemaName != null && !buffercacheSchemaName.isEmpty();
            boolean prewarmInstalled = prewarmSchemaName != null && !prewarmSchemaName.isEmpty();
            buffercache = buffercacheInstalled;
            prewarm = prewarmInstalled;
            snap.pgBuffercacheSchema = buffercacheSchemaName == null ? "" : buffercacheSchemaName;
            snap.pgPrewarmSchema = prewarmSchemaName == null ? "" : prewarmSchemaName;

            // buffer settings
            try {
                PgDbaQueryService.Table settings = session.query(
                    "SELECT current_setting('block_size')::bigint AS block_size,\n"
                        + "       current_setting('shared_buffers') AS shared_buffers",
                    PgDbaConstants.SHORT_QUERY_TIMEOUT_MS);
                if (settings.rowCount() > 0) {
                    long blockSize = settings.getLong(0, "block_size");
                    snap.blockSize = blockSize > 0 ? blockSize : 8192;
                    snap.sharedBuffers = settings.getString(0, "shared_buffers");
                }
            } catch (Exception e) {
                summary.append("버퍼 설정 조회 실패: ").append(e.getMessage()).append("\n");
            }
            snap.pgBuffercacheInstalled = buffercache;
            snap.pgPrewarmInstalled = prewarm;

            // DB-wide buffer cache hit ratio (pg_stat_database)
            try {
                PgDbaQueryService.Table dbStat = session.query(
                    "SELECT coalesce(blks_hit, 0) AS blks_hit, coalesce(blks_read, 0) AS blks_read,\n"
                        + "       CASE WHEN coalesce(blks_hit, 0) + coalesce(blks_read, 0) > 0\n"
                        + "            THEN round(100.0 * blks_hit / (blks_hit + blks_read), 2) ELSE NULL END AS hit_pct\n"
                        + "FROM pg_catalog.pg_stat_database\n"
                        + "WHERE datname = current_database()",
                    timeoutMs);
                if (dbStat.rowCount() > 0) {
                    snap.blksHit = dbStat.getLong(0, "blks_hit");
                    snap.blksRead = dbStat.getLong(0, "blks_read");
                    Double pct = pctOrNull(dbStat, 0, "hit_pct");
                    snap.dbHitRatioPct = pct == null ? -1 : pct;
                    summary.append("DB 전체 버퍼 캐시 히트율: ");
                    if (snap.dbHitRatioPct < 0) {
                        summary.append("계산 불가 (아직 blks_read·blks_hit 기록 없음)");
                    } else {
                        summary.append(String.format(Locale.ROOT, "%.2f%%", snap.dbHitRatioPct));
                    }
                    summary.append("  (blks_hit ").append(PgDbaSql.number(snap.blksHit))
                        .append(" / blks_read ").append(PgDbaSql.number(snap.blksRead)).append(")\n");
                }
            } catch (Exception e) {
                summary.append("pg_stat_database 히트율 조회 실패: ").append(e.getMessage()).append("\n");
            }

            // per-table buffer cache hit ratio (pg_statio_user_tables)
            try {
                PgDbaQueryService.Table hitTable = session.query(
                    "SELECT schemaname AS schema_name, relname AS table_name,\n"
                        + "       coalesce(heap_blks_read, 0) AS heap_read, coalesce(heap_blks_hit, 0) AS heap_hit,\n"
                        + "       CASE WHEN coalesce(heap_blks_read, 0) + coalesce(heap_blks_hit, 0) > 0\n"
                        + "            THEN round(100.0 * heap_blks_hit / (heap_blks_hit + heap_blks_read), 2) ELSE NULL END AS heap_hit_pct,\n"
                        + "       coalesce(idx_blks_read, 0) AS idx_read, coalesce(idx_blks_hit, 0) AS idx_hit,\n"
                        + "       CASE WHEN coalesce(idx_blks_read, 0) + coalesce(idx_blks_hit, 0) > 0\n"
                        + "            THEN round(100.0 * idx_blks_hit / (idx_blks_hit + idx_blks_read), 2) ELSE NULL END AS idx_hit_pct,\n"
                        + "       coalesce(heap_blks_read, 0) + coalesce(heap_blks_hit, 0)\n"
                        + "        + coalesce(idx_blks_read, 0) + coalesce(idx_blks_hit, 0)\n"
                        + "        + coalesce(toast_blks_read, 0) + coalesce(toast_blks_hit, 0) AS total_blocks,\n"
                        + "       CASE WHEN coalesce(heap_blks_read, 0) + coalesce(heap_blks_hit, 0)\n"
                        + "               + coalesce(idx_blks_read, 0) + coalesce(idx_blks_hit, 0)\n"
                        + "               + coalesce(toast_blks_read, 0) + coalesce(toast_blks_hit, 0) > 0\n"
                        + "            THEN round(100.0 * (coalesce(heap_blks_hit, 0) + coalesce(idx_blks_hit, 0) + coalesce(toast_blks_hit, 0))\n"
                        + "                 / (coalesce(heap_blks_read, 0) + coalesce(heap_blks_hit, 0)\n"
                        + "                    + coalesce(idx_blks_read, 0) + coalesce(idx_blks_hit, 0)\n"
                        + "                    + coalesce(toast_blks_read, 0) + coalesce(toast_blks_hit, 0)), 2) ELSE NULL END AS total_hit_pct\n"
                        + "FROM pg_catalog.pg_statio_user_tables\n"
                        + "ORDER BY total_blocks DESC, heap_blks_read DESC\n"
                        + "LIMIT 500",
                    timeoutMs);
                for (int r = 0; r < hitTable.rowCount(); r++) {
                    HitRow row = new HitRow();
                    row.schema = hitTable.getString(r, "schema_name");
                    row.table = hitTable.getString(r, "table_name");
                    row.heapRead = hitTable.getLong(r, "heap_read");
                    row.heapHit = hitTable.getLong(r, "heap_hit");
                    row.heapHitPct = pctOrNull(hitTable, r, "heap_hit_pct");
                    row.idxRead = hitTable.getLong(r, "idx_read");
                    row.idxHit = hitTable.getLong(r, "idx_hit");
                    row.idxHitPct = pctOrNull(hitTable, r, "idx_hit_pct");
                    row.totalHitPct = pctOrNull(hitTable, r, "total_hit_pct");
                    row.totalBlocks = hitTable.getLong(r, "total_blocks");
                    hitRows.add(row);
                }
                summary.append("테이블별 히트율: ").append(hitRows.size()).append("개 (pg_statio_user_tables)\n");
            } catch (Exception e) {
                summary.append("pg_statio_user_tables 히트율 조회 실패: ").append(e.getMessage()).append("\n");
            }

            // pg_buffercache occupancy
            if (buffercache) {
                try {
                    PgDbaQueryService.Table total = session.query(
                        "SELECT count(*) AS total_buffers,\n"
                            + "       count(*) FILTER (WHERE reldatabase IN (0, (SELECT oid FROM pg_catalog.pg_database WHERE datname = current_database()))) AS db_buffers\n"
                            + "FROM " + PgDbaSql.quoteIdent(buffercacheSchemaName) + ".pg_buffercache",
                        timeoutMs);
                    if (total.rowCount() > 0) {
                        snap.totalBuffers = total.getLong(0, "total_buffers");
                        snap.dbBuffers = total.getLong(0, "db_buffers");
                    }
                } catch (Exception e) {
                    summary.append("pg_buffercache 전체 건수 조회 실패: ").append(e.getMessage()).append("\n");
                }
                try {
                    PgDbaQueryService.Table rels = session.query(
                        "SELECT n.nspname AS schema_name, c.relname AS relation_name, c.relkind::text AS relkind,\n"
                            + "       count(*) AS buffers\n"
                            + "FROM " + PgDbaSql.quoteIdent(buffercacheSchemaName) + ".pg_buffercache b\n"
                            + "JOIN pg_catalog.pg_class c ON b.relfilenode = pg_catalog.pg_relation_filenode(c.oid)\n"
                            + "  AND b.reldatabase IN (0, (SELECT oid FROM pg_catalog.pg_database WHERE datname = current_database()))\n"
                            + "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
                            + "WHERE c.relkind IN ('r', 'm', 'p', 'i')\n"
                            + "  AND n.nspname NOT IN ('pg_catalog', 'information_schema')\n"
                            + "  AND n.nspname !~ '^pg_toast'\n"
                            + "GROUP BY n.nspname, c.relname, c.relkind\n"
                            + "ORDER BY buffers DESC\n"
                            + "LIMIT 200",
                        timeoutMs);
                    long dbBuffers = snap.dbBuffers > 0 ? snap.dbBuffers : snap.totalBuffers;
                    for (int r = 0; r < rels.rowCount(); r++) {
                        RelationCacheEntry entry = new RelationCacheEntry();
                        entry.schema = rels.getString(r, "schema_name");
                        entry.relation = rels.getString(r, "relation_name");
                        entry.relkind = rels.getString(r, "relkind");
                        entry.buffers = rels.getLong(r, "buffers");
                        entry.bytes = entry.buffers * snap.blockSize;
                        entry.pct = dbBuffers > 0 ? 100.0 * entry.buffers / dbBuffers : 0;
                        cacheRelations.add(entry);
                    }
                    summary.append("pg_buffercache (스키마 ").append(buffercacheSchemaName).append("): 공유 버퍼 ").append(PgDbaSql.number(snap.totalBuffers))
                        .append("개 중 현재 DB ").append(PgDbaSql.number(dbBuffers)).append("개 · 상위 릴레이션 ")
                        .append(cacheRelations.size()).append("개\n");
                } catch (Exception e) {
                    summary.append("pg_buffercache 점유 조회 실패 (권한 부족이면 pg_monitor/superuser 권한 필요): ").append(e.getMessage()).append("\n");
                }
            } else {
                summary.append("pg_buffercache 확장이 설치되어 있지 않습니다 — SQL 에디터에서 CREATE EXTENSION pg_buffercache; 를 실행한 뒤 다시 조회하세요.\n");
            }
            if (info.inRecovery) {
                summary.append("Reader(복구 중) 연결 — 리더 인스턴스의 버퍼 캐시 기준입니다.\n");
            }
        }

        snap.relations = new ArrayList<>(cacheRelations);
        synchronized (this) {
            this.currentSnapshot = snap;
            this.loadedHitRows = hitRows;
            this.loadedRelations = cacheRelations;
            this.hasBuffercache = buffercache;
            this.hasPrewarm = prewarm;
            this.buffercacheSchema = buffercacheSchemaName;
            this.prewarmSchema = prewarmSchemaName;
            this.infoText = summary.toString().trim();
        }
    }

    @Override
    protected void applyData() {
        BufferCacheSnapshot snap = currentSnapshot;
        displayedSnapshot = snap;
        if (infoLabel != null && !infoLabel.isDisposed()) {
            infoLabel.setText(infoText);
            infoLabel.getParent().layout(true, true);
        }
        fillHitTable(loadedHitRows);
        fillBufferTable(loadedRelations);
        updateBufferSummary();
        updatingSnapshotCombo = true;
        try {
            refreshSnapshotCombo(null);
        } finally {
            updatingSnapshotCombo = false;
        }
        updatePrewarmStatus();
        updateSnapshotInfo();
        updateWarmSql();
        setStatus((hasBuffercache
            ? "pg_buffercache" + (buffercacheSchema == null || buffercacheSchema.isEmpty() ? "" : " (스키마 " + buffercacheSchema + ")")
                + " 릴레이션 " + loadedRelations.size() + "개"
            : "pg_buffercache 확장 미설치")
            + " · 테이블 히트율 " + loadedHitRows.size() + "개 · 갱신 " + PgDbaSql.nowText(), false);
    }

    @Override
    protected void onTargetReset() {
        synchronized (this) {
            this.currentSnapshot = null;
            this.loadedHitRows = new ArrayList<>();
            this.loadedRelations = new ArrayList<>();
            this.infoText = "";
            this.hasBuffercache = false;
            this.hasPrewarm = false;
            this.buffercacheSchema = "";
            this.prewarmSchema = "";
        }
        displayedSnapshot = null;
        snapshotFiles.clear();
        if (infoLabel != null && !infoLabel.isDisposed()) {
            infoLabel.setText(IDLE_STATUS);
        }
        if (hitTable != null && !hitTable.isDisposed()) {
            hitTable.removeAll();
        }
        if (bufferTable != null && !bufferTable.isDisposed()) {
            bufferTable.removeAll();
        }
        if (snapshotCombo != null && !snapshotCombo.isDisposed()) {
            updatingSnapshotCombo = true;
            try {
                snapshotCombo.removeAll();
            } finally {
                updatingSnapshotCombo = false;
            }
        }
        updateBufferSummary();
        updatePrewarmStatus();
        updateSnapshotInfo();
        updateWarmSql();
    }

    // ---------------------------------------------------------------- helpers

    @NotNull
    private String currentDatabaseName() {
        PgDbaTarget target = editor.getTarget();
        if (target != null && target.database != null) {
            return target.database.getName();
        }
        BufferCacheSnapshot snap = currentSnapshot;
        return snap == null || snap.database == null ? "" : snap.database;
    }

    @Nullable
    private static BufferCacheSnapshot readSnapshot(@NotNull Path file) {
        String json = PgDbaLocalStore.readText(file);
        if (json == null) {
            return null;
        }
        return PgDbaLocalStore.fromJson(json, BufferCacheSnapshot.class);
    }

    @NotNull
    private static String describeSnapshotFile(@NotNull Path file) {
        BufferCacheSnapshot snap = readSnapshot(file);
        String label = extractStamp(file) + " · " + file.getFileName();
        if (snap != null) {
            label = extractStamp(file) + " · 릴레이션 " + snap.relations.size() + "개 · DB " + PgDbaSql.number(snap.dbBuffers) + " 블록";
        }
        return label;
    }

    @NotNull
    private static String extractStamp(@NotNull Path file) {
        String name = file.getFileName().toString();
        if (name.endsWith(".json")) {
            name = name.substring(0, name.length() - 5);
        }
        Matcher matcher = STAMP_PATTERN.matcher(name);
        if (matcher.find()) {
            return matcher.group(1) + "-" + matcher.group(2) + "-" + matcher.group(3)
                + " " + matcher.group(4) + ":" + matcher.group(5) + ":" + matcher.group(6);
        }
        return name;
    }

    @NotNull
    private static String formatStamp(@Nullable String iso) {
        if (iso == null || iso.isEmpty()) {
            return "-";
        }
        return PgDbaSql.truncate(iso.replace('T', ' '), 19);
    }

    @NotNull
    private static String relkindLabel(@Nullable String relkind) {
        String kind = relkind == null ? "" : relkind;
        return switch (kind) {
            case "r" -> "테이블";
            case "p" -> "파티션 테이블";
            case "m" -> "머티리얼라이즈드 뷰";
            case "i" -> "인덱스";
            case "t" -> "TOAST";
            case "S" -> "시퀀스";
            default -> kind.isEmpty() ? "-" : kind;
        };
    }

    @Nullable
    private static Double pctOrNull(@NotNull PgDbaQueryService.Table table, int row, @NotNull String column) {
        Object value = table.get(row, column);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @NotNull
    private static String pctText(@Nullable Double value) {
        if (value == null) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.2f%%", value);
    }
}
