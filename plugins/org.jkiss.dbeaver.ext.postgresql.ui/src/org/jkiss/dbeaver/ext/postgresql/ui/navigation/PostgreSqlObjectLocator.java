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

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreMaterializedView;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedure;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedureKind;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSchema;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSequence;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTable;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTableBase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreViewBase;
import org.jkiss.dbeaver.model.navigator.DBNDatabaseNode;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.navigator.actions.NavigatorHandlerObjectBase;
import org.jkiss.utils.CommonUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Resolves SQL identifiers under the caret to PostgreSQL objects and opens them in the entity editor.
 */
public final class PostgreSqlObjectLocator {

    private static final Set<String> SQL_KEYWORDS = Set.of(
        "ADD", "ALL", "ALTER", "AND", "ANY", "AS", "ASC", "BEGIN", "BETWEEN", "BY", "CASE", "CAST",
        "CHECK", "COLUMN", "COMMIT", "CONSTRAINT", "CREATE", "CROSS", "CURRENT_DATE", "CURRENT_TIME",
        "CURRENT_TIMESTAMP", "CURRENT_USER", "DECLARE", "DEFAULT", "DELETE", "DESC", "DISTINCT", "DO",
        "DROP", "ELSE", "END", "EXCEPT", "EXISTS", "EXPLAIN", "FALSE", "FETCH", "FOR", "FOREIGN", "FROM",
        "FULL", "FUNCTION", "GRANT", "GROUP", "HAVING", "IF", "ILIKE", "IN", "INDEX", "INNER", "INSERT",
        "INTERSECT", "INTO", "IS", "JOIN", "LANGUAGE", "LATERAL", "LEFT", "LIKE", "LIMIT", "LOOP",
        "NATURAL", "NOT", "NULL", "NULLIF", "OFFSET", "ON", "ONLY", "OR", "ORDER", "OUTER", "OVER",
        "PARTITION", "PRIMARY", "PROCEDURE", "RETURN", "RETURNING", "RETURNS", "REVOKE", "RIGHT",
        "ROLLBACK", "ROW", "ROWS", "SCHEMA", "SELECT", "SET", "TABLE", "TEMP", "TEMPORARY", "THEN",
        "TO", "TRANSACTION", "TRIGGER", "TRUE", "UNION", "UNIQUE", "UPDATE", "USING", "VALUES", "VIEW",
        "WHEN", "WHERE", "WHILE", "WINDOW", "WITH"
    );

    private PostgreSqlObjectLocator() {
    }

    /**
     * Qualified SQL identifier under the caret or inside the current selection.
     */
    public static final class Token {

        private final String schemaName;
        private final String objectName;
        private final int offset;
        private final int length;
        private final boolean objectNameQuoted;

        private Token(
            @Nullable String schemaName,
            @NotNull String objectName,
            int offset,
            int length,
            boolean objectNameQuoted
        ) {
            this.schemaName = schemaName;
            this.objectName = objectName;
            this.offset = offset;
            this.length = length;
            this.objectNameQuoted = objectNameQuoted;
        }

        @Nullable
        public String getSchemaName() {
            return schemaName;
        }

        @NotNull
        public String getObjectName() {
            return objectName;
        }

        public int getOffset() {
            return offset;
        }

        public int getLength() {
            return length;
        }

        public boolean isObjectNameQuoted() {
            return objectNameQuoted;
        }

        @NotNull
        public String getDisplayName() {
            return schemaName == null ? objectName : schemaName + "." + objectName;
        }
    }

    @Nullable
    public static Token findTokenAt(
        @NotNull IDocument document,
        int offset,
        int selectionLength,
        @Nullable String selectedText
    ) {
        try {
            int docLength = document.getLength();
            if (docLength == 0) {
                return null;
            }
            if (selectionLength > 0) {
                int start = Math.max(0, Math.min(offset, docLength));
                int end = Math.max(start, Math.min(start + selectionLength, docLength));
                String text = selectedText;
                if (text == null) {
                    text = document.get(start, end - start);
                }
                Token token = parseToken(text.trim(), start, end - start);
                if (token != null) {
                    return token;
                }
            }
            int pos = Math.max(0, Math.min(offset, docLength));
            int line = document.getLineOfOffset(pos);
            int lineOffset = document.getLineOffset(line);
            int lineLength = document.getLineLength(line);
            String lineText = document.get(lineOffset, lineLength);
            int lineTextLength = lineText.length();
            int col = pos - lineOffset;
            int i = 0;
            while (i < lineTextLength) {
                char ch = lineText.charAt(i);
                if (!isNameChar(ch) && ch != '"') {
                    i++;
                    continue;
                }
                int start = i;
                while (i < lineTextLength) {
                    char c = lineText.charAt(i);
                    if (c == '"') {
                        i++;
                        while (i < lineTextLength) {
                            char q = lineText.charAt(i++);
                            if (q == '"') {
                                if (i < lineTextLength && lineText.charAt(i) == '"') {
                                    i++;
                                } else {
                                    break;
                                }
                            }
                        }
                    } else if (isNameChar(c)) {
                        i++;
                    } else if (c == '.') {
                        if (i + 1 < lineTextLength && (isNameChar(lineText.charAt(i + 1)) || lineText.charAt(i + 1) == '"')) {
                            i++;
                        } else {
                            break;
                        }
                    } else {
                        break;
                    }
                }
                int end = i;
                if (col >= start && col <= end) {
                    Token token = parseToken(lineText.substring(start, end), lineOffset + start, end - start);
                    if (token != null) {
                        return token;
                    }
                }
                if (i <= start) {
                    i = start + 1;
                }
            }
        } catch (BadLocationException e) {
            return null;
        }
        return null;
    }

    @Nullable
    private static Token parseToken(@NotNull String rawText, int offset, int length) {
        String text = rawText.trim();
        if (text.isEmpty() || text.startsWith(".") || text.endsWith(".")) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        List<Boolean> quotedFlags = new ArrayList<>();
        int i = 0;
        int len = text.length();
        while (i <= len) {
            int dot = findSeparatorDot(text, i);
            String part = (dot < 0 ? text.substring(i) : text.substring(i, dot)).trim();
            if (part.isEmpty()) {
                return null;
            }
            boolean quoted = part.length() >= 2 && part.startsWith("\"") && part.endsWith("\"");
            if (quoted) {
                part = part.substring(1, part.length() - 1).replace("\"\"", "\"");
                if (part.isEmpty()) {
                    return null;
                }
            } else {
                if (!isNameStart(part.charAt(0))) {
                    return null;
                }
                for (int j = 1; j < part.length(); j++) {
                    if (!isNameChar(part.charAt(j))) {
                        return null;
                    }
                }
            }
            parts.add(part);
            quotedFlags.add(quoted);
            if (dot < 0) {
                break;
            }
            i = dot + 1;
            if (i >= len) {
                return null;
            }
        }
        if (parts.isEmpty()) {
            return null;
        }
        String objectName = parts.get(parts.size() - 1);
        boolean objectQuoted = quotedFlags.get(quotedFlags.size() - 1);
        String schemaName = parts.size() >= 2 ? parts.get(parts.size() - 2) : null;
        if (schemaName == null && !objectQuoted && SQL_KEYWORDS.contains(objectName.toUpperCase(Locale.ROOT))) {
            return null;
        }
        return new Token(schemaName, objectName, offset, length, objectQuoted);
    }

    private static int findSeparatorDot(@NotNull String text, int from) {
        boolean inQuote = false;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                if (inQuote && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    i++;
                } else {
                    inQuote = !inQuote;
                }
            } else if (c == '.' && !inQuote) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isNameStart(char ch) {
        return Character.isLetter(ch) || ch == '_' || ch == '$';
    }

    private static boolean isNameChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$';
    }

    /**
     * Finds tables, views, materialized views and functions matching the token.
     * The default schema is searched first; for unqualified names the remaining user schemas are searched when
     * nothing was found in the default schema.
     */
    @NotNull
    public static List<DBSObject> findObjects(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PostgreDatabase database,
        @Nullable String defaultSchemaName,
        @NotNull Token token
    ) throws DBException {
        List<DBSObject> result = new ArrayList<>();
        Collection<PostgreSchema> allSchemas = database.getSchemas(monitor);
        if (token.getSchemaName() != null) {
            PostgreSchema schema = findSchemaByName(allSchemas, token.getSchemaName());
            if (schema != null) {
                collectSchemaMatches(monitor, schema, token, result);
            }
            return result;
        }
        PostgreSchema defaultSchema = defaultSchemaName == null ? null : findSchemaByName(allSchemas, defaultSchemaName);
        if (defaultSchema != null) {
            collectSchemaMatches(monitor, defaultSchema, token, result);
            if (!result.isEmpty()) {
                return result;
            }
        }
        List<PostgreSchema> otherSchemas = new ArrayList<>();
        for (PostgreSchema schema : allSchemas) {
            if (schema == defaultSchema || schema.isSystem() || schema.isUtility()) {
                continue;
            }
            otherSchemas.add(schema);
        }
        otherSchemas.sort(Comparator.comparing(PostgreSchema::getName, String.CASE_INSENSITIVE_ORDER));
        for (PostgreSchema schema : otherSchemas) {
            if (monitor.isCanceled()) {
                break;
            }
            collectSchemaMatches(monitor, schema, token, result);
        }
        return result;
    }

    @Nullable
    private static PostgreSchema findSchemaByName(@NotNull Collection<PostgreSchema> schemas, @NotNull String name) {
        PostgreSchema ignoreCaseMatch = null;
        for (PostgreSchema schema : schemas) {
            if (schema.getName().equals(name)) {
                return schema;
            }
            if (ignoreCaseMatch == null && schema.getName().equalsIgnoreCase(name)) {
                ignoreCaseMatch = schema;
            }
        }
        return ignoreCaseMatch;
    }

    private static void collectSchemaMatches(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PostgreSchema schema,
        @NotNull Token token,
        @NotNull List<DBSObject> result
    ) throws DBException {
        for (PostgreTableBase table : schema.getTableCache().getAllObjects(monitor, schema)) {
            if (table instanceof PostgreSequence) {
                continue;
            }
            if (!(table instanceof PostgreTable) && !(table instanceof PostgreViewBase)) {
                continue;
            }
            if (nameMatches(table.getName(), token)) {
                result.add(table);
            }
        }
        for (PostgreProcedure procedure : schema.getProceduresCache().getAllObjects(monitor, schema)) {
            if (nameMatches(procedure.getName(), token)) {
                result.add(procedure);
            }
        }
    }

    private static boolean nameMatches(@Nullable String name, @NotNull Token token) {
        if (name == null) {
            return false;
        }
        if (token.isObjectNameQuoted()) {
            return name.equals(token.getObjectName());
        }
        return name.equalsIgnoreCase(token.getObjectName());
    }

    @NotNull
    public static String getSchemaName(@NotNull DBSObject object) {
        if (object instanceof PostgreTableBase table) {
            PostgreSchema schema = table.getSchema();
            return schema == null ? "" : schema.getName();
        }
        if (object instanceof PostgreProcedure procedure) {
            PostgreSchema schema = procedure.getSchema();
            return schema == null ? "" : schema.getName();
        }
        return "";
    }

    @NotNull
    public static String getDisplayName(@NotNull DBSObject object) {
        if (object instanceof PostgreProcedure procedure) {
            String overloadedName = procedure.getOverloadedName();
            return CommonUtils.isEmpty(overloadedName) ? CommonUtils.notEmpty(procedure.getName()) : overloadedName;
        }
        return CommonUtils.notEmpty(object.getName());
    }

    @NotNull
    public static String getTypeLabel(@NotNull DBSObject object) {
        if (object instanceof PostgreMaterializedView) {
            return "MATERIALIZED VIEW";
        }
        if (object instanceof PostgreViewBase) {
            return "VIEW";
        }
        if (object instanceof PostgreProcedure procedure) {
            PostgreProcedureKind kind = procedure.getKind();
            return kind == null ? "FUNCTION" : kind.getName().toUpperCase(Locale.ROOT);
        }
        if (object instanceof PostgreTable) {
            return "TABLE";
        }
        if (object instanceof PostgreTableBase) {
            return "RELATION";
        }
        return object.getClass().getSimpleName();
    }

    public static void openObject(@NotNull DBSObject object) {
        DBNDatabaseNode node = NavigatorHandlerObjectBase.getNodeByObject(object);
        if (node != null) {
            DBWorkbench.getPlatformUI().openEntityEditor(node, null);
        } else {
            DBWorkbench.getPlatformUI().openEntityEditor(object);
        }
    }
}
