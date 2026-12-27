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
package org.jkiss.dbeaver.ext.postgresql.ui.search;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.KeyAdapter;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreMaterializedView;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedure;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedureKind;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSchema;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTable;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTableBase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreViewBase;
import org.jkiss.dbeaver.model.runtime.AbstractJob;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.dialogs.BaseDialog;
import org.jkiss.utils.CommonUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Quick object search popup for PostgreSQL.
 * <p>
 * Lists tables, views, materialized views, functions and procedures of the current database, filters them
 * instantly by "schema.object" (case-insensitive, space-separated tokens) and opens the selected object editor.
 * Cached schema objects are shown immediately and not yet loaded schemas are read in a background job.
 */
public class PostgreQuickSearchDialog extends BaseDialog {

    private static final Log log = Log.getLog(PostgreQuickSearchDialog.class);

    private static final int MAX_RESULTS = 200;

    private final PostgreDataSource dataSource;
    private final PostgreDatabase database;
    @Nullable
    private final String defaultSchemaName;

    private final List<SearchItem> items = new ArrayList<>();
    private final Set<DBSObject> indexedObjects = Collections.newSetFromMap(new IdentityHashMap<>());

    private Text filterText;
    private Table resultTable;
    private Label statusLabel;
    private volatile boolean loading;
    private AbstractJob loadJob;
    private volatile boolean closed;
    private List<SearchItem> visibleItems = Collections.emptyList();
    @Nullable
    private SearchItem selectedItem;

    public PostgreQuickSearchDialog(
        @NotNull Shell parentShell,
        @NotNull PostgreDataSource dataSource,
        @NotNull PostgreDatabase database,
        @Nullable String defaultSchemaName
    ) {
        super(parentShell, "PostgreSQL 빠른 객체 검색 - " + dataSource.getContainer().getName() + " / " + database.getName(), null);
        this.dataSource = dataSource;
        this.database = database;
        this.defaultSchemaName = defaultSchemaName;
    }

    @NotNull
    public PostgreDataSource getDataSource() {
        return dataSource;
    }

    @Nullable
    public DBSObject getSelectedObject() {
        return selectedItem == null ? null : selectedItem.object;
    }

    @Override
    protected Point getInitialSize() {
        Point computed = super.getInitialSize();
        return new Point(Math.max(computed.x, 760), Math.max(computed.y, 520));
    }

    @Override
    protected void createButtonsForButtonBar(@NotNull Composite parent) {
        // Popup has no buttons: Enter/double click opens the object, Esc closes the dialog.
    }

    @Override
    @NotNull
    protected Composite createDialogArea(@NotNull Composite parent) {
        Composite area = super.createDialogArea(parent);
        GridData gridData = new GridData(GridData.FILL_BOTH);
        gridData.widthHint = 700;
        gridData.heightHint = 420;
        area.setLayoutData(gridData);

        filterText = new Text(area, SWT.SINGLE | SWT.BORDER | SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        filterText.setMessage("스키마.객체명 또는 이름 일부 (예: public.orders, user)");
        filterText.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        filterText.addModifyListener(e -> applyFilter());
        filterText.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.keyCode == SWT.ARROW_DOWN) {
                    moveSelection(1);
                    e.doit = false;
                } else if (e.keyCode == SWT.ARROW_UP) {
                    moveSelection(-1);
                    e.doit = false;
                } else if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
                    openSelectedItem();
                    e.doit = false;
                } else if (e.keyCode == SWT.ESC) {
                    cancelPressed();
                    e.doit = false;
                }
            }
        });

        statusLabel = new Label(area, SWT.NONE);
        statusLabel.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        statusLabel.setText("객체 목록을 준비하는 중...");

        resultTable = new Table(area, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        resultTable.setLayoutData(new GridData(GridData.FILL_BOTH));
        resultTable.setHeaderVisible(true);
        resultTable.setLinesVisible(true);
        TableColumn schemaColumn = UIUtils.createTableColumn(resultTable, SWT.LEFT, "스키마");
        schemaColumn.setWidth(150);
        TableColumn nameColumn = UIUtils.createTableColumn(resultTable, SWT.LEFT, "이름");
        nameColumn.setWidth(370);
        TableColumn typeColumn = UIUtils.createTableColumn(resultTable, SWT.LEFT, "종류");
        typeColumn.setWidth(120);
        resultTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseDoubleClick(MouseEvent e) {
                openSelectedItem();
            }
        });
        resultTable.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
                    openSelectedItem();
                    e.doit = false;
                } else if (e.keyCode == SWT.ESC) {
                    cancelPressed();
                    e.doit = false;
                }
            }
        });

        // Cached schema objects are available immediately
        collectCachedObjects();
        applyFilter();
        filterText.setFocus();

        scheduleLoadJob();
        return area;
    }

    @Override
    public boolean close() {
        closed = true;
        AbstractJob job = loadJob;
        if (job != null) {
            job.cancel();
        }
        return super.close();
    }

    private void collectCachedObjects() {
        List<DBSObject> cached = new ArrayList<>();
        for (PostgreSchema schema : database.schemaCache.getCachedObjects()) {
            if (!isSearchableSchema(schema)) {
                continue;
            }
            for (PostgreTableBase table : schema.getTableCache().getCachedObjects()) {
                cached.add(table);
            }
            for (PostgreProcedure procedure : schema.getProceduresCache().getCachedObjects()) {
                cached.add(procedure);
            }
        }
        addObjects(cached);
    }

    private void scheduleLoadJob() {
        loading = true;
        AbstractJob job = new AbstractJob("Loading PostgreSQL objects") {
            @NotNull
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                try {
                    List<PostgreSchema> schemas = new ArrayList<>(database.getSchemas(monitor));
                    schemas.sort(Comparator.comparing(PostgreSchema::getName, String.CASE_INSENSITIVE_ORDER));
                    for (PostgreSchema schema : schemas) {
                        if (monitor.isCanceled() || closed) {
                            break;
                        }
                        if (!isSearchableSchema(schema)) {
                            continue;
                        }
                        List<DBSObject> loaded = new ArrayList<>();
                        try {
                            for (PostgreTableBase table : schema.getTableCache().getAllObjects(monitor, schema)) {
                                loaded.add(table);
                            }
                            for (PostgreProcedure procedure : schema.getProceduresCache().getAllObjects(monitor, schema)) {
                                loaded.add(procedure);
                            }
                        } catch (DBException | RuntimeException e) {
                            log.debug("Error loading objects of schema '" + schema.getName() + "'", e);
                        }
                        if (!loaded.isEmpty()) {
                            UIUtils.syncExec(() -> {
                                if (!closed && resultTable != null && !resultTable.isDisposed()) {
                                    addObjects(loaded);
                                    applyFilter();
                                }
                            });
                        }
                    }
                } catch (DBException | RuntimeException e) {
                    log.debug("Error loading PostgreSQL schemas", e);
                } finally {
                    loading = false;
                    UIUtils.syncExec(() -> {
                        if (!closed && resultTable != null && !resultTable.isDisposed()) {
                            applyFilter();
                        }
                    });
                }
                return Status.OK_STATUS;
            }
        };
        job.setUser(false);
        job.setSystem(true);
        loadJob = job;
        job.schedule();
    }

    private void addObjects(@NotNull List<DBSObject> objects) {
        boolean added = false;
        for (DBSObject object : objects) {
            if (!indexedObjects.add(object)) {
                continue;
            }
            SearchItem item = createSearchItem(object);
            if (item != null) {
                items.add(item);
                added = true;
            }
        }
        if (added && statusLabel != null && !statusLabel.isDisposed()) {
            updateStatus(items.size());
        }
    }

    @Nullable
    private static SearchItem createSearchItem(@NotNull DBSObject object) {
        String typeName;
        String displayName;
        PostgreSchema schema;
        if (object instanceof PostgreMaterializedView view) {
            typeName = "MATERIALIZED VIEW";
            displayName = view.getName();
            schema = view.getSchema();
        } else if (object instanceof PostgreViewBase view) {
            typeName = "VIEW";
            displayName = view.getName();
            schema = view.getSchema();
        } else if (object instanceof PostgreTable table) {
            typeName = "TABLE";
            displayName = table.getName();
            schema = table.getSchema();
        } else if (object instanceof PostgreProcedure procedure) {
            PostgreProcedureKind kind = procedure.getKind();
            typeName = kind == null ? "FUNCTION" : kind.getName().toUpperCase(Locale.ROOT);
            displayName = procedure.getOverloadedName();
            if (CommonUtils.isEmpty(displayName)) {
                displayName = procedure.getName();
            }
            schema = procedure.getSchema();
        } else {
            // Sequences and other relation kinds are not part of the quick search
            return null;
        }
        if (schema == null || CommonUtils.isEmpty(object.getName())) {
            return null;
        }
        return new SearchItem(schema, object, displayName, typeName);
    }

    private static boolean isSearchableSchema(@NotNull PostgreSchema schema) {
        return !schema.isSystem() && !schema.isUtility();
    }

    private void applyFilter() {
        if (closed || resultTable == null || resultTable.isDisposed()) {
            return;
        }
        String query = filterText.getText().trim().toLowerCase(Locale.ROOT);
        String[] tokens = query.isEmpty() ? new String[0] : query.split("\\s+");

        List<SearchItem> matched = new ArrayList<>();
        for (SearchItem item : items) {
            if (matches(item, tokens)) {
                matched.add(item);
            }
        }
        matched.sort(createComparator(query));

        int total = matched.size();
        if (matched.size() > MAX_RESULTS) {
            matched = new ArrayList<>(matched.subList(0, MAX_RESULTS));
        }
        visibleItems = matched;

        resultTable.setRedraw(false);
        try {
            resultTable.removeAll();
            for (SearchItem item : visibleItems) {
                TableItem tableItem = new TableItem(resultTable, SWT.NONE);
                tableItem.setText(0, item.schemaName);
                tableItem.setText(1, item.displayName);
                tableItem.setText(2, item.typeName);
                tableItem.setData(item);
            }
            if (!visibleItems.isEmpty()) {
                resultTable.setSelection(0);
            }
        } finally {
            resultTable.setRedraw(true);
        }
        updateStatus(total);
    }

    private static boolean matches(@NotNull SearchItem item, @NotNull String[] tokens) {
        for (String token : tokens) {
            if (!item.searchText.contains(token)) {
                return false;
            }
        }
        return true;
    }

    @NotNull
    private Comparator<SearchItem> createComparator(@NotNull String query) {
        return (o1, o2) -> {
            int rank = Integer.compare(getRank(o1, query), getRank(o2, query));
            if (rank != 0) {
                return rank;
            }
            boolean o1Default = isDefaultSchema(o1);
            boolean o2Default = isDefaultSchema(o2);
            if (o1Default != o2Default) {
                return o1Default ? -1 : 1;
            }
            int schemaCompare = o1.schemaName.compareToIgnoreCase(o2.schemaName);
            if (schemaCompare != 0) {
                return schemaCompare;
            }
            int nameCompare = o1.displayName.compareToIgnoreCase(o2.displayName);
            if (nameCompare != 0) {
                return nameCompare;
            }
            return o1.typeName.compareTo(o2.typeName);
        };
    }

    private boolean isDefaultSchema(@NotNull SearchItem item) {
        return defaultSchemaName != null && defaultSchemaName.equalsIgnoreCase(item.schemaName);
    }

    private static int getRank(@NotNull SearchItem item, @NotNull String query) {
        if (query.isEmpty()) {
            return 0;
        }
        if (item.lowerName.startsWith(query) || item.lowerDisplayName.startsWith(query)) {
            return 0;
        }
        if (item.lowerName.contains(query) || item.lowerDisplayName.contains(query)) {
            return 1;
        }
        if (item.searchText.contains(query)) {
            return 2;
        }
        return 3;
    }

    private void updateStatus(int total) {
        if (statusLabel == null || statusLabel.isDisposed()) {
            return;
        }
        if (items.isEmpty()) {
            statusLabel.setText(loading ? "스키마 정보를 불러오는 중..." : "표시할 객체가 없습니다.");
            return;
        }
        StringBuilder sb = new StringBuilder();
        if (total == 0) {
            sb.append("일치하는 객체가 없습니다.");
        } else {
            sb.append("결과 ").append(total).append("건");
            if (total > MAX_RESULTS) {
                sb.append(" (상위 ").append(MAX_RESULTS).append("건 표시)");
            }
        }
        if (loading) {
            sb.append("  ·  불러오는 중... (현재 ").append(items.size()).append("개 객체)");
        }
        sb.append("  ·  Enter 열기 / Esc 닫기");
        statusLabel.setText(sb.toString());
    }

    private void moveSelection(int delta) {
        if (resultTable == null || resultTable.isDisposed()) {
            return;
        }
        int count = resultTable.getItemCount();
        if (count == 0) {
            return;
        }
        int index = resultTable.getSelectionIndex();
        if (index < 0) {
            index = delta > 0 ? 0 : count - 1;
        } else {
            index = Math.max(0, Math.min(count - 1, index + delta));
        }
        resultTable.setSelection(index);
        resultTable.showSelection();
    }

    private void openSelectedItem() {
        if (resultTable == null || resultTable.isDisposed() || visibleItems.isEmpty()) {
            return;
        }
        int index = resultTable.getSelectionIndex();
        if (index < 0) {
            index = 0;
        }
        if (index >= visibleItems.size()) {
            index = visibleItems.size() - 1;
        }
        selectedItem = visibleItems.get(index);
        okPressed();
    }

    private static final class SearchItem {
        private final DBSObject object;
        private final String schemaName;
        private final String displayName;
        private final String typeName;
        private final String lowerName;
        private final String lowerDisplayName;
        private final String searchText;

        private SearchItem(
            @NotNull PostgreSchema schema,
            @NotNull DBSObject object,
            @NotNull String displayName,
            @NotNull String typeName
        ) {
            this.object = object;
            this.schemaName = schema.getName();
            this.displayName = displayName;
            this.typeName = typeName;
            String name = CommonUtils.notEmpty(object.getName());
            this.lowerName = name.toLowerCase(Locale.ROOT);
            this.lowerDisplayName = displayName.toLowerCase(Locale.ROOT);
            this.searchText = (this.schemaName + "." + name + " " + displayName).toLowerCase(Locale.ROOT);
        }
    }
}
