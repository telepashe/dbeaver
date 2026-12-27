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

import org.eclipse.jface.dialogs.IDialogConstants;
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
import org.jkiss.dbeaver.ext.postgresql.ui.navigation.PostgreDependentsSupport.DependentItem;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.dialogs.BaseDialog;

import java.util.List;

/**
 * Popup table with objects that reference the selected PostgreSQL object (pg_depend).
 */
public class PostgreDependentsDialog extends BaseDialog {

    private final DBSObject target;
    private final List<DependentItem> items;

    private Table table;
    @Nullable
    private DependentItem selectedItem;

    public PostgreDependentsDialog(
        @Nullable Shell parentShell,
        @NotNull DBSObject target,
        @NotNull List<DependentItem> items
    ) {
        super(parentShell, buildTitle(target), null);
        this.target = target;
        this.items = items;
    }

    @NotNull
    private static String buildTitle(@NotNull DBSObject target) {
        String schemaName = PostgreSqlObjectLocator.getSchemaName(target);
        String objectName = PostgreSqlObjectLocator.getDisplayName(target);
        String qualifiedName = schemaName.isEmpty() ? objectName : schemaName + "." + objectName;
        return "참조하는 객체 (pg_depend) - " + qualifiedName;
    }

    @Nullable
    public DependentItem getSelectedItem() {
        return selectedItem;
    }

    @Override
    protected Point getInitialSize() {
        Point computed = super.getInitialSize();
        return new Point(Math.max(computed.x, 860), Math.max(computed.y, 480));
    }

    @Override
    protected void createButtonsForButtonBar(@NotNull Composite parent) {
        createButton(parent, IDialogConstants.OK_ID, IDialogConstants.CLOSE_LABEL, true);
    }

    @Override
    @NotNull
    protected Composite createDialogArea(@NotNull Composite parent) {
        Composite area = super.createDialogArea(parent);
        GridData gridData = new GridData(GridData.FILL_BOTH);
        gridData.widthHint = 800;
        gridData.heightHint = 380;
        area.setLayoutData(gridData);

        String schemaName = PostgreSqlObjectLocator.getSchemaName(target);
        String objectName = PostgreSqlObjectLocator.getDisplayName(target);
        String qualifiedName = schemaName.isEmpty() ? objectName : schemaName + "." + objectName;

        Label headerLabel = new Label(area, SWT.NONE);
        headerLabel.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        headerLabel.setText("대상: " + qualifiedName + " (" + PostgreSqlObjectLocator.getTypeLabel(target) + ")  ·  참조 객체 "
            + items.size() + "건");

        Label hintLabel = new Label(area, SWT.NONE);
        hintLabel.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));
        if (items.isEmpty()) {
            hintLabel.setText("이 객체를 참조하는 뷰·머티리얼라이즈드 뷰·함수·트리거·외래키가 없습니다.");
            return area;
        }
        hintLabel.setText("더블클릭 또는 Enter: 해당 객체 편집기 열기  ·  Esc: 닫기");

        table = new Table(area, SWT.SINGLE | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        table.setLayoutData(new GridData(GridData.FILL_BOTH));
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        TableColumn kindColumn = UIUtils.createTableColumn(table, SWT.LEFT, "종류");
        kindColumn.setWidth(140);
        TableColumn schemaColumn = UIUtils.createTableColumn(table, SWT.LEFT, "스키마");
        schemaColumn.setWidth(160);
        TableColumn nameColumn = UIUtils.createTableColumn(table, SWT.LEFT, "이름");
        nameColumn.setWidth(280);
        TableColumn detailColumn = UIUtils.createTableColumn(table, SWT.LEFT, "세부");
        detailColumn.setWidth(200);

        for (DependentItem item : items) {
            TableItem tableItem = new TableItem(table, SWT.NONE);
            tableItem.setText(0, item.getKindLabel());
            tableItem.setText(1, item.getSchemaName());
            tableItem.setText(2, item.getObjectName());
            tableItem.setText(3, formatDetail(item));
            tableItem.setData(item);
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

    @NotNull
    private static String formatDetail(@NotNull DependentItem item) {
        return switch (item.getKind()) {
            case "TRIGGER" -> "트리거: " + item.getDetail();
            case "FOREIGN KEY" -> "제약: " + item.getDetail();
            case "FUNCTION" -> item.getDetail();
            default -> item.getDetail();
        };
    }

    private void chooseSelected() {
        if (table == null || table.isDisposed()) {
            return;
        }
        int index = table.getSelectionIndex();
        if (index < 0 || index >= items.size()) {
            return;
        }
        Object data = table.getItem(index).getData();
        if (data instanceof DependentItem item) {
            selectedItem = item;
            okPressed();
        }
    }
}
