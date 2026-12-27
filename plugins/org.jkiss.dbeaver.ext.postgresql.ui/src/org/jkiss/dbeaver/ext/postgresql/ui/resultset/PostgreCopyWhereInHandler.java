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
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Copies selected result grid values as a SQL "col IN (...)" clause.
 */
public class PostgreCopyWhereInHandler extends AbstractHandler {

    @Override
    public Object execute(@NotNull ExecutionEvent event) throws ExecutionException {
        ResultSetViewer viewer = PostgreResultSetCopyUtils.getResultSetViewer(event);
        if (viewer == null) {
            return null;
        }
        ResultSetModel model = viewer.getModel();
        IResultSetSelection selection = viewer.getSelection();

        Map<DBDAttributeBinding, List<String>> valuesByAttribute = new IdentityHashMap<>();
        List<DBDAttributeBinding> attributes = new ArrayList<>();
        for (Object element : selection) {
            DBDAttributeBinding attribute = selection.getElementAttribute(element);
            ResultSetRow row = selection.getElementRow(element);
            if (attribute == null || row == null) {
                continue;
            }
            List<String> values = valuesByAttribute.get(attribute);
            if (values == null) {
                values = new ArrayList<>();
                valuesByAttribute.put(attribute, values);
                attributes.add(attribute);
            }
            Object value = model.getCellValue(
                attribute,
                row,
                selection.getElementRowIndexes(element),
                selection.getElementValuePath(element),
                false);
            values.add(PostgreResultSetCopyUtils.formatDisplayValue(attribute, value));
        }

        if (attributes.isEmpty()) {
            collectFromColumnSelection(viewer, model, selection, valuesByAttribute, attributes);
        }
        if (attributes.isEmpty()) {
            UIUtils.showMessageBox(
                UIUtils.getActiveWorkbenchShell(),
                "WHERE IN 절 복사",
                "값을 복사할 셀 또는 컬럼을 먼저 선택해 주세요.",
                SWT.ICON_INFORMATION);
            return null;
        }

        DBDAttributeBinding primaryAttribute = null;
        int maxValues = -1;
        for (DBDAttributeBinding attribute : attributes) {
            int valueCount = valuesByAttribute.get(attribute).size();
            if (valueCount > maxValues) {
                maxValues = valueCount;
                primaryAttribute = attribute;
            }
        }
        if (primaryAttribute == null) {
            return null;
        }
        List<String> values = valuesByAttribute.get(primaryAttribute);
        String clause = PostgreResultSetCopyUtils.buildWhereInClause(
            primaryAttribute.getName(), primaryAttribute.getDataKind(), values);
        if (clause.isEmpty()) {
            return null;
        }
        UIUtils.setClipboardContents(UIUtils.getDisplay(), TextTransfer.getInstance(), clause);
        return null;
    }

    private static void collectFromColumnSelection(
        @NotNull ResultSetViewer viewer,
        @NotNull ResultSetModel model,
        @NotNull IResultSetSelection selection,
        @NotNull Map<DBDAttributeBinding, List<String>> valuesByAttribute,
        @NotNull List<DBDAttributeBinding> attributes
    ) {
        List<DBDAttributeBinding> selectedAttributes = selection.getSelectedAttributes();
        if (selectedAttributes.isEmpty()) {
            return;
        }
        DBDAttributeBinding attribute = selectedAttributes.get(0);
        List<ResultSetRow> selectedRows = selection.getSelectedRows();
        List<ResultSetRow> rows = selectedRows.isEmpty() ? model.getAllRows() : selectedRows;
        List<String> values = new ArrayList<>();
        for (ResultSetRow row : rows) {
            Object value = model.getCellValue(attribute, row);
            values.add(PostgreResultSetCopyUtils.formatDisplayValue(attribute, value));
        }
        valuesByAttribute.put(attribute, values);
        attributes.add(attribute);
    }
}
