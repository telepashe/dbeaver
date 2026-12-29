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
import org.jkiss.dbeaver.DBDatabaseException;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreForceRefreshSupport;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreMaterializedView;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedure;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedureKind;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSchema;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTable;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTableBase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreViewBase;
import org.jkiss.dbeaver.model.exec.DBCExecutionPurpose;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCPreparedStatement;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCResultSet;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCSession;
import org.jkiss.dbeaver.model.impl.jdbc.JDBCUtils;
import org.jkiss.dbeaver.model.runtime.AbstractJob;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.dialogs.BaseDialog;
import org.jkiss.utils.CommonUtils;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private final Map<Long, SearchItem> itemsByOid = new HashMap<>();

    private Text filterText;
    private Table resultTable;
    private Label statusLabel;
    private volatile boolean loading;
    private AbstractJob loadJob;
    private AbstractJob catalogJob;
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
        filterText.addModifyListener(e -> {
            applyFilter();
            scheduleCatalogSearch();
        });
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
        AbstractJob searchJob = catalogJob;
        if (searchJob != null) {
            searchJob.cancel();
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
                            scheduleCatalogSearch();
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
            if (item == null) {
                continue;
            }
            if (item.objectId > 0) {
                SearchItem existing = itemsByOid.get(item.objectId);
                if (existing != null) {
                    // Same object with a newer object instance after a schema refresh
                    existing.object = object;
                    continue;
                }
                itemsByOid.put(item.objectId, item);
            }
            items.add(item);
            added = true;
        }
        if (added && statusLabel != null && !statusLabel.isDisposed()) {
            updateStatus(items.size());
        }
    }

    private static long getObjectId(@NotNull DBSObject object) {
        if (object instanceof PostgreTableBase table) {
            return table.getObjectId();
        }
        if (object instanceof PostgreProcedure procedure) {
            return procedure.getObjectId();
        }
        return 0L;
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
        return new SearchItem(schema, object, displayName, typeName, getObjectId(object));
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

    /**
     * Searches the live PostgreSQL catalog for objects matching the current filter text. When the catalog returns an
     * object that is missing from the in-memory model caches (for example a table created by a DDL statement executed
     * just now), only the owning schema is reloaded and the fresh objects are merged into the result list.
     */
    private void scheduleCatalogSearch() {
        if (closed || loading || filterText == null || filterText.isDisposed()) {
            return;
        }
        AbstractJob previous = catalogJob;
        if (previous != null) {
            previous.cancel();
        }
        catalogJob = null;
        String query = filterText.getText().trim();
        if (query.isEmpty()) {
            return;
        }
        List<String> patterns = new ArrayList<>();
        for (String rawToken : query.toLowerCase(Locale.ROOT).split("\\s+")) {
            String token = rawToken;
            int paren = token.indexOf('(');
            if (paren > 0) {
                token = token.substring(0, paren);
            }
            if (token.isEmpty()) {
                continue;
            }
            patterns.add("%" + escapeLikePattern(token) + "%");
        }
        if (patterns.isEmpty()) {
            return;
        }
        Set<Long> knownOids = new HashSet<>(itemsByOid.keySet());
        AbstractJob job = new AbstractJob("Searching PostgreSQL catalog") {
            @NotNull
            @Override
            protected IStatus run(@NotNull DBRProgressMonitor monitor) {
                try {
                    List<CatalogHit> hits = searchCatalog(monitor, patterns);
                    if (hits.isEmpty() || monitor.isCanceled() || closed) {
                        return Status.OK_STATUS;
                    }
                    Set<String> schemasWithNewObjects = new LinkedHashSet<>();
                    for (CatalogHit hit : hits) {
                        if (!knownOids.contains(hit.objectId)) {
                            schemasWithNewObjects.add(hit.schemaName);
                        }
                    }
                    if (schemasWithNewObjects.isEmpty()) {
                        return Status.OK_STATUS;
                    }
                    Collection<PostgreSchema> schemas = database.getSchemas(monitor);
                    List<PostgreSchema> targets = new ArrayList<>();
                    for (PostgreSchema schema : schemas) {
                        if (schemasWithNewObjects.contains(schema.getName()) && isSearchableSchema(schema)) {
                            targets.add(schema);
                        }
                    }
                    for (PostgreSchema schema : targets) {
                        if (monitor.isCanceled() || closed) {
                            return Status.OK_STATUS;
                        }
                        try {
                            PostgreForceRefreshSupport.forceRefresh(monitor, schema);
                        } catch (DBException | RuntimeException e) {
                            log.debug("Error refreshing schema '" + schema.getName() + "' after quick search catalog hit", e);
                            try {
                                schema.refreshObject(monitor);
                            } catch (DBException | RuntimeException e2) {
                                log.debug("Error refreshing schema '" + schema.getName() + "'", e2);
                            }
                        }
                        List<DBSObject> loaded = new ArrayList<>();
                        try {
                            loaded.addAll(schema.getTableCache().getAllObjects(monitor, schema));
                            loaded.addAll(schema.getProceduresCache().getAllObjects(monitor, schema));
                        } catch (DBException | RuntimeException e) {
                            log.debug("Error loading objects of schema '" + schema.getName() + "'", e);
                        }
                        String schemaName = schema.getName();
                        if (!loaded.isEmpty()) {
                            UIUtils.syncExec(() -> {
                                if (!closed && resultTable != null && !resultTable.isDisposed()) {
                                    replaceSchemaItems(schemaName, loaded);
                                    applyFilter();
                                }
                            });
                        }
                    }
                } catch (DBException | RuntimeException e) {
                    log.debug("Error searching PostgreSQL catalog", e);
                }
                return Status.OK_STATUS;
            }
        };
        job.setUser(false);
        job.setSystem(true);
        catalogJob = job;
        job.schedule();
    }

    private void replaceSchemaItems(@NotNull String schemaName, @NotNull List<DBSObject> loaded) {
        Iterator<SearchItem> iterator = items.iterator();
        while (iterator.hasNext()) {
            SearchItem item = iterator.next();
            if (item.schemaName.equals(schemaName)) {
                iterator.remove();
                if (item.objectId > 0) {
                    itemsByOid.remove(item.objectId, item);
                }
                indexedObjects.remove(item.object);
            }
        }
        addObjects(loaded);
    }

    @NotNull
    private List<CatalogHit> searchCatalog(@NotNull DBRProgressMonitor monitor, @NotNull List<String> patterns)
        throws DBException {
        StringBuilder tokenConditionRel = new StringBuilder();
        StringBuilder tokenConditionProc = new StringBuilder();
        for (int i = 0; i < patterns.size(); i++) {
            tokenConditionRel.append(" AND lower(n.nspname || '.' || c.relname) LIKE ? ESCAPE '\\'");
            tokenConditionProc.append(" AND lower(n.nspname || '.' || p.proname) LIKE ? ESCAPE '\\'");
        }
        String sql = "SELECT x.schema_name, x.object_name, x.object_id, x.kind FROM ("
            + " SELECT n.nspname AS schema_name, c.relname AS object_name, c.oid AS object_id,"
            + "        CASE c.relkind WHEN 'm' THEN 'MATERIALIZED VIEW' WHEN 'v' THEN 'VIEW' ELSE 'TABLE' END AS kind"
            + "   FROM pg_catalog.pg_class c"
            + "   JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace"
            + "  WHERE c.relkind IN ('r', 'p', 'v', 'm', 'f')"
            + "    AND n.nspname NOT IN ('pg_catalog', 'information_schema')"
            + "    AND n.nspname NOT LIKE 'pg\\_toast%'"
            + "    AND n.nspname NOT LIKE 'pg\\_temp%'"
            + tokenConditionRel
            + "  UNION ALL"
            + "  SELECT n.nspname, p.proname, p.oid,"
            + "         CASE p.prokind WHEN 'p' THEN 'PROCEDURE' ELSE 'FUNCTION' END"
            + "    FROM pg_catalog.pg_proc p"
            + "    JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace"
            + "   WHERE n.nspname NOT IN ('pg_catalog', 'information_schema')"
            + "     AND n.nspname NOT LIKE 'pg\\_toast%'"
            + "     AND n.nspname NOT LIKE 'pg\\_temp%'"
            + tokenConditionProc
            + ") x ORDER BY x.schema_name, x.object_name LIMIT 200";
        List<CatalogHit> hits = new ArrayList<>();
        try (JDBCSession session = database.getMetaContext().openSession(monitor, DBCExecutionPurpose.META, "Search PostgreSQL catalog")) {
            try (JDBCPreparedStatement statement = session.prepareStatement(sql)) {
                int index = 1;
                for (String pattern : patterns) {
                    statement.setString(index++, pattern);
                }
                for (String pattern : patterns) {
                    statement.setString(index++, pattern);
                }
                try (JDBCResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        String schemaName = JDBCUtils.safeGetString(resultSet, "schema_name");
                        String objectName = JDBCUtils.safeGetString(resultSet, "object_name");
                        long objectId = JDBCUtils.safeGetLong(resultSet, "object_id");
                        if (!CommonUtils.isEmpty(schemaName) && !CommonUtils.isEmpty(objectName)) {
                            hits.add(new CatalogHit(objectId, schemaName, objectName));
                        }
                    }
                }
            }
        } catch (SQLException e) {
            throw new DBDatabaseException(e, database.getDataSource());
        }
        return hits;
    }

    @NotNull
    private static String escapeLikePattern(@NotNull String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || c == '%' || c == '_') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static final class CatalogHit {
        final long objectId;
        final String schemaName;
        final String objectName;

        CatalogHit(long objectId, @NotNull String schemaName, @NotNull String objectName) {
            this.objectId = objectId;
            this.schemaName = schemaName;
            this.objectName = objectName;
        }
    }

    private static final class SearchItem {
        private DBSObject object;
        private final long objectId;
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
            @NotNull String typeName,
            long objectId
        ) {
            this.object = object;
            this.objectId = objectId;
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
