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

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBDatabaseException;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreDatabase;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreExecutionContext;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreObject;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreProcedure;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreSchema;
import org.jkiss.dbeaver.ext.postgresql.model.PostgreTableBase;
import org.jkiss.dbeaver.model.exec.DBCExecutionPurpose;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCResultSet;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCSession;
import org.jkiss.dbeaver.model.exec.jdbc.JDBCStatement;
import org.jkiss.dbeaver.model.impl.jdbc.JDBCUtils;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.utils.CommonUtils;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "Where used" lookup for PostgreSQL objects via pg_depend (views, materialized views, functions, triggers, FKs).
 */
public final class PostgreDependentsSupport {

    private static final String REF_CLASS_RELATION = "pg_catalog.pg_class";
    private static final String REF_CLASS_PROCEDURE = "pg_catalog.pg_proc";

    private PostgreDependentsSupport() {
    }

    /**
     * One object that references (depends on) the target object.
     */
    public static final class DependentItem {

        private final String kind;
        private final String schemaName;
        private final String objectName;
        private final long objectOid;
        private final String detail;

        public DependentItem(
            @NotNull String kind,
            @NotNull String schemaName,
            @NotNull String objectName,
            long objectOid,
            @NotNull String detail
        ) {
            this.kind = kind;
            this.schemaName = schemaName;
            this.objectName = objectName;
            this.objectOid = objectOid;
            this.detail = detail;
        }

        @NotNull
        public String getKind() {
            return kind;
        }

        @NotNull
        public String getKindLabel() {
            return switch (kind) {
                case "VIEW" -> "뷰";
                case "MATERIALIZED VIEW" -> "머티리얼라이즈드 뷰";
                case "FUNCTION" -> "함수";
                case "TRIGGER" -> "트리거";
                case "FOREIGN KEY" -> "외래키";
                default -> kind;
            };
        }

        int getKindOrder() {
            return switch (kind) {
                case "VIEW" -> 0;
                case "MATERIALIZED VIEW" -> 1;
                case "FUNCTION" -> 2;
                case "TRIGGER" -> 3;
                case "FOREIGN KEY" -> 4;
                default -> 9;
            };
        }

        @NotNull
        public String getSchemaName() {
            return schemaName;
        }

        @NotNull
        public String getObjectName() {
            return objectName;
        }

        public long getObjectOid() {
            return objectOid;
        }

        @NotNull
        public String getDetail() {
            return detail;
        }

        public boolean isProcedure() {
            return "FUNCTION".equals(kind);
        }
    }

    @NotNull
    public static List<DependentItem> loadDependents(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PostgreObject target
    ) throws DBException {
        String refClass;
        if (target instanceof PostgreProcedure) {
            refClass = REF_CLASS_PROCEDURE;
        } else if (target instanceof PostgreTableBase) {
            refClass = REF_CLASS_RELATION;
        } else {
            return Collections.emptyList();
        }
        long targetOid = target.getObjectId();
        PostgreDatabase database = target.getDatabase();
        String sql = buildDependentsQuery(refClass, targetOid);
        PostgreExecutionContext metaContext = database.getMetaContext();

        Map<String, DependentItem> items = new LinkedHashMap<>();
        try (JDBCSession session = metaContext.openSession(monitor, DBCExecutionPurpose.META, "Find referencing objects")) {
            try (JDBCStatement statement = session.createStatement();
                 JDBCResultSet resultSet = statement.executeQuery(sql)) {
                while (resultSet.next()) {
                    String kind = CommonUtils.notEmpty(JDBCUtils.safeGetString(resultSet, "kind"));
                    String schemaName = CommonUtils.notEmpty(JDBCUtils.safeGetString(resultSet, "schema_name"));
                    String objectName = CommonUtils.notEmpty(JDBCUtils.safeGetString(resultSet, "object_name"));
                    long objectOid = JDBCUtils.safeGetLong(resultSet, "object_oid");
                    String detail = CommonUtils.notEmpty(JDBCUtils.safeGetString(resultSet, "detail"));
                    String key = kind + "|" + schemaName + "|" + objectName + "|" + objectOid + "|" + detail;
                    items.putIfAbsent(key, new DependentItem(kind, schemaName, objectName, objectOid, detail));
                }
            }
        } catch (SQLException e) {
            throw new DBDatabaseException(e, target.getDataSource());
        }

        List<DependentItem> result = new ArrayList<>(items.values());
        result.sort(Comparator
            .comparingInt(DependentItem::getKindOrder)
            .thenComparing(DependentItem::getSchemaName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(DependentItem::getObjectName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(DependentItem::getDetail, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    /**
     * Builds the pg_depend query. The class id and OID are constants produced by DBeaver (never user input).
     */
    private static String buildDependentsQuery(@NotNull String refClass, long targetOid) {
        return "WITH tgt AS (\n"
            + "    SELECT CAST('" + refClass + "' AS pg_catalog.regclass) AS refclass, " + targetOid + "::pg_catalog.oid AS refoid\n"
            + ")\n"
            + "SELECT CASE WHEN c.relkind = 'm' THEN 'MATERIALIZED VIEW' ELSE 'VIEW' END AS kind,\n"
            + "       n.nspname AS schema_name, c.relname AS object_name, c.oid AS object_oid, '' AS detail\n"
            + "  FROM pg_catalog.pg_depend d\n"
            + "  JOIN pg_catalog.pg_rewrite r ON d.classid = 'pg_catalog.pg_rewrite'::pg_catalog.regclass AND d.objid = r.oid\n"
            + "  JOIN pg_catalog.pg_class c ON c.oid = r.ev_class\n"
            + "  JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
            + "  CROSS JOIN tgt\n"
            + " WHERE d.refclassid = tgt.refclass AND d.refobjid = tgt.refoid\n"
            + "   AND c.relkind IN ('v', 'm')\n"
            + "   AND NOT (d.refclassid = 'pg_catalog.pg_class'::pg_catalog.regclass AND c.oid = tgt.refoid)\n"
            + "UNION ALL\n"
            + "SELECT 'TRIGGER' AS kind, n.nspname, c.relname, c.oid, t.tgname\n"
            + "  FROM pg_catalog.pg_depend d\n"
            + "  JOIN pg_catalog.pg_trigger t ON d.classid = 'pg_catalog.pg_trigger'::pg_catalog.regclass AND d.objid = t.oid\n"
            + "  JOIN pg_catalog.pg_class c ON c.oid = t.tgrelid\n"
            + "  JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
            + "  CROSS JOIN tgt\n"
            + " WHERE d.refclassid = tgt.refclass AND d.refobjid = tgt.refoid\n"
            + "   AND NOT t.tgisinternal\n"
            + "UNION ALL\n"
            + "SELECT 'FOREIGN KEY' AS kind, n.nspname, c.relname, c.oid, con.conname\n"
            + "  FROM pg_catalog.pg_constraint con\n"
            + "  JOIN pg_catalog.pg_class c ON c.oid = con.conrelid\n"
            + "  JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace\n"
            + "  CROSS JOIN tgt\n"
            + " WHERE con.contype = 'f' AND con.confrelid = tgt.refoid\n"
            + "   AND tgt.refclass = 'pg_catalog.pg_class'::pg_catalog.regclass\n"
            + "UNION ALL\n"
            + "SELECT 'FUNCTION' AS kind, n.nspname, p.proname, p.oid,\n"
            + "       pg_catalog.pg_get_function_identity_arguments(p.oid)\n"
            + "  FROM pg_catalog.pg_depend d\n"
            + "  JOIN pg_catalog.pg_proc p ON p.oid = d.objid\n"
            + "  JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace\n"
            + "  CROSS JOIN tgt\n"
            + " WHERE d.classid = 'pg_catalog.pg_proc'::pg_catalog.regclass\n"
            + "   AND d.refclassid = tgt.refclass AND d.refobjid = tgt.refoid\n"
            + "   AND p.oid <> tgt.refoid\n";
    }

    @Nullable
    public static DBSObject resolveDependentObject(
        @NotNull DBRProgressMonitor monitor,
        @NotNull PostgreDatabase database,
        @NotNull DependentItem item
    ) throws DBException {
        PostgreSchema schema = null;
        for (PostgreSchema candidate : database.getSchemas(monitor)) {
            if (candidate.getName().equals(item.getSchemaName())) {
                schema = candidate;
                break;
            }
            if (schema == null && candidate.getName().equalsIgnoreCase(item.getSchemaName())) {
                schema = candidate;
            }
        }
        if (schema == null) {
            return null;
        }
        if (item.isProcedure()) {
            PostgreProcedure byName = null;
            for (PostgreProcedure procedure : schema.getProceduresCache().getAllObjects(monitor, schema)) {
                if (procedure.getObjectId() == item.getObjectOid()) {
                    return procedure;
                }
                if (byName == null && procedure.getName().equalsIgnoreCase(item.getObjectName())) {
                    byName = procedure;
                }
            }
            return byName;
        }
        PostgreTableBase byName = null;
        for (PostgreTableBase table : schema.getTableCache().getAllObjects(monitor, schema)) {
            if (table.getObjectId() == item.getObjectOid()) {
                return table;
            }
            if (byName == null && table.getName().equalsIgnoreCase(item.getObjectName())) {
                byName = table;
            }
        }
        return byName;
    }
}
