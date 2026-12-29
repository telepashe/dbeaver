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
package org.jkiss.dbeaver.model.sql.semantics;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.model.sql.SQLObjectOperation;
import org.jkiss.dbeaver.model.sql.SQLObjectOperation.ObjectKind;
import org.jkiss.dbeaver.model.sql.SQLObjectOperation.Operation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight text based fallback recognizer for statements that are not covered by the SQL standard LSM grammar:
 * GRANT, REVOKE, COMMENT ON, ALTER DEFAULT PRIVILEGES, TRUNCATE, REFRESH MATERIALIZED VIEW and PostgreSQL specific
 * CREATE/ALTER/DROP variants.
 * <p>
 * It only extracts the operation kind and the qualified object names so that the metadata refresh coordinator can
 * refresh the affected schema after a successful execution. It never throws on malformed input.
 */
public final class SQLTextObjectOperationRecognizer {

    private SQLTextObjectOperationRecognizer() {
    }

    private enum TokKind {
        WORD,
        QUOTED,
        STRING,
        NUMBER,
        PUNCT,
        OTHER
    }

    private static final class Tok {
        final TokKind kind;
        final String text;
        final String upper;

        Tok(@NotNull TokKind kind, @NotNull String text) {
            this.kind = kind;
            this.text = text;
            this.upper = kind == TokKind.WORD ? text.toUpperCase(Locale.ENGLISH) : null;
        }

        boolean isKw(@NotNull String keyword) {
            return kind == TokKind.WORD && keyword.equals(upper);
        }

        boolean isPunct(char c) {
            return kind == TokKind.PUNCT && text.length() == 1 && text.charAt(0) == c;
        }
    }

    private static final class NameParts {
        final List<String> parts;
        final int next;

        NameParts(@NotNull List<String> parts, int next) {
            this.parts = parts;
            this.next = next;
        }
    }

    private static final class KindRead {
        final ObjectKind kind;
        final int next;

        KindRead(@NotNull ObjectKind kind, int next) {
            this.kind = kind;
            this.next = next;
        }
    }

    @NotNull
    public static List<SQLObjectOperation> recognize(@NotNull String queryText) {
        try {
            List<Tok> tokens = tokenize(queryText);
            int start = 0;
            while (start < tokens.size() && tokens.get(start).isPunct(';')) {
                start++;
            }
            if (start >= tokens.size()) {
                return List.of();
            }
            Tok first = tokens.get(start);
            if (first.kind != TokKind.WORD) {
                return List.of();
            }
            return switch (first.upper) {
                case "GRANT" -> parsePrivilege(tokens, start + 1, Operation.GRANT);
                case "REVOKE" -> parsePrivilege(tokens, start + 1, Operation.REVOKE);
                case "COMMENT" -> parseComment(tokens, start + 1);
                case "TRUNCATE" -> parseTruncate(tokens, start + 1);
                case "REFRESH" -> parseRefresh(tokens, start + 1);
                case "CREATE" -> parseDdl(tokens, start, Operation.CREATE);
                case "ALTER" -> parseDdl(tokens, start, Operation.ALTER);
                case "DROP" -> parseDdl(tokens, start, Operation.DROP);
                default -> List.of();
            };
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /////////////////////////////////////////////////////////////////////////
    // Tokenizer

    @NotNull
    private static List<Tok> tokenize(@NotNull String sql) {
        List<Tok> tokens = new ArrayList<>();
        int len = sql.length();
        int i = 0;
        while (i < len) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c) || c == '\uFEFF') {
                i++;
                continue;
            }
            if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                i += 2;
                int depth = 1;
                while (i < len && depth > 0) {
                    if (i + 1 < len && sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') {
                        depth++;
                        i += 2;
                    } else if (i + 1 < len && sql.charAt(i) == '*' && sql.charAt(i + 1) == '/') {
                        depth--;
                        i += 2;
                    } else {
                        i++;
                    }
                }
                continue;
            }
            if (c == '\'') {
                i++;
                while (i < len) {
                    char ch = sql.charAt(i++);
                    if (ch == '\'') {
                        if (i < len && sql.charAt(i) == '\'') {
                            i++;
                            continue;
                        }
                        break;
                    }
                }
                tokens.add(new Tok(TokKind.STRING, "?"));
                continue;
            }
            if (c == '"') {
                int start = i;
                i++;
                while (i < len) {
                    char ch = sql.charAt(i++);
                    if (ch == '"') {
                        if (i < len && sql.charAt(i) == '"') {
                            i++;
                            continue;
                        }
                        break;
                    }
                }
                tokens.add(new Tok(TokKind.QUOTED, sql.substring(start, i)));
                continue;
            }
            if (c == '$') {
                int tagEnd = findDollarTagEnd(sql, i);
                if (tagEnd > 0) {
                    String tag = sql.substring(i, tagEnd);
                    int close = sql.indexOf(tag, tagEnd);
                    i = close < 0 ? len : close + tag.length();
                    tokens.add(new Tok(TokKind.STRING, "?"));
                    continue;
                }
                tokens.add(new Tok(TokKind.OTHER, String.valueOf(c)));
                i++;
                continue;
            }
            if (c == '(' || c == ')' || c == ',' || c == '.' || c == ';') {
                tokens.add(new Tok(TokKind.PUNCT, String.valueOf(c)));
                i++;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                i++;
                while (i < len) {
                    char ch = sql.charAt(i);
                    if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '$') {
                        i++;
                    } else {
                        break;
                    }
                }
                tokens.add(new Tok(TokKind.WORD, sql.substring(start, i)));
                continue;
            }
            if (Character.isDigit(c)) {
                int start = i;
                i++;
                while (i < len && (Character.isDigit(sql.charAt(i)) || sql.charAt(i) == '.')) {
                    i++;
                }
                tokens.add(new Tok(TokKind.NUMBER, sql.substring(start, i)));
                continue;
            }
            tokens.add(new Tok(TokKind.OTHER, String.valueOf(c)));
            i++;
        }
        return tokens;
    }

    private static int findDollarTagEnd(@NotNull String sql, int start) {
        int len = sql.length();
        int i = start + 1;
        if (i < len && sql.charAt(i) == '$') {
            return i + 1;
        }
        if (i < len && (Character.isLetter(sql.charAt(i)) || sql.charAt(i) == '_')) {
            i++;
            while (i < len && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
                i++;
            }
            if (i < len && sql.charAt(i) == '$') {
                return i + 1;
            }
        }
        return -1;
    }

    /////////////////////////////////////////////////////////////////////////
    // Shared helpers

    @Nullable
    private static NameParts parseQualifiedName(@NotNull List<Tok> t, int index) {
        int i = index;
        List<String> parts = new ArrayList<>();
        while (i < t.size()) {
            Tok tok = t.get(i);
            if (tok.kind != TokKind.WORD && tok.kind != TokKind.QUOTED) {
                break;
            }
            parts.add(tok.text);
            i++;
            if (i + 1 < t.size() && t.get(i).isPunct('.') &&
                (t.get(i + 1).kind == TokKind.WORD || t.get(i + 1).kind == TokKind.QUOTED)) {
                i++;
                continue;
            }
            break;
        }
        if (parts.isEmpty()) {
            return null;
        }
        return new NameParts(List.copyOf(parts), i);
    }

    private static int skipParens(@NotNull List<Tok> t, int index) {
        int depth = 0;
        int i = index;
        while (i < t.size()) {
            Tok tok = t.get(i);
            if (tok.isPunct('(')) {
                depth++;
            } else if (tok.isPunct(')')) {
                depth--;
                if (depth <= 0) {
                    return i + 1;
                }
            }
            i++;
        }
        return i;
    }

    private static int findStatementEnd(@NotNull List<Tok> t, int from) {
        for (int i = from; i < t.size(); i++) {
            if (t.get(i).isPunct(';')) {
                return i;
            }
        }
        return t.size();
    }

    private static int findKeyword(@NotNull List<Tok> t, int from, @NotNull String keyword) {
        int depth = 0;
        for (int i = from; i < t.size(); i++) {
            Tok tok = t.get(i);
            if (tok.isPunct('(')) {
                depth++;
            } else if (tok.isPunct(')')) {
                if (depth > 0) {
                    depth--;
                }
            } else if (depth == 0 && tok.isKw(keyword)) {
                return i;
            }
        }
        return -1;
    }

    private static int findAnyKeyword(@NotNull List<Tok> t, int from, int end, @NotNull String... keywords) {
        int depth = 0;
        for (int i = from; i < end && i < t.size(); i++) {
            Tok tok = t.get(i);
            if (tok.isPunct('(')) {
                depth++;
            } else if (tok.isPunct(')')) {
                if (depth > 0) {
                    depth--;
                }
            } else if (depth == 0 && tok.kind == TokKind.WORD) {
                for (String keyword : keywords) {
                    if (tok.isKw(keyword)) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    @NotNull
    private static List<String> qualifyWithTable(@NotNull List<String> tableParts, @NotNull String objectName) {
        if (tableParts.size() >= 2) {
            List<String> parts = new ArrayList<>();
            parts.add(tableParts.get(tableParts.size() - 2));
            parts.add(objectName);
            return parts;
        }
        return List.of(objectName);
    }

    private static int skipKindModifiers(@NotNull List<Tok> t, int index) {
        int i = index;
        while (i < t.size()) {
            Tok tok = t.get(i);
            if (tok.isKw("IF") && i + 2 < t.size() && t.get(i + 1).isKw("NOT") && t.get(i + 2).isKw("EXISTS")) {
                i += 3;
                continue;
            }
            if (tok.isKw("IF") && i + 1 < t.size() && t.get(i + 1).isKw("EXISTS")) {
                i += 2;
                continue;
            }
            if (tok.isKw("CONCURRENTLY") || tok.isKw("ONLY")) {
                i++;
                continue;
            }
            break;
        }
        return i;
    }

    @Nullable
    private static KindRead readDdlKind(@NotNull List<Tok> t, int i) {
        if (i >= t.size() || t.get(i).kind != TokKind.WORD) {
            return null;
        }
        Tok a = t.get(i);
        if (a.isKw("MATERIALIZED") && i + 1 < t.size() && t.get(i + 1).isKw("VIEW")) {
            return new KindRead(ObjectKind.VIEW, i + 2);
        }
        if (a.isKw("FOREIGN") && i + 1 < t.size()) {
            if (t.get(i + 1).isKw("TABLE")) {
                return new KindRead(ObjectKind.TABLE, i + 2);
            }
            if (t.get(i + 1).isKw("DATA") && i + 2 < t.size() && t.get(i + 2).isKw("WRAPPER")) {
                return new KindRead(ObjectKind.OTHER, i + 3);
            }
        }
        if (a.isKw("EVENT") && i + 1 < t.size() && t.get(i + 1).isKw("TRIGGER")) {
            return new KindRead(ObjectKind.TRIGGER, i + 2);
        }
        if (a.isKw("TEXT") && i + 1 < t.size() && t.get(i + 1).isKw("SEARCH")) {
            int next = Math.min(t.size(), i + 3);
            return new KindRead(ObjectKind.TYPE, next);
        }
        if (a.isKw("TABLE")) {
            return new KindRead(ObjectKind.TABLE, i + 1);
        }
        if (a.isKw("VIEW")) {
            return new KindRead(ObjectKind.VIEW, i + 1);
        }
        if (a.isKw("INDEX")) {
            return new KindRead(ObjectKind.INDEX, i + 1);
        }
        if (a.isKw("SEQUENCE")) {
            return new KindRead(ObjectKind.SEQUENCE, i + 1);
        }
        if (a.isKw("FUNCTION")) {
            return new KindRead(ObjectKind.FUNCTION, i + 1);
        }
        if (a.isKw("PROCEDURE") || a.isKw("ROUTINE")) {
            return new KindRead(ObjectKind.PROCEDURE, i + 1);
        }
        if (a.isKw("AGGREGATE")) {
            return new KindRead(ObjectKind.FUNCTION, i + 1);
        }
        if (a.isKw("SCHEMA")) {
            return new KindRead(ObjectKind.SCHEMA, i + 1);
        }
        if (a.isKw("TYPE") || a.isKw("DOMAIN")) {
            return new KindRead(ObjectKind.TYPE, i + 1);
        }
        if (a.isKw("EXTENSION")) {
            return new KindRead(ObjectKind.EXTENSION, i + 1);
        }
        if (a.isKw("TRIGGER")) {
            return new KindRead(ObjectKind.TRIGGER, i + 1);
        }
        if (a.isKw("POLICY")) {
            return new KindRead(ObjectKind.POLICY, i + 1);
        }
        if (a.isKw("RULE") || a.isKw("OPERATOR") || a.isKw("COLLATION") || a.isKw("CONVERSION") ||
            a.isKw("LANGUAGE") || a.isKw("STATISTICS") || a.isKw("CAST") || a.isKw("TRANSFORM")) {
            return new KindRead(ObjectKind.OBJECT, i + 1);
        }
        if (a.isKw("ROLE") || a.isKw("USER") || a.isKw("GROUP")) {
            return new KindRead(ObjectKind.ROLE, i + 1);
        }
        if (a.isKw("DATABASE")) {
            return new KindRead(ObjectKind.DATABASE, i + 1);
        }
        if (a.isKw("CATALOG")) {
            return new KindRead(ObjectKind.CATALOG, i + 1);
        }
        if (a.isKw("PUBLICATION") || a.isKw("SUBSCRIPTION") || a.isKw("SERVER") || a.isKw("TABLESPACE") ||
            a.isKw("WRAPPER") || a.isKw("PROCEDURAL")) {
            return new KindRead(ObjectKind.OTHER, i + 1);
        }
        return null;
    }

    /////////////////////////////////////////////////////////////////////////
    // CREATE / ALTER / DROP

    @NotNull
    private static List<SQLObjectOperation> parseDdl(@NotNull List<Tok> t, int start, @NotNull Operation op) {
        int i = start + 1;
        if (op == Operation.ALTER && i + 1 < t.size() && t.get(i).isKw("DEFAULT") && t.get(i + 1).isKw("PRIVILEGES")) {
            return parseAlterDefaultPrivileges(t, i + 2);
        }
        if (op == Operation.CREATE) {
            while (i < t.size()) {
                Tok tok = t.get(i);
                if (tok.isKw("OR") && i + 1 < t.size() && t.get(i + 1).isKw("REPLACE")) {
                    i += 2;
                    continue;
                }
                if (tok.isKw("GLOBAL") || tok.isKw("LOCAL") || tok.isKw("TEMPORARY") || tok.isKw("TEMP") ||
                    tok.isKw("UNLOGGED") || tok.isKw("UNIQUE") || tok.isKw("RECURSIVE") || tok.isKw("CONSTRAINT")) {
                    i++;
                    continue;
                }
                break;
            }
        }
        KindRead kindRead = readDdlKind(t, i);
        if (kindRead == null) {
            return List.of();
        }
        ObjectKind kind = kindRead.kind;
        i = skipKindModifiers(t, kindRead.next);

        if (kind == ObjectKind.SCHEMA) {
            if (i < t.size() && t.get(i).isKw("AUTHORIZATION")) {
                i++;
            }
            NameParts name = parseQualifiedName(t, i);
            if (name == null) {
                return List.of();
            }
            List<SQLObjectOperation> ops = new ArrayList<>();
            ops.add(new SQLObjectOperation(op, ObjectKind.SCHEMA, List.of(name.parts.getLast())));
            int renameIndex = findKeyword(t, name.next, "RENAME");
            if (renameIndex >= 0 && renameIndex + 1 < t.size() && t.get(renameIndex + 1).isKw("TO")) {
                NameParts newName = parseQualifiedName(t, renameIndex + 2);
                if (newName != null && !newName.parts.getLast().equals(name.parts.getLast())) {
                    ops.add(new SQLObjectOperation(op, ObjectKind.SCHEMA, List.of(newName.parts.getLast())));
                }
            }
            return ops;
        }
        if (kind == ObjectKind.INDEX) {
            return parseIndexDdl(t, i, op);
        }
        if (kind == ObjectKind.EXTENSION) {
            return parseExtensionDdl(t, i, op);
        }
        if (kind == ObjectKind.TRIGGER || kind == ObjectKind.POLICY || kind == ObjectKind.OBJECT) {
            if (kind == ObjectKind.TRIGGER || kind == ObjectKind.POLICY || (i > 0 && kindRead.next > 0 && isRuleKind(t, kindRead.next - 1))) {
                List<SQLObjectOperation> ops = parseOnTableObjectDdl(t, i, op, kind);
                if (ops != null) {
                    return ops;
                }
            }
        }

        // Simple qualified name (optionally followed by RENAME TO newName)
        if (op == Operation.DROP) {
            List<SQLObjectOperation> ops = new ArrayList<>();
            int j = i;
            while (j < t.size()) {
                Tok tok = t.get(j);
                if (tok.isPunct(';')) {
                    break;
                }
                if (tok.isKw("CASCADE") || tok.isKw("RESTRICT")) {
                    break;
                }
                if (tok.isPunct(',')) {
                    j++;
                    continue;
                }
                NameParts name = parseQualifiedName(t, j);
                if (name == null) {
                    break;
                }
                ops.add(new SQLObjectOperation(op, kind, name.parts));
                j = name.next;
                if (j < t.size() && t.get(j).isPunct('(')) {
                    j = skipParens(t, j);
                }
            }
            if (ops.isEmpty()) {
                ops.add(new SQLObjectOperation(op, kind, List.of()));
            }
            return ops;
        }

        NameParts name = parseQualifiedName(t, i);
        if (name == null) {
            return List.of();
        }
        List<SQLObjectOperation> ops = new ArrayList<>();
        ops.add(new SQLObjectOperation(op, kind, name.parts));
        int renameIndex = findKeyword(t, name.next, "RENAME");
        if (renameIndex >= 0 && renameIndex + 1 < t.size() && t.get(renameIndex + 1).isKw("TO")) {
            NameParts newName = parseQualifiedName(t, renameIndex + 2);
            if (newName != null && !newName.parts.equals(name.parts)) {
                List<String> newParts = newName.parts;
                if (newParts.size() == 1 && name.parts.size() >= 2) {
                    // Unqualified new name belongs to the same schema as the old name
                    newParts = List.of(name.parts.get(name.parts.size() - 2), newParts.getLast());
                }
                ops.add(new SQLObjectOperation(op, kind, newParts));
            }
        }
        return ops;
    }

    private static boolean isRuleKind(@NotNull List<Tok> t, int kindIndex) {
        return kindIndex >= 0 && kindIndex < t.size() && t.get(kindIndex).isKw("RULE");
    }

    @NotNull
    private static List<SQLObjectOperation> parseIndexDdl(@NotNull List<Tok> t, int i, @NotNull Operation op) {
        if (op == Operation.DROP) {
            List<SQLObjectOperation> ops = new ArrayList<>();
            int j = i;
            while (j < t.size()) {
                Tok tok = t.get(j);
                if (tok.isPunct(';')) {
                    break;
                }
                if (tok.isKw("CASCADE") || tok.isKw("RESTRICT")) {
                    break;
                }
                if (tok.isPunct(',')) {
                    j++;
                    continue;
                }
                NameParts name = parseQualifiedName(t, j);
                if (name == null) {
                    break;
                }
                ops.add(new SQLObjectOperation(op, ObjectKind.INDEX, name.parts));
                j = name.next;
            }
            return ops.isEmpty() ? List.of(new SQLObjectOperation(op, ObjectKind.INDEX, List.of())) : ops;
        }
        if (op == Operation.CREATE) {
            NameParts indexName = null;
            if (i < t.size() && !t.get(i).isKw("ON")) {
                indexName = parseQualifiedName(t, i);
            }
            int onIndex = findKeyword(t, i, "ON");
            List<String> tableParts = null;
            if (onIndex >= 0) {
                int k = onIndex + 1;
                if (k < t.size() && t.get(k).isKw("ONLY")) {
                    k++;
                }
                NameParts tableName = parseQualifiedName(t, k);
                if (tableName != null) {
                    tableParts = tableName.parts;
                }
            }
            String objectName = indexName == null ? "index" : indexName.parts.getLast();
            List<String> parts;
            if (indexName != null && indexName.parts.size() >= 2) {
                parts = indexName.parts;
            } else if (tableParts != null) {
                parts = qualifyWithTable(tableParts, objectName);
            } else {
                parts = List.of(objectName);
            }
            return List.of(new SQLObjectOperation(op, ObjectKind.INDEX, parts));
        }
        NameParts name = parseQualifiedName(t, i);
        if (name == null) {
            return List.of();
        }
        return List.of(new SQLObjectOperation(op, ObjectKind.INDEX, name.parts));
    }

    @NotNull
    private static List<SQLObjectOperation> parseExtensionDdl(@NotNull List<Tok> t, int i, @NotNull Operation op) {
        if (op == Operation.DROP) {
            List<SQLObjectOperation> ops = new ArrayList<>();
            int j = i;
            while (j < t.size()) {
                Tok tok = t.get(j);
                if (tok.isPunct(';') || tok.isKw("CASCADE") || tok.isKw("RESTRICT")) {
                    break;
                }
                if (tok.isPunct(',')) {
                    j++;
                    continue;
                }
                NameParts name = parseQualifiedName(t, j);
                if (name == null) {
                    break;
                }
                ops.add(new SQLObjectOperation(op, ObjectKind.EXTENSION, name.parts));
                j = name.next;
            }
            return ops.isEmpty() ? List.of(new SQLObjectOperation(op, ObjectKind.EXTENSION, List.of())) : ops;
        }
        NameParts name = parseQualifiedName(t, i);
        if (name == null) {
            return List.of();
        }
        String schemaName = null;
        int schemaIndex = findKeyword(t, name.next, "SCHEMA");
        if (schemaIndex >= 0) {
            NameParts schemaNameParts = parseQualifiedName(t, schemaIndex + 1);
            if (schemaNameParts != null) {
                schemaName = schemaNameParts.parts.getLast();
            }
        }
        List<String> parts = schemaName == null ? name.parts : List.of(schemaName, name.parts.getLast());
        return List.of(new SQLObjectOperation(op, ObjectKind.EXTENSION, parts));
    }

    /**
     * Parses CREATE/ALTER/DROP statements of objects that are linked to a table by the ON clause
     * (TRIGGER, POLICY, RULE). Returns null when the table clause cannot be found.
     */
    @Nullable
    private static List<SQLObjectOperation> parseOnTableObjectDdl(
        @NotNull List<Tok> t,
        int i,
        @NotNull Operation op,
        @NotNull ObjectKind kind
    ) {
        NameParts name = parseQualifiedName(t, i);
        if (name == null) {
            return null;
        }
        int tableKeyword = kind == ObjectKind.OBJECT ? findKeyword(t, name.next, "TO") : findKeyword(t, name.next, "ON");
        if (tableKeyword < 0) {
            return List.of(new SQLObjectOperation(op, kind, name.parts));
        }
        int k = tableKeyword + 1;
        if (k < t.size() && t.get(k).isKw("ONLY")) {
            k++;
        }
        NameParts tableName = parseQualifiedName(t, k);
        if (tableName == null) {
            return List.of(new SQLObjectOperation(op, kind, name.parts));
        }
        return List.of(new SQLObjectOperation(op, kind, qualifyWithTable(tableName.parts, name.parts.getLast())));
    }

    /////////////////////////////////////////////////////////////////////////
    // COMMENT ON

    @NotNull
    private static List<SQLObjectOperation> parseComment(@NotNull List<Tok> t, int i) {
        if (i >= t.size() || !t.get(i).isKw("ON")) {
            return List.of();
        }
        i++;
        if (i >= t.size() || t.get(i).kind != TokKind.WORD) {
            return List.of();
        }
        Tok kindTok = t.get(i);
        if (kindTok.isKw("COLUMN")) {
            NameParts name = parseQualifiedName(t, i + 1);
            if (name == null) {
                return List.of();
            }
            List<String> parts = name.parts;
            if (parts.size() >= 3) {
                return List.of(new SQLObjectOperation(
                    Operation.COMMENT,
                    ObjectKind.TABLE,
                    List.of(parts.get(parts.size() - 3), parts.get(parts.size() - 2))
                ));
            }
            if (parts.size() == 2) {
                return List.of(new SQLObjectOperation(Operation.COMMENT, ObjectKind.TABLE, List.of(parts.get(0))));
            }
            return List.of(new SQLObjectOperation(Operation.COMMENT, ObjectKind.TABLE, parts));
        }
        if (kindTok.isKw("CONSTRAINT")) {
            NameParts conName = parseQualifiedName(t, i + 1);
            if (conName == null) {
                return List.of();
            }
            int onIndex = findKeyword(t, conName.next, "ON");
            if (onIndex >= 0) {
                int k = onIndex + 1;
                if (k < t.size() && t.get(k).isKw("DOMAIN")) {
                    k++;
                }
                NameParts tableName = parseQualifiedName(t, k);
                if (tableName != null) {
                    return List.of(new SQLObjectOperation(Operation.COMMENT, ObjectKind.TABLE, tableName.parts));
                }
            }
            return List.of();
        }
        KindRead kindRead = readDdlKind(t, i);
        if (kindRead == null) {
            return List.of();
        }
        ObjectKind kind = kindRead.kind;
        if (kind == ObjectKind.OTHER) {
            return List.of();
        }
        int j = kindRead.next;
        if (kind == ObjectKind.TRIGGER || kind == ObjectKind.POLICY || kindTok.isKw("RULE")) {
            NameParts name = parseQualifiedName(t, j);
            if (name == null) {
                return List.of();
            }
            int onIndex = findKeyword(t, name.next, "ON");
            if (onIndex >= 0) {
                NameParts tableName = parseQualifiedName(t, onIndex + 1);
                if (tableName != null) {
                    return List.of(new SQLObjectOperation(
                        Operation.COMMENT,
                        kind,
                        qualifyWithTable(tableName.parts, name.parts.getLast())
                    ));
                }
            }
            return List.of(new SQLObjectOperation(Operation.COMMENT, kind, name.parts));
        }
        NameParts name = parseQualifiedName(t, j);
        if (name == null) {
            return List.of();
        }
        return List.of(new SQLObjectOperation(Operation.COMMENT, kind, name.parts));
    }

    /////////////////////////////////////////////////////////////////////////
    // TRUNCATE / REFRESH MATERIALIZED VIEW

    @NotNull
    private static List<SQLObjectOperation> parseTruncate(@NotNull List<Tok> t, int i) {
        if (i < t.size() && t.get(i).isKw("TABLE")) {
            i++;
        }
        List<SQLObjectOperation> ops = new ArrayList<>();
        while (i < t.size()) {
            Tok tok = t.get(i);
            if (tok.isPunct(';')) {
                break;
            }
            if (tok.isKw("RESTART") || tok.isKw("CONTINUE") || tok.isKw("CASCADE") || tok.isKw("RESTRICT")) {
                break;
            }
            if (tok.isKw("ONLY")) {
                i++;
                continue;
            }
            if (tok.isPunct(',')) {
                i++;
                continue;
            }
            NameParts name = parseQualifiedName(t, i);
            if (name == null) {
                break;
            }
            ops.add(new SQLObjectOperation(Operation.TRUNCATE, ObjectKind.TABLE, name.parts));
            i = name.next;
        }
        if (ops.isEmpty()) {
            ops.add(new SQLObjectOperation(Operation.TRUNCATE, ObjectKind.TABLE, List.of()));
        }
        return ops;
    }

    @NotNull
    private static List<SQLObjectOperation> parseRefresh(@NotNull List<Tok> t, int i) {
        if (i + 1 >= t.size() || !t.get(i).isKw("MATERIALIZED") || !t.get(i + 1).isKw("VIEW")) {
            return List.of();
        }
        i += 2;
        if (i < t.size() && t.get(i).isKw("CONCURRENTLY")) {
            i++;
        }
        NameParts name = parseQualifiedName(t, i);
        if (name == null) {
            return List.of();
        }
        return List.of(new SQLObjectOperation(Operation.REFRESH, ObjectKind.VIEW, name.parts));
    }

    /////////////////////////////////////////////////////////////////////////
    // GRANT / REVOKE / ALTER DEFAULT PRIVILEGES

    @NotNull
    private static List<SQLObjectOperation> parsePrivilege(@NotNull List<Tok> t, int i, @NotNull Operation op) {
        if (i + 2 < t.size() && (t.get(i).isKw("GRANT") || t.get(i).isKw("ADMIN")) &&
            t.get(i + 1).isKw("OPTION") && t.get(i + 2).isKw("FOR")) {
            i += 3;
        }
        int end = findStatementEnd(t, i);
        int onIndex = findKeyword(t, i, "ON");
        if (onIndex < 0 || onIndex >= end) {
            // Role membership statement (GRANT role TO role / REVOKE role FROM role)
            return List.of(new SQLObjectOperation(op, ObjectKind.ROLE, List.of()));
        }
        int j = onIndex + 1;
        List<SQLObjectOperation> ops = new ArrayList<>();
        if (j < t.size() && t.get(j).isKw("ALL")) {
            int k = j + 1;
            if (k < t.size() && (t.get(k).isKw("TABLES") || t.get(k).isKw("SEQUENCES") || t.get(k).isKw("FUNCTIONS") ||
                t.get(k).isKw("PROCEDURES") || t.get(k).isKw("ROUTINES"))) {
                k++;
                if (k + 1 < t.size() && t.get(k).isKw("IN") && t.get(k + 1).isKw("SCHEMA")) {
                    parseSchemaNameList(t, k + 2, end, op, ops);
                    if (!ops.isEmpty()) {
                        return ops;
                    }
                }
            } else if (k < t.size() && t.get(k).isKw("SCHEMA")) {
                parseSchemaNameList(t, k + 1, end, op, ops);
                if (!ops.isEmpty()) {
                    return ops;
                }
            }
        }
        if (j < t.size() && t.get(j).isKw("SCHEMA")) {
            parseSchemaNameList(t, j + 1, end, op, ops);
            if (!ops.isEmpty()) {
                return ops;
            }
        }

        ObjectKind objKind = ObjectKind.TABLE;
        if (j < t.size() && t.get(j).kind == TokKind.WORD) {
            if (t.get(j).isKw("TABLE")) {
                objKind = ObjectKind.TABLE;
                j++;
            } else if (t.get(j).isKw("SEQUENCE")) {
                objKind = ObjectKind.SEQUENCE;
                j++;
            } else if (t.get(j).isKw("FUNCTION")) {
                objKind = ObjectKind.FUNCTION;
                j++;
            } else if (t.get(j).isKw("PROCEDURE") || t.get(j).isKw("ROUTINE")) {
                objKind = ObjectKind.PROCEDURE;
                j++;
            } else if (t.get(j).isKw("TYPE") || t.get(j).isKw("DOMAIN")) {
                objKind = ObjectKind.TYPE;
                j++;
            } else if (t.get(j).isKw("LANGUAGE")) {
                objKind = ObjectKind.OBJECT;
                j++;
            } else if (t.get(j).isKw("DATABASE")) {
                objKind = ObjectKind.DATABASE;
                j++;
            } else if (t.get(j).isKw("FOREIGN")) {
                if (j + 1 < t.size() && t.get(j + 1).isKw("TABLE")) {
                    objKind = ObjectKind.TABLE;
                    j += 2;
                } else if (j + 2 < t.size() && t.get(j + 1).isKw("DATA") && t.get(j + 2).isKw("WRAPPER")) {
                    objKind = ObjectKind.OTHER;
                    j += 3;
                } else if (j + 1 < t.size() && t.get(j + 1).isKw("SERVER")) {
                    objKind = ObjectKind.OTHER;
                    j += 2;
                }
            } else if (t.get(j).isKw("TABLESPACE") || t.get(j).isKw("PARAMETER")) {
                objKind = ObjectKind.OTHER;
                j++;
            } else if (t.get(j).isKw("LARGE") && j + 1 < t.size() && t.get(j + 1).isKw("OBJECT")) {
                objKind = ObjectKind.OTHER;
                j += 2;
            }
        }
        if (objKind == ObjectKind.OTHER) {
            return List.of(new SQLObjectOperation(op, ObjectKind.OTHER, List.of()));
        }
        int stop = findAnyKeyword(t, j, end, "TO", "FROM", "WITH");
        if (stop < 0) {
            stop = end;
        }
        int k = j;
        while (k < stop) {
            if (t.get(k).isPunct(',')) {
                k++;
                continue;
            }
            NameParts name = parseQualifiedName(t, k);
            if (name == null) {
                break;
            }
            ops.add(new SQLObjectOperation(op, objKind, name.parts));
            k = name.next;
            if (k < stop && t.get(k).isPunct('(')) {
                k = skipParens(t, k);
            }
        }
        if (ops.isEmpty()) {
            ops.add(new SQLObjectOperation(op, ObjectKind.TABLE, List.of()));
        }
        return ops;
    }

    private static void parseSchemaNameList(
        @NotNull List<Tok> t,
        int from,
        int end,
        @NotNull Operation op,
        @NotNull List<SQLObjectOperation> ops
    ) {
        int k = from;
        while (k < end && k < t.size()) {
            Tok tok = t.get(k);
            if (tok.isPunct(',')) {
                k++;
                continue;
            }
            if (tok.isKw("TO") || tok.isKw("FROM") || tok.isKw("WITH")) {
                break;
            }
            NameParts name = parseQualifiedName(t, k);
            if (name == null) {
                break;
            }
            ops.add(new SQLObjectOperation(op, ObjectKind.SCHEMA, List.of(name.parts.getLast())));
            k = name.next;
        }
    }

    @NotNull
    private static List<SQLObjectOperation> parseAlterDefaultPrivileges(@NotNull List<Tok> t, int i) {
        List<SQLObjectOperation> ops = new ArrayList<>();
        int j = i;
        while (j < t.size()) {
            if (t.get(j).isKw("FOR") && j + 1 < t.size() &&
                (t.get(j + 1).isKw("ROLE") || t.get(j + 1).isKw("USER"))) {
                j += 2;
                while (j < t.size() && !t.get(j).isKw("IN") && !t.get(j).isKw("GRANT") && !t.get(j).isKw("REVOKE")) {
                    j++;
                }
                continue;
            }
            if (t.get(j).isKw("IN") && j + 1 < t.size() && t.get(j + 1).isKw("SCHEMA")) {
                j += 2;
                while (j < t.size()) {
                    if (t.get(j).isPunct(',')) {
                        j++;
                        continue;
                    }
                    if (t.get(j).isKw("GRANT") || t.get(j).isKw("REVOKE")) {
                        break;
                    }
                    NameParts name = parseQualifiedName(t, j);
                    if (name == null) {
                        break;
                    }
                    ops.add(new SQLObjectOperation(Operation.ALTER, ObjectKind.SCHEMA, List.of(name.parts.getLast())));
                    j = name.next;
                }
                break;
            }
            if (t.get(j).isKw("GRANT") || t.get(j).isKw("REVOKE")) {
                break;
            }
            j++;
        }
        if (ops.isEmpty()) {
            ops.add(new SQLObjectOperation(Operation.ALTER, ObjectKind.TABLE, List.of()));
        }
        return ops;
    }
}
