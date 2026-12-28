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
package org.jkiss.dbeaver.model;

import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSObject;

/**
 * Object that supports a full (cache-invalidating) refresh from the database.
 * <p>
 * The regular Refresh (F5) of a database object editor normally re-renders UI parts from cached metadata.
 * When the edited object implements this interface, a user-triggered forced refresh invalidates every cached
 * metadata collection first and re-reads the object from the database, so that a single Refresh action behaves
 * like an explicit "force full refresh".
 */
public interface DBPForceRefreshable extends DBSObject {

    /**
     * Invalidates cached metadata of this object and re-reads it from the database (without reconnecting).
     *
     * @return true when the navigator node refresh was performed (it also fires the navigator update event that
     *         refreshes open editors of the same object)
     */
    boolean forceRefresh(@NotNull DBRProgressMonitor monitor) throws DBException;
}
