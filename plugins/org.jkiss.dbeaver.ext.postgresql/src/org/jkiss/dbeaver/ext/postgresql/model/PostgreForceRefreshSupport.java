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
package org.jkiss.dbeaver.ext.postgresql.model;

import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.DBPRefreshableObject;
import org.jkiss.dbeaver.model.navigator.DBNEvent;
import org.jkiss.dbeaver.model.navigator.DBNModel;
import org.jkiss.dbeaver.model.navigator.DBNDatabaseNode;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.runtime.DBWorkbench;

/**
 * Shared logic of the PostgreSQL "force full refresh": invalidate the cached metadata of a PostgreSQL object
 * (ACL/relacl, DDL source, columns, constraints, indexes, triggers, rules, policies) and re-read it from the
 * database without reconnecting.
 * <p>
 * Used by {@link DBPForceRefreshable} implementations (so that the regular Refresh / F5 in a PostgreSQL object
 * editor does a full refresh) and by the explicit "force full refresh" command handler.
 */
public final class PostgreForceRefreshSupport {

    private PostgreForceRefreshSupport() {
    }

    /**
     * Invalidates all cached metadata related to the target object and reloads it.
     *
     * @return true if the navigator node refresh was performed (it also triggers the navigator update event
     *         which refreshes open editors of the same object)
     */
    public static boolean forceRefresh(@NotNull DBRProgressMonitor monitor, @NotNull DBSObject target) throws DBException {
        // 1. Force-invalidate object metadata caches and related schema caches
        if (target instanceof PostgreSchema schema) {
            schema.invalidateAllCaches();
        } else if (target instanceof PostgreTableBase table) {
            table.invalidateRelatedCaches();
            table.getSchema().invalidatePrivilegeCache();
        } else if (target instanceof PostgreProcedure procedure) {
            procedure.invalidateCachedMetadata();
            procedure.getSchema().invalidatePrivilegeCache();
        }

        // 2. Re-read metadata and refresh the navigator node
        DBNModel navigatorModel = DBWorkbench.getPlatform().getNavigatorModel();
        DBNDatabaseNode node = navigatorModel == null ? null : navigatorModel.findNode(target);
        if (node != null && !node.isDisposed() && !node.isLocked()) {
            node.refreshNode(monitor, DBNEvent.FORCE_REFRESH);
            return true;
        }
        if (target instanceof DBPRefreshableObject refreshable) {
            refreshable.refreshObject(monitor);
        }
        return false;
    }
}
