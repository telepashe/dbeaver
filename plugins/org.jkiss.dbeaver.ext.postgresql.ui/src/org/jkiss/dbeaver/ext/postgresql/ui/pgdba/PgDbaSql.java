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

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.text.DecimalFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * SQL text helpers (quoting, escaping, statement splitting) and small formatting utilities.
 */
public final class PgDbaSql {

    private static final DateTimeFormatter DATE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIME_STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private PgDbaSql() {
    }

    @NotNull
    public static String quoteIdent(@NotNull String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    @NotNull
    public static String quoteLiteral(@Nullable String value) {
        if (value == null) {
            return "NULL";
        }
        return "'" + value.replace("'", "''") + "'";
    }

    @NotNull
    public static String qualified(@Nullable String schema, @NotNull String name) {
        return schema == null || schema.isEmpty() ? quoteIdent(name) : quoteIdent(schema) + "." + quoteIdent(name);
    }

    /**
     * Escapes a text for use inside a SQL LIKE / ILIKE pattern (ESCAPE '\').
     */
    @NotNull
    public static String escapeLike(@NotNull String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * Splits a script into statements by semicolons, respecting single/double quotes, dollar quoting and comments.
     */
    @NotNull
    public static List<String> splitStatements(@Nullable String script) {
        List<String> result = new ArrayList<>();
        if (script == null || script.isBlank()) {
            return result;
        }
        StringBuilder current = new StringBuilder();
        int len = script.length();
        int i = 0;
        while (i < len) {
            char c = script.charAt(i);
            char next = i + 1 < len ? script.charAt(i + 1) : '\0';
            // line comment
            if (c == '-' && next == '-') {
                int end = script.indexOf('\n', i);
                if (end < 0) {
                    end = len;
                }
                current.append(script, i, end);
                i = end;
                continue;
            }
            // block comment
            if (c == '/' && next == '*') {
                int end = script.indexOf("*/", i + 2);
                end = end < 0 ? len : end + 2;
                current.append(script, i, end);
                i = end;
                continue;
            }
            // single quoted string
            if (c == '\'') {
                int j = i + 1;
                while (j < len) {
                    if (script.charAt(j) == '\'') {
                        if (j + 1 < len && script.charAt(j + 1) == '\'') {
                            j += 2;
                            continue;
                        }
                        j++;
                        break;
                    }
                    j++;
                }
                current.append(script, i, Math.min(j, len));
                i = Math.min(j, len);
                continue;
            }
            // quoted identifier
            if (c == '"') {
                int j = i + 1;
                while (j < len) {
                    if (script.charAt(j) == '"') {
                        if (j + 1 < len && script.charAt(j + 1) == '"') {
                            j += 2;
                            continue;
                        }
                        j++;
                        break;
                    }
                    j++;
                }
                current.append(script, i, Math.min(j, len));
                i = Math.min(j, len);
                continue;
            }
            // dollar quoting
            if (c == '$') {
                int tagEnd = i + 1;
                while (tagEnd < len && (Character.isLetterOrDigit(script.charAt(tagEnd)) || script.charAt(tagEnd) == '_')) {
                    tagEnd++;
                }
                if (tagEnd < len && script.charAt(tagEnd) == '$') {
                    String tag = script.substring(i, tagEnd + 1);
                    int end = script.indexOf(tag, tagEnd + 1);
                    end = end < 0 ? len : end + tag.length();
                    current.append(script, i, end);
                    i = end;
                    continue;
                }
            }
            if (c == ';') {
                String stmt = current.toString().trim();
                if (!stmt.isEmpty() && !isOnlyComments(stmt)) {
                    result.add(stmt);
                }
                current.setLength(0);
                i++;
                continue;
            }
            current.append(c);
            i++;
        }
        String tail = current.toString().trim();
        if (!tail.isEmpty() && !isOnlyComments(tail)) {
            result.add(tail);
        }
        return result;
    }

    public static boolean isOnlyComments(@NotNull String text) {
        String stripped = text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)--.*$", "").trim();
        return stripped.isEmpty();
    }

    @NotNull
    public static String oneLine(@Nullable String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("\\s+", " ").trim();
    }

    @NotNull
    public static String truncate(@Nullable String value, int max) {
        if (value == null) {
            return "";
        }
        if (value.length() <= max) {
            return value;
        }
        return value.substring(0, Math.max(0, max - 1)) + "…";
    }

    @NotNull
    public static String bytes(long size) {
        if (size < 0) {
            return "-";
        }
        if (size < 1024) {
            return size + " B";
        }
        double value = size;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return new DecimalFormat(value >= 100 ? "#0" : "#0.0").format(value) + " " + units[unit];
    }

    @NotNull
    public static String number(@Nullable Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return String.valueOf(d);
            }
            if (Math.abs(d) >= 1000) {
                return new DecimalFormat("#,##0.0").format(d);
            }
            return new DecimalFormat("0.##").format(d);
        }
        if (value instanceof Number n) {
            return new DecimalFormat("#,##0").format(n.longValue());
        }
        return String.valueOf(value);
    }

    @NotNull
    public static String formatTimestamp(@Nullable Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof java.sql.Timestamp ts) {
            return TIME_STAMP.format(ts.toLocalDateTime());
        }
        if (value instanceof java.sql.Date) {
            return value.toString();
        }
        if (value instanceof OffsetDateTime odt) {
            return TIME_STAMP.format(odt.atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime());
        }
        if (value instanceof LocalDateTime ldt) {
            return TIME_STAMP.format(ldt);
        }
        if (value instanceof Instant instant) {
            return TIME_STAMP.format(LocalDateTime.ofInstant(instant, ZoneId.systemDefault()));
        }
        String s = String.valueOf(value);
        if (s.length() >= 19 && s.charAt(4) == '-' && s.charAt(7) == '-') {
            return s.substring(0, 19);
        }
        return s;
    }

    @NotNull
    public static String nowText() {
        return TIME_STAMP.format(LocalDateTime.now());
    }

    @NotNull
    public static String nowIso() {
        return OffsetDateTime.now().withNano(0).toString();
    }

    @NotNull
    public static String todayStamp() {
        return DATE_STAMP.format(LocalDate.now());
    }

    @Nullable
    public static Instant parseIso(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (RuntimeException ignored) {
            // try next format
        }
        try {
            return LocalDateTime.parse(text.replace(' ', 'T')).atZone(ZoneId.systemDefault()).toInstant();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public static long parseLong(@Nullable Object value, long def) {
        if (value == null) {
            return def;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static double parseDouble(@Nullable Object value, double def) {
        if (value == null) {
            return def;
        }
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @NotNull
    public static String roleStateLabel(@NotNull String state) {
        return switch (state) {
            case "expired" -> "만료";
            case "expiring" -> "30일 내 임박";
            case "valid" -> "정상";
            case "never" -> "무기한";
            default -> state;
        };
    }
}
