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

import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IPersistableElement;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

/**
 * Singleton editor input of the PG DBA dashboard.
 */
public final class PgDbaDashboardEditorInput implements IEditorInput {

    public static final PgDbaDashboardEditorInput INSTANCE = new PgDbaDashboardEditorInput();

    private PgDbaDashboardEditorInput() {
    }

    @Override
    @Nullable
    public IPersistableElement getPersistable() {
        return null;
    }

    @Override
    @NotNull
    public String getName() {
        return "PG DBA Dashboard";
    }

    @Override
    @Nullable
    public String getToolTipText() {
        return "PG DBA 통합 대시보드 — 계정 · Vacuum · 락 · Top SQL · 미사용 객체 감사";
    }

    @Override
    @NotNull
    public ImageDescriptor getImageDescriptor() {
        return PgDbaIcons.getDashboardIcon();
    }

    @Override
    public boolean exists() {
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getAdapter(@NotNull Class<T> adapter) {
        return null;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        return obj instanceof PgDbaDashboardEditorInput;
    }

    @Override
    public int hashCode() {
        return PgDbaDashboardEditorInput.class.hashCode();
    }
}
