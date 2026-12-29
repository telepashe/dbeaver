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

import org.eclipse.jface.viewers.Viewer;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.model.preferences.DBPPreferenceStore;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.navigator.INavigatorModelView;
import org.jkiss.dbeaver.ui.navigator.NavigatorPreferences;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shared ON/OFF state of the "large object tree lightweight mode".
 * <p>
 * The mode is derived from five navigator preferences in the global preference store ({@code DBPPreferenceStore}):
 * statistics info, tooltips, object tips and node actions are hidden and the long list fetch size is reduced to
 * {@value #ON_LONG_LIST_FETCH_SIZE}. Turning the mode OFF restores the DBeaver defaults ({@code true} / {@value
 * #OFF_LONG_LIST_FETCH_SIZE}). JVM memory settings (for example {@code -Xmx} in {@code dbeaver.ini}) are never
 * touched.
 */
public final class PgDbaTreeLight {

    private static final Log log = Log.getLog(PgDbaTreeLight.class);

    public static final int ON_LONG_LIST_FETCH_SIZE = 1000;
    public static final int OFF_LONG_LIST_FETCH_SIZE = 5000;

    private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private PgDbaTreeLight() {
    }

    /**
     * Lightweight mode is ON only when all five navigator preferences match the lightweight values.
     */
    public static boolean isEnabled() {
        try {
            DBPPreferenceStore store = getStore();
            return !store.getBoolean(NavigatorPreferences.NAVIGATOR_SHOW_STATISTICS_INFO)
                && !store.getBoolean(NavigatorPreferences.NAVIGATOR_SHOW_TOOLTIPS)
                && !store.getBoolean(NavigatorPreferences.NAVIGATOR_SHOW_OBJECT_TIPS)
                && !store.getBoolean(NavigatorPreferences.NAVIGATOR_SHOW_NODE_ACTIONS)
                && store.getInt(NavigatorPreferences.NAVIGATOR_LONG_LIST_FETCH_SIZE) <= ON_LONG_LIST_FETCH_SIZE;
        } catch (Throwable e) {
            log.debug("Can't read navigator tree lightweight preferences", e);
            return false;
        }
    }

    /**
     * Applies the five navigator preferences for the requested mode, persists them with {@link DBPPreferenceStore#save()}
     * and refreshes open navigator views and menu toggle state.
     */
    public static void setEnabled(boolean enabled) {
        if (Display.getCurrent() == null) {
            // Preference change listeners redraw the navigator tree, so the whole toggle runs on the UI thread.
            UIUtils.syncExec(() -> setEnabled(enabled));
            return;
        }
        try {
            DBPPreferenceStore store = getStore();
            store.setValue(NavigatorPreferences.NAVIGATOR_SHOW_STATISTICS_INFO, !enabled);
            store.setValue(NavigatorPreferences.NAVIGATOR_SHOW_TOOLTIPS, !enabled);
            store.setValue(NavigatorPreferences.NAVIGATOR_SHOW_OBJECT_TIPS, !enabled);
            store.setValue(NavigatorPreferences.NAVIGATOR_SHOW_NODE_ACTIONS, !enabled);
            store.setValue(NavigatorPreferences.NAVIGATOR_LONG_LIST_FETCH_SIZE,
                enabled ? ON_LONG_LIST_FETCH_SIZE : OFF_LONG_LIST_FETCH_SIZE);
            try {
                store.save();
            } catch (IOException e) {
                log.error("Can't save navigator tree lightweight preferences", e);
            }
        } catch (Throwable e) {
            log.error("Can't apply navigator tree lightweight preferences", e);
        }
        refreshNavigatorViews();
        notifyListeners();
        refreshCommandState();
    }

    @NotNull
    public static String labelText(boolean enabled) {
        return "트리 경량화: " + (enabled ? "ON" : "OFF");
    }

    @NotNull
    public static String tooltipText(boolean enabled) {
        return labelText(enabled) + " — 대량 테이블·함수 객체 트리를 가볍게 불러오는 탐색기 설정 5개를 한 번에 전환합니다.\n"
            + "• 탐색기 통계 정보 (navigator.show.statistics.info) — ON: false / OFF: true\n"
            + "• 툴팁 (navigator.show.tooltips) — ON: false / OFF: true\n"
            + "• 객체 요약 팁 (navigator.show.objects.tips) — ON: false / OFF: true\n"
            + "• 노드 액션 버튼 (navigator.show.node.actions) — ON: false / OFF: true\n"
            + "• 긴 목록 최대 불러오기 (navigator.long.list.fetch.size) — ON: " + ON_LONG_LIST_FETCH_SIZE
            + " / OFF: " + OFF_LONG_LIST_FETCH_SIZE + "\n"
            + "JVM 메모리 할당(-Xmx)은 변경하지 않습니다. 클릭하면 " + (enabled ? "OFF" : "ON") + "로 전환합니다.";
    }

    public static void addListener(@NotNull Runnable listener) {
        LISTENERS.add(listener);
    }

    public static void removeListener(@NotNull Runnable listener) {
        LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        for (Runnable listener : LISTENERS) {
            try {
                listener.run();
            } catch (Throwable e) {
                log.debug("Error notifying PG DBA tree lightweight listener", e);
            }
        }
    }

    @NotNull
    private static DBPPreferenceStore getStore() {
        return DBWorkbench.getPlatform().getPreferenceStore();
    }

    /**
     * Refreshes labels/redraws of every open navigator view so the new preferences show up immediately.
     */
    private static void refreshNavigatorViews() {
        try {
            IWorkbench workbench = PlatformUI.getWorkbench();
            if (workbench == null) {
                return;
            }
            for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
                for (IWorkbenchPage page : window.getPages()) {
                    for (IViewReference viewReference : page.getViewReferences()) {
                        IViewPart view = viewReference.getView(false);
                        if (!(view instanceof INavigatorModelView navigatorModelView)) {
                            continue;
                        }
                        Viewer navigatorViewer = navigatorModelView.getNavigatorViewer();
                        if (navigatorViewer == null) {
                            continue;
                        }
                        Control control = navigatorViewer.getControl();
                        if (control == null || control.isDisposed()) {
                            continue;
                        }
                        navigatorViewer.refresh();
                        control.redraw();
                    }
                }
            }
        } catch (Throwable e) {
            log.debug("Can't refresh navigator views after tree lightweight toggle", e);
        }
    }

    /**
     * Refreshes the checked state and label of the PG DBA menu toggle command.
     */
    public static void refreshCommandState() {
        UIUtils.syncExec(() -> {
            try {
                IWorkbench workbench = PlatformUI.getWorkbench();
                if (workbench == null) {
                    return;
                }
                for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
                    ICommandService commandService = window.getService(ICommandService.class);
                    if (commandService != null) {
                        commandService.refreshElements(PgDbaConstants.CMD_TREE_LIGHT, null);
                    }
                }
            } catch (Throwable e) {
                log.debug("Can't refresh PG DBA tree lightweight command state", e);
            }
        });
    }
}
