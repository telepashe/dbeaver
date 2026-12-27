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

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSchema;
import org.jkiss.dbeaver.model.DBPContextProvider;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.app.DBPDataSourceRegistry;
import org.jkiss.dbeaver.model.app.DBPProject;
import org.jkiss.dbeaver.model.exec.DBCExecutionContext;
import org.jkiss.dbeaver.model.exec.DBCExecutionContextDefaults;
import org.jkiss.dbeaver.model.navigator.DBNDatabaseNode;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.navigator.NavigatorUtils;
import org.jkiss.dbeaver.ui.navigator.actions.NavigatorHandlerObjectBase;

import java.util.Collections;
import java.util.List;

/**
 * Handler for the PostgreSQL quick object search popup (Ctrl+P / Command+P).
 * <p>
 * Uses the active PostgreSQL data source (SQL editor context or navigator selection) and falls back to the
 * first connected registered PostgreSQL data source.
 */
public class PostgreQuickSearchHandler extends AbstractHandler {

    private static final Log log = Log.getLog(PostgreQuickSearchHandler.class);
    private static final String POSTGRES_PROVIDER_ID = "postgresql";

    @Override
    public Object execute(@NotNull ExecutionEvent event) throws ExecutionException {
        IWorkbenchPart activePart = HandlerUtil.getActivePart(event);
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        Shell shell = HandlerUtil.getActiveShell(event);

        PostgreDataSource dataSource = resolveDataSource(activePart, selection);
        if (dataSource == null) {
            String registeredName = findRegisteredPostgresDataSourceName();
            String message = registeredName != null
                ? "PostgreSQL 데이터소스 '" + registeredName + "'에 연결되어 있지 않습니다.\n연결을 연 뒤 다시 시도해 주세요."
                : "연결된 PostgreSQL 데이터소스가 없습니다.\nPostgreSQL 연결을 연 뒤 다시 시도해 주세요.";
            DBWorkbench.getPlatformUI().showError("PostgreSQL 빠른 객체 검색", message);
            return null;
        }

        PostgreDatabase database = resolveDatabase(dataSource, activePart);
        if (database == null) {
            DBWorkbench.getPlatformUI().showError(
                "PostgreSQL 빠른 객체 검색",
                "데이터베이스 '" + dataSource.getContainer().getName() + "'의 기본 데이터베이스에 연결할 수 없습니다.");
            return null;
        }
        String defaultSchemaName = resolveDefaultSchemaName(activePart);

        PostgreQuickSearchDialog dialog = new PostgreQuickSearchDialog(shell, dataSource, database, defaultSchemaName);
        if (dialog.open() == Window.OK) {
            DBSObject object = dialog.getSelectedObject();
            if (object != null) {
                openObject(object);
            }
        }
        return null;
    }

    @Nullable
    private static PostgreDataSource resolveDataSource(@Nullable IWorkbenchPart activePart, @Nullable ISelection selection) {
        // 1. Active part execution context (SQL editor, object editor, ...)
        if (activePart instanceof DBPContextProvider contextProvider) {
            DBCExecutionContext context = contextProvider.getExecutionContext();
            if (context != null && context.getDataSource() instanceof PostgreDataSource dataSource) {
                return dataSource;
            }
        }
        // 2. Database navigator selection
        if (selection != null && !selection.isEmpty()) {
            for (DBSObject object : NavigatorUtils.getSelectedObjects(selection)) {
                if (object.getDataSource() instanceof PostgreDataSource dataSource
                    && dataSource.getContainer().isConnected()) {
                    return dataSource;
                }
            }
        }
        // 3. First connected registered PostgreSQL data source
        for (DBPDataSourceContainer container : getRegisteredDataSources()) {
            if (container.isConnected() && container.getDataSource() instanceof PostgreDataSource dataSource) {
                return dataSource;
            }
        }
        return null;
    }

    @Nullable
    private static PostgreDatabase resolveDatabase(@NotNull PostgreDataSource dataSource, @Nullable IWorkbenchPart activePart) {
        if (activePart instanceof DBPContextProvider contextProvider) {
            DBCExecutionContext context = contextProvider.getExecutionContext();
            if (context != null && context.getDataSource() == dataSource) {
                DBCExecutionContextDefaults<?, ?> defaults = context.getContextDefaults();
                if (defaults != null && defaults.getDefaultCatalog() instanceof PostgreDatabase database) {
                    return database;
                }
            }
        }
        try {
            return dataSource.getDefaultInstance();
        } catch (RuntimeException e) {
            log.debug("Can't resolve default PostgreSQL database", e);
            return null;
        }
    }

    @Nullable
    private static String resolveDefaultSchemaName(@Nullable IWorkbenchPart activePart) {
        if (activePart instanceof DBPContextProvider contextProvider) {
            DBCExecutionContext context = contextProvider.getExecutionContext();
            if (context != null) {
                DBCExecutionContextDefaults<?, ?> defaults = context.getContextDefaults();
                if (defaults != null && defaults.getDefaultSchema() instanceof PostgreSchema schema) {
                    return schema.getName();
                }
            }
        }
        return null;
    }

    @NotNull
    private static List<? extends DBPDataSourceContainer> getRegisteredDataSources() {
        DBPProject project = DBWorkbench.getPlatform().getWorkspace().getActiveProject();
        if (project == null) {
            return Collections.emptyList();
        }
        DBPDataSourceRegistry registry = project.getDataSourceRegistry();
        if (registry == null) {
            return Collections.emptyList();
        }
        List<? extends DBPDataSourceContainer> dataSources = registry.getDataSources();
        return dataSources == null ? Collections.emptyList() : dataSources;
    }

    @Nullable
    private static String findRegisteredPostgresDataSourceName() {
        for (DBPDataSourceContainer container : getRegisteredDataSources()) {
            if (container.getDriver() != null && POSTGRES_PROVIDER_ID.equals(container.getDriver().getProviderId())) {
                return container.getName();
            }
        }
        return null;
    }

    private static void openObject(@NotNull DBSObject object) {
        DBNDatabaseNode node = NavigatorHandlerObjectBase.getNodeByObject(object);
        if (node != null) {
            DBWorkbench.getPlatformUI().openEntityEditor(node, null);
        } else {
            DBWorkbench.getPlatformUI().openEntityEditor(object);
        }
    }
}
