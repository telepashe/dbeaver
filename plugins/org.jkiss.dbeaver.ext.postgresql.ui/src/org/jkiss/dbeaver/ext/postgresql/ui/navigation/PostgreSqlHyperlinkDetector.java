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

import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.Region;
import org.eclipse.jface.text.hyperlink.AbstractHyperlinkDetector;
import org.eclipse.jface.text.hyperlink.IHyperlink;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.texteditor.ITextEditor;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDataSource;
import org.jkiss.dbeaver.model.exec.DBCExecutionContext;

/**
 * Ctrl+Click hyperlink detector for PostgreSQL object names in SQL editors.
 * <p>
 * Detection is intentionally lightweight (identifier parsing only) so hovering does not touch the database.
 * The object lookup and editor opening happen when the hyperlink is clicked.
 */
public class PostgreSqlHyperlinkDetector extends AbstractHyperlinkDetector {

    @Nullable
    @Override
    public IHyperlink[] detectHyperlinks(ITextViewer textViewer, IRegion region, boolean canShowMultipleHyperlinks) {
        if (textViewer == null || region == null) {
            return null;
        }
        ITextEditor textEditor = getAdapter(ITextEditor.class);
        if (textEditor == null) {
            return null;
        }
        DBCExecutionContext executionContext = PostgreGoToDefinitionSupport.getExecutionContext(textEditor);
        if (executionContext == null || !(executionContext.getDataSource() instanceof PostgreDataSource)) {
            return null;
        }
        IDocument document = textViewer.getDocument();
        if (document == null) {
            return null;
        }
        PostgreSqlObjectLocator.Token token = PostgreSqlObjectLocator.findTokenAt(document, region.getOffset(), 0, null);
        if (token == null) {
            return null;
        }
        IRegion hyperlinkRegion = new Region(token.getOffset(), token.getLength());
        String text = token.getDisplayName();
        return new IHyperlink[] {
            new IHyperlink() {
                @Override
                public IRegion getHyperlinkRegion() {
                    return hyperlinkRegion;
                }

                @Override
                public String getTypeLabel() {
                    return "PostgreSQL 객체";
                }

                @Override
                public String getHyperlinkText() {
                    return "'" + text + "' 정의로 이동";
                }

                @Override
                public void open() {
                    StyledText textWidget = textViewer.getTextWidget();
                    Shell shell = textWidget == null || textWidget.isDisposed() ? null : textWidget.getShell();
                    PostgreGoToDefinitionSupport.navigate(
                        textEditor, textEditor, document, token.getOffset(), token.getLength(), null, shell);
                }
            }
        };
    }
}
