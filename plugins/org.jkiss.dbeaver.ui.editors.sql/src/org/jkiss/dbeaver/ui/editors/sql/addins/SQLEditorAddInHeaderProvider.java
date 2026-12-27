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
package org.jkiss.dbeaver.ui.editors.sql.addins;

import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditor;

/**
 * Optional interface for {@link SQLEditorAddIn} implementations that want to contribute
 * a thin header strip shown above the SQL editor text area (right below the editor toolbar).
 * <p>
 * The header control is created once per SQL editor instance while the editor part control
 * is being built. Implementations are responsible for showing/hiding the control themselves
 * (e.g. by toggling {@code setVisible} and {@code GridData.exclude} on the returned control).
 */
public interface SQLEditorAddInHeaderProvider {

    /**
     * Creates the header control for the given SQL editor.
     *
     * @param editor target SQL editor
     * @param parent parent composite laid out with a single-column GridLayout
     * @return header control, or null if no header is needed
     */
    @Nullable
    Control createEditorHeader(@NotNull SQLEditor editor, @NotNull Composite parent);
}
