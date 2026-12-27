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

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.KeyAdapter;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.dialogs.BaseDialog;

import java.util.List;

/**
 * Chooser for go-to-definition when several PostgreSQL objects have the same name.
 */
public class PostgreObjectChooserDialog extends BaseDialog {

    private final String tokenText;
    private final List<DBSObject> candidates;

    private Table table;
    @Nullable
    private DBSObject selectedObject;

    public PostgreObjectChooserDialog(
        @NotNull Shell parentShell,
        @NotNull String tokenText,
        @NotNull List<DBSObject> candidates
    ) {
        super(parentShell, "정의로 이동 - " + tokenText + " (" + candidates.size() + "개 일치)", null);
        this.tokenText = tokenText;
        this.candidates = candidates;
    }

    @Nullable
    public DBSObject getSelectedObject() {
        return selectedObject;
    }

    @Override
    protected Point getInitialSize() {
        Point computed = super.getInitialSize();
        return new Point(Math.max(computed.x, 720), Math.max(computed.y, 380));
    }

    @Override
    protected void createButtonsForButtonBar(@NotNull Composite parent) {
        // Enter / double click opens the selected object, Esc cancels.
    }

    @Override
    @NotNull
    protected Composite createDialogArea(@NotNull Composite parent) {
        Composite area = super.createDialogArea(parent);
        GridData gridData = new GridData(GridData.FILL_BOTH);
        gridData.widthHint = 660;
        gridData.heightHint = 300;
        area.setLayoutData(gridData);

        Label hintLabel = new Label(area, SWT.NONE);
        hintLabel.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        hintLabel.setText("'" + tokenText + "' 이름의 객체가 여러 개입니다. 열 대상을 선택하세요 (Enter/더블클릭: 열기, Esc: 취소)");

        table = new Table(area, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        table.setLayoutData(new GridData(GridData.FILL_BOTH));
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        TableColumn schemaColumn = UIUtils.createTableColumn(table, SWT.LEFT, "스키마");
        schemaColumn.setWidth(160);
        TableColumn nameColumn = UIUtils.createTableColumn(table, SWT.LEFT, "이름");
        nameColumn.setWidth(320);
        TableColumn typeColumn = UIUtils.createTableColumn(table, SWT.LEFT, "종류");
        typeColumn.setWidth(130);

        for (DBSObject object : candidates) {
            TableItem item = new TableItem(table, SWT.NONE);
            item.setText(0, PostgreSqlObjectLocator.getSchemaName(object));
            item.setText(1, PostgreSqlObjectLocator.getDisplayName(object));
            item.setText(2, PostgreSqlObjectLocator.getTypeLabel(object));
            item.setData(object);
        }
        if (table.getItemCount() > 0) {
            table.select(0);
        }
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseDoubleClick(MouseEvent e) {
                chooseSelected();
            }
        });
        table.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
                    chooseSelected();
                    e.doit = false;
                } else if (e.keyCode == SWT.ESC) {
                    cancelPressed();
                    e.doit = false;
                }
            }
        });
        table.setFocus();
        return area;
    }

    private void chooseSelected() {
        if (table == null || table.isDisposed()) {
            return;
        }
        int index = table.getSelectionIndex();
        if (index < 0 || index >= candidates.size()) {
            return;
        }
        Object data = table.getItem(index).getData();
        if (data instanceof DBSObject object) {
            selectedObject = object;
            okPressed();
        }
    }
}
