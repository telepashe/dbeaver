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

import org.eclipse.jface.viewers.ISelection;
import org.eclipse.ui.IWorkbenchPart;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSchema;
import org.jkiss.dbeaver.model.DBUtils;
import org.jkiss.dbeaver.model.DBPContextProvider;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.app.DBPDataSourceRegistry;
import org.jkiss.dbeaver.model.app.DBPProject;
import org.jkiss.dbeaver.model.app.DBPWorkspace;
import org.jkiss.dbeaver.model.exec.DBCExecutionContext;
import org.jkiss.dbeaver.model.exec.DBCExecutionContextDefaults;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.navigator.NavigatorUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolved PostgreSQL target (data source + database + default schema) for PG DBA tools.
 */
public final class PgDbaTarget {

    private static final Log log = Log.getLog(PgDbaTarget.class);
    public static final String POSTGRES_PROVIDER_ID = "postgresql";

    public final PostgreDataSource dataSource;
    public final PostgreDatabase database;
    @Nullable
    public final String defaultSchema;

    private PgDbaTarget(@NotNull PostgreDataSource dataSource, @NotNull PostgreDatabase database, @Nullable String defaultSchema) {
        this.dataSource = dataSource;
        this.database = database;
        this.defaultSchema = defaultSchema;
    }

    @NotNull
    public static PgDbaTarget of(@NotNull PostgreDataSource dataSource, @NotNull PostgreDatabase database, @Nullable String defaultSchema) {
        return new PgDbaTarget(dataSource, database, defaultSchema);
    }

    @Nullable
    public static PgDbaTarget fromContext(@Nullable DBCExecutionContext context) {
        if (context == null || !(context.getDataSource() instanceof PostgreDataSource dataSource)) {
            return null;
        }
        PostgreDatabase database = null;
        String schemaName = null;
        try {
            DBCExecutionContextDefaults<?, ?> defaults = context.getContextDefaults();
            if (defaults != null) {
                if (defaults.getDefaultCatalog() instanceof PostgreDatabase db) {
                    database = db;
                }
                if (defaults.getDefaultSchema() instanceof PostgreSchema schema) {
                    schemaName = schema.getName();
                }
            }
        } catch (RuntimeException e) {
            log.debug("Can't resolve PostgreSQL context defaults", e);
        }
        if (database == null) {
            try {
                database = dataSource.getDefaultInstance();
            } catch (RuntimeException e) {
                log.debug("Can't resolve default PostgreSQL database", e);
                return null;
            }
        }
        return new PgDbaTarget(dataSource, database, schemaName);
    }

    @Nullable
    public static PgDbaTarget fromObject(@Nullable DBSObject object) {
        if (object == null) {
            return null;
        }
        if (object.getDataSource() instanceof PostgreDataSource dataSource) {
            PostgreDatabase database = null;
            DBSObject current = object;
            while (current != null && database == null) {
                if (current instanceof PostgreDatabase db) {
                    database = db;
                }
                current = current.getParentObject();
            }
            if (database == null) {
                try {
                    database = dataSource.getDefaultInstance();
                } catch (RuntimeException e) {
                    log.debug("Can't resolve default PostgreSQL database", e);
                    return null;
                }
            }
            return new PgDbaTarget(dataSource, database, null);
        }
        return null;
    }

    /**
     * Resolves the PostgreSQL target: active part context -> navigator selection -> first connected PostgreSQL data source.
     */
    @Nullable
    public static PgDbaTarget resolveActive(@Nullable IWorkbenchPart activePart, @Nullable ISelection selection) {
        if (activePart != null) {
            DBPContextProvider provider = DBUtils.getAdapter(DBPContextProvider.class, activePart);
            if (provider != null) {
                PgDbaTarget target = fromContext(provider.getExecutionContext());
                if (target != null) {
                    return target;
                }
            }
        }
        if (selection != null && !selection.isEmpty()) {
            for (DBSObject object : NavigatorUtils.getSelectedObjects(selection)) {
                PgDbaTarget target = fromObject(object);
                if (target != null) {
                    return target;
                }
            }
        }
        for (DBPDataSourceContainer container : listPostgresDataSourceContainers()) {
            if (container.isConnected() && container.getDataSource() instanceof PostgreDataSource dataSource) {
                try {
                    return new PgDbaTarget(dataSource, dataSource.getDefaultInstance(), null);
                } catch (RuntimeException e) {
                    log.debug("Can't resolve default instance of " + container.getName(), e);
                }
            }
        }
        return null;
    }

    /**
     * Lists all PostgreSQL data source containers of the workspace, including disconnected ones (so the dashboard
     * connection combo can list and connect them). Uses the project registry instead of a container's
     * {@code getDataSource()} instance, which is null while disconnected.
     */
    @NotNull
    public static List<DBPDataSourceContainer> listPostgresDataSourceContainers() {
        List<DBPDataSourceContainer> result = new ArrayList<>();
        try {
            DBPWorkspace workspace = DBWorkbench.getPlatform().getWorkspace();
            if (workspace == null) {
                return result;
            }
            List<DBPProject> projects = new ArrayList<>();
            DBPProject activeProject = workspace.getActiveProject();
            if (activeProject != null) {
                projects.add(activeProject);
            }
            List<? extends DBPProject> visibleProjects = workspace.getVisibleProjects();
            if (visibleProjects != null) {
                for (DBPProject project : visibleProjects) {
                    if (project != null && !projects.contains(project)) {
                        projects.add(project);
                    }
                }
            }
            for (DBPProject project : projects) {
                DBPDataSourceRegistry registry = project.getDataSourceRegistry();
                if (registry == null) {
                    continue;
                }
                List<? extends DBPDataSourceContainer> containers = registry.getDataSources();
                if (containers == null) {
                    continue;
                }
                for (DBPDataSourceContainer container : containers) {
                    if (container.getDriver() != null
                        && POSTGRES_PROVIDER_ID.equals(container.getDriver().getProviderId())
                        && !result.contains(container)) {
                        result.add(container);
                    }
                }
            }
        } catch (RuntimeException e) {
            log.debug("Can't list PostgreSQL data sources", e);
        }
        return result;
    }

    @NotNull
    public static List<PostgreDataSource> listPostgresDataSources() {
        List<PostgreDataSource> result = new ArrayList<>();
        for (DBPDataSourceContainer container : listPostgresDataSourceContainers()) {
            if (container.isConnected() && container.getDataSource() instanceof PostgreDataSource dataSource) {
                result.add(dataSource);
            }
        }
        return result;
    }
}
