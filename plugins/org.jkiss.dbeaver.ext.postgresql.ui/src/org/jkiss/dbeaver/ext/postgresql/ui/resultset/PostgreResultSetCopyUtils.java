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

import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.model.DBUtils;
import org.jkiss.dbeaver.model.DBPDataKind;
import org.jkiss.dbeaver.model.data.DBDAttributeBinding;
import org.jkiss.dbeaver.model.data.DBDDisplayFormat;
import org.jkiss.dbeaver.model.data.DBDVoid;
import org.jkiss.dbeaver.ui.controls.resultset.IResultSetController;
import org.jkiss.dbeaver.ui.controls.resultset.ResultSetViewer;
import org.jkiss.dbeaver.ui.controls.resultset.handler.ResultSetHandlerMain;
import org.jkiss.utils.CommonUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Formatting helpers for copying result grid selections as SQL WHERE IN clauses and Slack Markdown tables.
 */
public final class PostgreResultSetCopyUtils {

    private static final Log log = Log.getLog(PostgreResultSetCopyUtils.class);

    private static final Pattern PLAIN_NUMBER = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?");
    private static final Pattern PLAIN_IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_$]*");

    private PostgreResultSetCopyUtils() {
    }

    @Nullable
    public static ResultSetViewer getResultSetViewer(@NotNull ExecutionEvent event) {
        IWorkbenchPart activePart = HandlerUtil.getActivePart(event);
        if (activePart == null) {
            return null;
        }
        IResultSetController controller = ResultSetHandlerMain.getActiveResultSet(activePart);
        if (controller instanceof ResultSetViewer viewer) {
            return viewer;
        }
        return DBUtils.getAdapter(ResultSetViewer.class, activePart);
    }

    /**
     * Converts a result cell value to its edit display text. Returns null for SQL NULL values.
     */
    @Nullable
    public static String formatDisplayValue(@NotNull DBDAttributeBinding attribute, @Nullable Object value) {
        if (DBUtils.isNullValue(value) || value == DBDVoid.INSTANCE) {
            return null;
        }
        try {
            String displayString = attribute.getValueRenderer().getValueDisplayString(
                attribute.getAttribute(), value, DBDDisplayFormat.EDIT);
            if (displayString != null) {
                return displayString;
            }
        } catch (Exception e) {
            log.debug("Error formatting result set cell value", e);
        }
        return CommonUtils.toString(value);
    }

    @Nullable
    public static String formatSqlLiteral(@NotNull DBPDataKind dataKind, @Nullable String displayValue) {
        if (displayValue == null) {
            return null;
        }
        String trimmed = displayValue.trim();
        if (dataKind == DBPDataKind.NUMERIC && PLAIN_NUMBER.matcher(trimmed).matches()) {
            return trimmed;
        }
        if (dataKind == DBPDataKind.BOOLEAN
            && ("true".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed))) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        return "'" + displayValue.replace("'", "''") + "'";
    }

    @NotNull
    public static String formatIdentifier(@NotNull String name) {
        if (PLAIN_IDENTIFIER.matcher(name).matches()) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    /**
     * Builds "col IN ('a', 'b')" (or "IN ('a', 'b')" without column name) from selected cell display values.
     * NULL values are emitted as "OR col IS NULL" (or as NULL literal when the column name is unknown).
     */
    @NotNull
    public static String buildWhereInClause(
        @Nullable String columnName,
        @NotNull DBPDataKind dataKind,
        @NotNull List<String> displayValues
    ) {
        LinkedHashSet<String> literals = new LinkedHashSet<>();
        boolean hasNull = false;
        for (String displayValue : displayValues) {
            if (displayValue == null) {
                hasNull = true;
                continue;
            }
            String literal = formatSqlLiteral(dataKind, displayValue);
            if (literal != null) {
                literals.add(literal);
            }
        }
        String column = columnName == null || columnName.isBlank() ? null : formatIdentifier(columnName);
        if (literals.isEmpty()) {
            if (!hasNull) {
                return "";
            }
            return column != null ? column + " IS NULL" : "NULL";
        }
        String inList = "IN (" + String.join(", ", literals) + ")";
        if (!hasNull) {
            return column != null ? column + " " + inList : inList;
        }
        if (column != null) {
            return "(" + column + " " + inList + " OR " + column + " IS NULL)";
        }
        StringBuilder sb = new StringBuilder(inList);
        sb.insert(sb.length() - 1, ", NULL");
        return sb.toString();
    }

    @NotNull
    public static String escapeMarkdownCell(@Nullable String text) {
        if (text == null) {
            return "";
        }
        return text
            .replace("|", "\\|")
            .replace("\r\n", "<br>")
            .replace("\n", "<br>")
            .replace("\r", "<br>");
    }

    /**
     * Builds a Markdown pipe table (header + separator + rows) suitable for pasting into Slack.
     */
    @NotNull
    public static String buildMarkdownTable(
        @NotNull List<String> headers,
        @NotNull List<List<String>> rows
    ) {
        StringBuilder sb = new StringBuilder();
        List<String> escapedHeaders = new ArrayList<>(headers.size());
        for (String header : headers) {
            escapedHeaders.add(escapeMarkdownCell(header));
        }
        appendMarkdownRow(sb, escapedHeaders);
        sb.append('|');
        for (int i = 0; i < headers.size(); i++) {
            sb.append(" --- |");
        }
        sb.append('\n');
        for (List<String> row : rows) {
            List<String> cells = new ArrayList<>(row.size());
            for (String cell : row) {
                cells.add(escapeMarkdownCell(cell));
            }
            appendMarkdownRow(sb, cells);
        }
        return sb.toString();
    }

    private static void appendMarkdownRow(@NotNull StringBuilder sb, @NotNull List<String> cells) {
        sb.append('|');
        for (String cell : cells) {
            sb.append(' ').append(cell).append(" |");
        }
        sb.append('\n');
    }
}
