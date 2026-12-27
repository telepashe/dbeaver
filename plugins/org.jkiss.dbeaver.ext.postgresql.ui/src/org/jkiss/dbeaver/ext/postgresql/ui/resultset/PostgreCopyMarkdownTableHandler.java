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
package org.jkiss.dbeaver.ext.postgresql.ui.resultset;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.TextTransfer;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.model.data.DBDAttributeBinding;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.controls.resultset.IResultSetSelection;
import org.jkiss.dbeaver.ui.controls.resultset.ResultSetModel;
import org.jkiss.dbeaver.ui.controls.resultset.ResultSetRow;
import org.jkiss.dbeaver.ui.controls.resultset.ResultSetViewer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Copies selected result grid rows/columns as a Markdown pipe table for Slack.
 */
public class PostgreCopyMarkdownTableHandler extends AbstractHandler {

    @Override
    public Object execute(@NotNull ExecutionEvent event) throws ExecutionException {
        ResultSetViewer viewer = PostgreResultSetCopyUtils.getResultSetViewer(event);
        if (viewer == null) {
            return null;
        }
        ResultSetModel model = viewer.getModel();
        IResultSetSelection selection = viewer.getSelection();

        Map<ResultSetRow, Map<DBDAttributeBinding, String>> cellsByRow = new IdentityHashMap<>();
        Map<DBDAttributeBinding, Boolean> knownAttributes = new IdentityHashMap<>();
        List<ResultSetRow> rows = new ArrayList<>();
        List<DBDAttributeBinding> attributes = new ArrayList<>();

        for (Object element : selection) {
            DBDAttributeBinding attribute = selection.getElementAttribute(element);
            ResultSetRow row = selection.getElementRow(element);
            if (attribute == null || row == null) {
                continue;
            }
            Map<DBDAttributeBinding, String> rowCells = cellsByRow.get(row);
            if (rowCells == null) {
                rowCells = new IdentityHashMap<>();
                cellsByRow.put(row, rowCells);
                rows.add(row);
            }
            if (knownAttributes.put(attribute, Boolean.TRUE) == null) {
                attributes.add(attribute);
            }
            Object value = model.getCellValue(
                attribute,
                row,
                selection.getElementRowIndexes(element),
                selection.getElementValuePath(element),
                false);
            rowCells.put(attribute, PostgreResultSetCopyUtils.formatDisplayValue(attribute, value));
        }

        if (rows.isEmpty()) {
            List<ResultSetRow> selectedRows = selection.getSelectedRows();
            if (!selectedRows.isEmpty()) {
                rows.addAll(selectedRows);
            } else {
                ResultSetRow currentRow = viewer.getCurrentRow();
                if (currentRow != null) {
                    rows.add(currentRow);
                }
            }
        }
        if (attributes.isEmpty()) {
            List<DBDAttributeBinding> selectedAttributes = selection.getSelectedAttributes();
            if (!selectedAttributes.isEmpty()) {
                attributes.addAll(selectedAttributes);
            } else {
                attributes.addAll(model.getVisibleAttributes());
            }
        }
        if (rows.isEmpty() || attributes.isEmpty()) {
            UIUtils.showMessageBox(
                UIUtils.getActiveWorkbenchShell(),
                "Slack용 Markdown 표 복사",
                "복사할 행이 없습니다. 결과 그리드에서 행이나 셀을 선택해 주세요.",
                SWT.ICON_INFORMATION);
            return null;
        }

        rows.sort(Comparator.comparingInt(ResultSetRow::getVisualNumber));
        List<DBDAttributeBinding> visibleAttributes = model.getVisibleAttributes();
        attributes.sort(Comparator
            .comparingInt((DBDAttributeBinding attribute) -> visibleAttributeIndex(visibleAttributes, attribute))
            .thenComparing(DBDAttributeBinding::getName, String.CASE_INSENSITIVE_ORDER));

        List<String> headers = new ArrayList<>(attributes.size());
        for (DBDAttributeBinding attribute : attributes) {
            headers.add(attribute.getName());
        }
        List<List<String>> tableRows = new ArrayList<>(rows.size());
        for (ResultSetRow row : rows) {
            Map<DBDAttributeBinding, String> rowCells = cellsByRow.get(row);
            List<String> cells = new ArrayList<>(attributes.size());
            for (DBDAttributeBinding attribute : attributes) {
                String value;
                if (rowCells != null && rowCells.containsKey(attribute)) {
                    value = rowCells.get(attribute);
                } else {
                    Object cellValue = model.getCellValue(attribute, row);
                    value = PostgreResultSetCopyUtils.formatDisplayValue(attribute, cellValue);
                }
                cells.add(value == null ? "" : value);
            }
            tableRows.add(cells);
        }
        String markdown = PostgreResultSetCopyUtils.buildMarkdownTable(headers, tableRows);
        UIUtils.setClipboardContents(UIUtils.getDisplay(), TextTransfer.getInstance(), markdown);
        return null;
    }

    private static int visibleAttributeIndex(
        @NotNull List<DBDAttributeBinding> visibleAttributes,
        @NotNull DBDAttributeBinding attribute
    ) {
        for (int i = 0; i < visibleAttributes.size(); i++) {
            if (visibleAttributes.get(i) == attribute) {
                return i;
            }
        }
        return Integer.MAX_VALUE;
    }
}
