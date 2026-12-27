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

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.ISelectionProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.IEditorStatusLine;
import org.eclipse.ui.texteditor.ITextEditor;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSchema;
import org.jkiss.dbeaver.model.DBUtils;
import org.jkiss.dbeaver.model.DBPContextProvider;
import org.jkiss.dbeaver.model.exec.DBCExecutionContext;
import org.jkiss.dbeaver.model.exec.DBCExecutionContextDefaults;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;

import java.util.List;

/**
 * Shared logic for PostgreSQL "go to definition" (F12, Ctrl+Click hyperlink, context menu).
 */
public final class PostgreGoToDefinitionSupport {

    private static final Log log = Log.getLog(PostgreGoToDefinitionSupport.class);

    private PostgreGoToDefinitionSupport() {
    }

    @Nullable
    public static DBCExecutionContext getExecutionContext(@Nullable Object contextObject) {
        if (contextObject == null) {
            return null;
        }
        DBPContextProvider provider = DBUtils.getAdapter(DBPContextProvider.class, contextObject);
        if (provider == null) {
            return null;
        }
        return provider.getExecutionContext();
    }

    @Nullable
    public static PostgreDatabase resolveDatabase(@NotNull DBCExecutionContext context, @NotNull PostgreDataSource dataSource) {
        DBCExecutionContextDefaults<?, ?> defaults = context.getContextDefaults();
        if (defaults != null && defaults.getDefaultCatalog() instanceof PostgreDatabase database) {
            return database;
        }
        try {
            return dataSource.getDefaultInstance();
        } catch (RuntimeException e) {
            log.debug("Can't resolve default PostgreSQL database", e);
            return null;
        }
    }

    @Nullable
    public static String resolveDefaultSchemaName(@NotNull DBCExecutionContext context) {
        DBCExecutionContextDefaults<?, ?> defaults = context.getContextDefaults();
        if (defaults != null && defaults.getDefaultSchema() instanceof PostgreSchema schema) {
            return schema.getName();
        }
        return null;
    }

    @Nullable
    public static ITextSelection getTextSelection(@NotNull ITextEditor editor) {
        ISelectionProvider provider = editor.getSelectionProvider();
        if (provider == null) {
            return null;
        }
        ISelection selection = provider.getSelection();
        return selection instanceof ITextSelection textSelection ? textSelection : null;
    }

    @Nullable
    public static IDocument getDocument(@NotNull ITextEditor editor) {
        IEditorInput input = editor.getEditorInput();
        IDocumentProvider provider = editor.getDocumentProvider();
        if (input == null || provider == null) {
            return null;
        }
        try {
            return provider.getDocument(input);
        } catch (CoreException e) {
            log.debug("Can't get document of text editor", e);
            return null;
        }
    }

    /**
     * Resolves the object referenced by the token at the caret/selection.
     * Shows a chooser popup when several objects match.
     */
    @Nullable
    public static DBSObject resolveTargetObject(
        @Nullable Object contextObject,
        @Nullable ITextEditor statusTarget,
        @NotNull IDocument document,
        int offset,
        int length,
        @Nullable String selectedText,
        @Nullable Shell shell
    ) {
        DBCExecutionContext context = getExecutionContext(contextObject);
        if (context == null || !(context.getDataSource() instanceof PostgreDataSource dataSource)) {
            showStatus(statusTarget, shell, "PostgreSQL 연결이 있는 SQL 에디터에서만 사용할 수 있습니다.", true);
            return null;
        }
        PostgreSqlObjectLocator.Token token = PostgreSqlObjectLocator.findTokenAt(document, offset, length, selectedText);
        if (token == null) {
            showStatus(statusTarget, shell, "커서 위치에서 객체 이름을 찾을 수 없습니다.", true);
            return null;
        }
        PostgreDatabase database = resolveDatabase(context, dataSource);
        if (database == null) {
            showStatus(statusTarget, shell, "기본 데이터베이스를 확인할 수 없습니다.", true);
            return null;
        }
        String defaultSchemaName = resolveDefaultSchemaName(context);
        List<DBSObject> candidates;
        try {
            candidates = UIUtils.runWithDialog(
                monitor -> PostgreSqlObjectLocator.findObjects(monitor, database, defaultSchemaName, token));
        } catch (DBException e) {
            DBWorkbench.getPlatformUI().showError("정의로 이동", "객체를 찾는 중 오류가 발생했습니다.", e);
            return null;
        }
        if (candidates == null || candidates.isEmpty()) {
            showStatus(statusTarget, shell, "객체 '" + token.getDisplayName() + "'을(를) 찾을 수 없습니다.", true);
            return null;
        }
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        Shell dialogShell = shell != null ? shell : UIUtils.getActiveWorkbenchShell();
        if (dialogShell == null) {
            return candidates.get(0);
        }
        PostgreObjectChooserDialog chooser = new PostgreObjectChooserDialog(dialogShell, token.getDisplayName(), candidates);
        if (chooser.open() != Window.OK) {
            return null;
        }
        return chooser.getSelectedObject();
    }

    public static void navigate(
        @Nullable Object contextObject,
        @Nullable ITextEditor statusTarget,
        @NotNull IDocument document,
        int offset,
        int length,
        @Nullable String selectedText,
        @Nullable Shell shell
    ) {
        DBSObject target = resolveTargetObject(contextObject, statusTarget, document, offset, length, selectedText, shell);
        if (target != null) {
            PostgreSqlObjectLocator.openObject(target);
        }
    }

    public static void showStatus(
        @Nullable ITextEditor statusTarget,
        @Nullable Shell shell,
        @NotNull String message,
        boolean beep
    ) {
        if (statusTarget != null) {
            IEditorStatusLine statusLine = statusTarget.getAdapter(IEditorStatusLine.class);
            if (statusLine != null) {
                statusLine.setMessage(true, message, null);
            }
        }
        if (beep) {
            Shell targetShell = shell;
            if (targetShell == null && statusTarget != null && statusTarget.getSite() != null) {
                targetShell = statusTarget.getSite().getShell();
            }
            if (targetShell != null && !targetShell.isDisposed()) {
                targetShell.getDisplay().beep();
            }
        }
    }
}
