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
package org.jkiss.dbeaver.ext.postgresql.ui.navigation;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;
import org.eclipse.ui.texteditor.ITextEditor;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.model.DBUtils;

/**
 * "Go to definition" handler for PostgreSQL SQL editors (F12 and editor context menu).
 */
public class PostgreGoToDefinitionHandler extends AbstractHandler {

    @Override
    public Object execute(@NotNull ExecutionEvent event) throws ExecutionException {
        IWorkbenchPart activePart = HandlerUtil.getActivePart(event);
        IEditorPart activeEditor = HandlerUtil.getActiveEditor(event);
        ITextEditor textEditor = null;
        if (activePart != null) {
            textEditor = DBUtils.getAdapter(ITextEditor.class, activePart);
        }
        if (textEditor == null && activeEditor != null) {
            textEditor = DBUtils.getAdapter(ITextEditor.class, activeEditor);
        }
        Shell shell = HandlerUtil.getActiveShell(event);
        if (textEditor == null) {
            PostgreGoToDefinitionSupport.showStatus(
                null, shell, "SQL 에디터에서 객체 이름에 커서를 두고 실행해 주세요.", true);
            return null;
        }
        ITextSelection selection = PostgreGoToDefinitionSupport.getTextSelection(textEditor);
        IDocument document = PostgreGoToDefinitionSupport.getDocument(textEditor);
        if (selection == null || document == null) {
            PostgreGoToDefinitionSupport.showStatus(
                textEditor, shell, "에디터의 텍스트를 읽을 수 없습니다.", true);
            return null;
        }
        PostgreGoToDefinitionSupport.navigate(
            activeEditor != null ? activeEditor : textEditor,
            textEditor,
            document,
            selection.getOffset(),
            selection.getLength(),
            selection.getText(),
            shell);
        return null;
    }
}
