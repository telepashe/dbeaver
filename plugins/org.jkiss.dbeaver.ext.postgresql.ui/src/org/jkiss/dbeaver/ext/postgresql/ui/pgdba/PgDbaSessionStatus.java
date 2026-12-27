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

import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shared on/off state of the PG DBA SQL editor session status bar (Role / timeout).
 * <p>
 * The flag is stored in the workspace preference store ({@link #PREF_ENABLED}) and defaults to {@code false}.
 * While it is off, no SQL editor add-in instance executes any query.
 */
public final class PgDbaSessionStatus {

    private static final Log log = Log.getLog(PgDbaSessionStatus.class);

    /** Workspace preference key: show the PostgreSQL session status bar above SQL editors. */
    public static final String PREF_ENABLED = "org.jkiss.dbeaver.ext.postgresql.ui.pgdba.sessionStatus.enabled";

    private static final List<PgDbaSessionStatusAddIn> ADD_INS = new CopyOnWriteArrayList<>();

    private PgDbaSessionStatus() {
    }

    public static boolean isEnabled() {
        try {
            return DBWorkbench.getPlatform().getPreferenceStore().getBoolean(PREF_ENABLED);
        } catch (Throwable e) {
            log.debug("Can't read PG DBA session status bar preference", e);
            return false;
        }
    }

    public static void setEnabled(boolean enabled) {
        try {
            DBWorkbench.getPlatform().getPreferenceStore().setValue(PREF_ENABLED, enabled);
        } catch (Throwable e) {
            log.error("Can't save PG DBA session status bar preference", e);
        }
        for (PgDbaSessionStatusAddIn addIn : ADD_INS) {
            try {
                addIn.onEnabledStateChanged();
            } catch (Throwable e) {
                log.debug("Error updating PG DBA session status bar", e);
            }
        }
        refreshCommandState();
    }

    static void register(@NotNull PgDbaSessionStatusAddIn addIn) {
        ADD_INS.add(addIn);
    }

    static void unregister(@NotNull PgDbaSessionStatusAddIn addIn) {
        ADD_INS.remove(addIn);
    }

    /**
     * Refreshes the checked state of the PG DBA menu toggle command.
     */
    public static void refreshCommandState() {
        UIUtils.syncExec(() -> {
            try {
                IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
                if (window == null) {
                    return;
                }
                ICommandService commandService = window.getService(ICommandService.class);
                if (commandService != null) {
                    commandService.refreshElements(PgDbaConstants.CMD_SESSION_STATUS, null);
                }
            } catch (Throwable e) {
                log.debug("Can't refresh PG DBA session status command state", e);
            }
        });
    }
}
