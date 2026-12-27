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

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.model.DBUtils;
import org.jkiss.dbeaver.model.sql.SQLScriptElement;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.editors.sql.SQLEditor;

import java.util.List;

/**
 * EXPLAIN (ANALYZE, BUFFERS) 병목 분석기 command handler (PG DBA menu + SQL editor context menu).
 */
public class PgDbaExplainHandler extends AbstractHandler {

    @Override
    public Object execute(@NotNull ExecutionEvent event) throws ExecutionException {
        IWorkbenchPart activePart = HandlerUtil.getActivePart(event);
        Shell shell = HandlerUtil.getActiveShell(event);
        SQLEditor sqlEditor = DBUtils.getAdapter(SQLEditor.class, activePart);
        if (sqlEditor == null) {
            DBWorkbench.getPlatformUI().showError("EXPLAIN 병목 분석기",
                "PostgreSQL SQL 에디터에서 쿼리를 선택하거나 커서를 쿼리 위에 둔 뒤 실행해 주세요.");
            return null;
        }
        List<SQLScriptElement> elements = sqlEditor.getSelectedQueries();
        StringBuilder sql = new StringBuilder();
        for (SQLScriptElement element : elements) {
            String text = element.getText() == null ? "" : element.getText().trim();
            if (text.isEmpty()) {
                continue;
            }
            if (sql.length() > 0) {
                sql.append("\n");
            }
            sql.append(text);
        }
        PgDbaTarget target = PgDbaTarget.fromContext(sqlEditor.getExecutionContext());
        if (target == null) {
            DBWorkbench.getPlatformUI().showError("EXPLAIN 병목 분석기",
                "PostgreSQL 데이터소스의 SQL 에디터에서 실행해 주세요.");
            return null;
        }
        new PgDbaExplainDialog(shell, target, sql.toString()).open();
        return null;
    }
}
