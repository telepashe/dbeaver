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

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) plan parser, bottleneck analyzer (pgMustard-style self time / misestimate /
 * spill / buffers advice) and offline single-file HTML export (PEV2 with inlined assets, built-in fallback viewer).
 */
public final class PgDbaExplainPlan {

    private static final Gson GSON = new Gson();
    private static final String PEV2_VERSION = "1.25.0";
    private static final String VUE_URL = "https://cdn.jsdelivr.net/npm/vue@3.5.13/dist/vue.global.prod.js";
    private static final String BOOTSTRAP_URL = "https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/css/bootstrap.min.css";
    private static final String PEV2_JS_URL = "https://cdn.jsdelivr.net/npm/pev2@" + PEV2_VERSION + "/dist/pev2.umd.js";
    private static final String PEV2_CSS_URL = "https://cdn.jsdelivr.net/npm/pev2@" + PEV2_VERSION + "/dist/pev2.css";

    public static final class Node {
        public int index;
        public int depth;
        public String nodeType = "";
        public String relation = "";
        public String alias = "";
        public String indexName = "";
        public String sortMethod = "";
        public String sortSpaceType = "";
        public String strategy = "";
        public String joinType = "";
        public String parentRelationship = "";
        public String subplanName = "";
        public double startupCost;
        public double totalCost;
        public double planRows;
        public double planWidth;
        public double actualStartupMs;
        public double actualTotalMs;
        public double actualRows;
        public double actualLoops = 1;
        public long sharedHit;
        public long sharedRead;
        public long sharedDirtied;
        public long sharedWritten;
        public long localHit;
        public long localRead;
        public long tempRead;
        public long tempWritten;
        public long ownSharedHit;
        public long ownSharedRead;
        public double inclusiveMs;
        public double selfMs;
        public double selfPct;
        public double estRowsAllLoops;
        public double actRowsAllLoops;
        public double misEstimateRatio = 1;
        public long rowsRemovedByFilter = -1;
        public long rowsRemovedByJoinFilter = -1;
        public String filter = "";
        public String indexCond = "";
        public String hashCond = "";
        public String joinFilter = "";
        public String sortKey = "";
        public int hashBatches;
        public int originalHashBatches;
        public long peakMemoryKb;
        public long heapFetches = -1;
        public List<Node> children = new ArrayList<>();
        public Node parent;

        @NotNull
        public String label() {
            StringBuilder text = new StringBuilder();
            text.append(nodeType);
            if (!relation.isEmpty()) {
                text.append(" on ").append(relation);
                if (!alias.isEmpty() && !alias.equals(relation)) {
                    text.append(" ").append(alias);
                }
            }
            if (!indexName.isEmpty()) {
                text.append(" using ").append(indexName);
            }
            if (!joinType.isEmpty()) {
                text.append(" (").append(joinType).append(")");
            }
            if (!subplanName.isEmpty()) {
                text.append(" [").append(subplanName).append("]");
            }
            return text.toString();
        }
    }

    public static final class Advice {
        public double score;
        public String title = "";
        public String detail = "";
        public String remediation = "";

        public Advice(double score, String title, String detail, String remediation) {
            this.score = score;
            this.title = title;
            this.detail = detail;
            this.remediation = remediation;
        }
    }

    private String rawJson = "";
    private String query = "";
    private JsonObject rootWrapper;
    private double planningTimeMs = -1;
    private double executionTimeMs = -1;
    private double jitTimeMs = -1;
    private boolean hasActualTimes;
    private Node root;
    private double totalSharedHit;
    private double totalSharedRead;
    private double totalTempRead;
    private double totalTempWritten;
    private double cacheHitPct = -1;
    private final List<Node> nodes = new ArrayList<>();
    private final List<Node> selfTimeRanking = new ArrayList<>();
    private final List<Advice> advice = new ArrayList<>();

    @NotNull
    public static PgDbaExplainPlan parse(@NotNull String jsonText, @Nullable String queryText) throws IOException {
        PgDbaExplainPlan plan = new PgDbaExplainPlan();
        plan.rawJson = jsonText;
        plan.query = queryText == null ? "" : queryText;
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(jsonText);
        } catch (RuntimeException e) {
            throw new IOException("EXPLAIN JSON을 해석할 수 없습니다: " + e.getMessage(), e);
        }
        JsonObject wrapper = null;
        if (parsed.isJsonArray()) {
            JsonArray array = parsed.getAsJsonArray();
            if (array.size() > 0 && array.get(0).isJsonObject()) {
                wrapper = array.get(0).getAsJsonObject();
            }
        } else if (parsed.isJsonObject()) {
            wrapper = parsed.getAsJsonObject();
        }
        if (wrapper == null) {
            throw new IOException("EXPLAIN JSON 형식이 아닙니다 (최상위가 배열/객체가 아님).");
        }
        if (!wrapper.has("Plan") && wrapper.has("Node Type")) {
            JsonObject wrapperCopy = new JsonObject();
            wrapperCopy.add("Plan", wrapper);
            wrapper = wrapperCopy;
        }
        if (!wrapper.has("Plan") || !wrapper.get("Plan").isJsonObject()) {
            throw new IOException("EXPLAIN JSON에 Plan 객체가 없습니다.");
        }
        plan.rootWrapper = wrapper;
        plan.planningTimeMs = dbl(wrapper, "Planning Time", -1);
        plan.executionTimeMs = dbl(wrapper, "Execution Time", -1);
        plan.hasActualTimes = plan.executionTimeMs >= 0;
        plan.root = parseNode(wrapper.getAsJsonObject("Plan"), null, 0, plan);
        plan.analyze();
        return plan;
    }

    private static Node parseNode(JsonObject object, @Nullable Node parent, int depth, PgDbaExplainPlan plan) {
        Node node = new Node();
        node.index = plan.nodes.size();
        node.depth = depth;
        node.parent = parent;
        node.nodeType = nvl(str(object, "Node Type"));
        node.relation = nvl(str(object, "Relation Name"));
        node.alias = nvl(str(object, "Alias"));
        node.indexName = nvl(str(object, "Index Name"));
        node.sortMethod = nvl(str(object, "Sort Method"));
        node.sortSpaceType = nvl(str(object, "Sort Space Type"));
        node.strategy = nvl(str(object, "Strategy"));
        node.joinType = nvl(str(object, "Join Type"));
        node.parentRelationship = nvl(str(object, "Parent Relationship"));
        node.subplanName = nvl(str(object, "Subplan Name"));
        node.startupCost = dbl(object, "Startup Cost", 0);
        node.totalCost = dbl(object, "Total Cost", 0);
        node.planRows = dbl(object, "Plan Rows", 0);
        node.planWidth = dbl(object, "Plan Width", 0);
        node.actualStartupMs = dbl(object, "Actual Startup Time", 0);
        node.actualTotalMs = dbl(object, "Actual Total Time", 0);
        node.actualRows = dbl(object, "Actual Rows", 0);
        double loops = dbl(object, "Actual Loops", 1);
        node.actualLoops = loops <= 0 ? 1 : loops;
        node.sharedHit = lng(object, "Shared Hit Blocks", 0);
        node.sharedRead = lng(object, "Shared Read Blocks", 0);
        node.sharedDirtied = lng(object, "Shared Dirtied Blocks", 0);
        node.sharedWritten = lng(object, "Shared Written Blocks", 0);
        node.localHit = lng(object, "Local Hit Blocks", 0);
        node.localRead = lng(object, "Local Read Blocks", 0);
        node.tempRead = lng(object, "Temp Read Blocks", 0);
        node.tempWritten = lng(object, "Temp Written Blocks", 0);
        node.rowsRemovedByFilter = lng(object, "Rows Removed by Filter", -1);
        node.rowsRemovedByJoinFilter = lng(object, "Rows Removed by Join Filter", -1);
        node.filter = nvl(str(object, "Filter"));
        node.indexCond = nvl(str(object, "Index Cond"));
        node.hashCond = nvl(str(object, "Hash Cond"));
        node.joinFilter = nvl(str(object, "Join Filter"));
        node.sortKey = nvl(str(object, "Sort Key"));
        node.hashBatches = (int) lng(object, "Hash Batches", 0);
        node.originalHashBatches = (int) lng(object, "Original Hash Batches", 0);
        node.peakMemoryKb = lng(object, "Peak Memory Usage", 0);
        node.heapFetches = lng(object, "Heap Fetches", -1);
        plan.nodes.add(node);

        JsonElement plansElement = object.get("Plans");
        if (plansElement != null && plansElement.isJsonArray()) {
            for (JsonElement childElement : plansElement.getAsJsonArray()) {
                if (childElement.isJsonObject()) {
                    node.children.add(parseNode(childElement.getAsJsonObject(), node, depth + 1, plan));
                }
            }
        }
        return node;
    }

    private void analyze() {
        // bottom-up inclusive/self time and own buffers
        computeSelfTime(root);
        totalSharedHit = root.sharedHit;
        totalSharedRead = root.sharedRead;
        totalTempRead = root.tempRead;
        totalTempWritten = root.tempWritten;
        double totalBlocks = totalSharedHit + totalSharedRead;
        cacheHitPct = totalBlocks > 0 ? 100.0 * totalSharedHit / totalBlocks : -1;
        double executionBase = executionTimeMs > 0 ? executionTimeMs : root.inclusiveMs;
        for (Node node : nodes) {
            node.selfPct = executionBase > 0 ? 100.0 * node.selfMs / executionBase : 0;
            node.estRowsAllLoops = node.planRows * node.actualLoops;
            node.actRowsAllLoops = node.actualRows * node.actualLoops;
            double est = node.estRowsAllLoops;
            double act = node.actRowsAllLoops;
            double ratio = (Math.max(act, 1) / Math.max(est, 1));
            if (ratio < 1) {
                ratio = 1 / ratio;
            }
            node.misEstimateRatio = ratio;
        }
        selfTimeRanking.clear();
        selfTimeRanking.addAll(nodes);
        if (hasActualTimes) {
            selfTimeRanking.sort(Comparator.comparingDouble((Node n) -> n.selfMs).reversed());
        } else {
            selfTimeRanking.sort(Comparator.comparingDouble((Node n) -> n.totalCost).reversed());
        }
        buildAdvice();
    }

    private void computeSelfTime(@Nullable Node node) {
        if (node == null) {
            return;
        }
        double childInclusive = 0;
        long childHit = 0;
        long childRead = 0;
        for (Node child : node.children) {
            computeSelfTime(child);
            childInclusive += child.inclusiveMs;
            childHit += child.sharedHit;
            childRead += child.sharedRead;
        }
        node.inclusiveMs = node.actualTotalMs * node.actualLoops;
        node.selfMs = Math.max(0, node.inclusiveMs - childInclusive);
        node.ownSharedHit = Math.max(0, node.sharedHit - childHit);
        node.ownSharedRead = Math.max(0, node.sharedRead - childRead);
    }

    private void buildAdvice() {
        advice.clear();
        double executionBase = executionTimeMs > 0 ? executionTimeMs : root.inclusiveMs;
        for (Node node : nodes) {
            // 1. disk sort
            String sortMethodLower = node.sortMethod.toLowerCase(Locale.ROOT);
            if (sortMethodLower.contains("external") || sortMethodLower.contains("disk")) {
                double score = node.tempWritten > 0 || sortMethodLower.contains("disk") ? 5 : 4;
                advice.add(new Advice(score, "디스크 정렬 (Sort spill)",
                    node.label() + " — Sort Method: " + node.sortMethod + ", Sort Space: " + node.peakMemoryKb + " kB ("
                        + node.sortSpaceType + "), temp written " + node.tempWritten + " blocks, rows " + fmt(node.actRowsAllLoops),
                    "work_mem 상향을 검토하거나 ORDER BY/Sort Key 컬럼에 맞는 인덱스로 정렬을 제거하세요. Sort Key: " + PgDbaSql.truncate(node.sortKey, 200)));
            }
            // 2. hash batches
            if (node.hashBatches > 1 || node.originalHashBatches > 1) {
                advice.add(new Advice(4, "Hash spill (Hash Batches > 1)",
                    node.label() + " — Hash Batches " + node.hashBatches + " / Original " + node.originalHashBatches
                        + ", Peak Memory " + node.peakMemoryKb + " kB",
                    "work_mem 상향 또는 조인 키 인덱스로 Hash Join 대신 Index/Nested Loop을 유도하세요 (Hash Cond: "
                        + PgDbaSql.truncate(node.hashCond, 160) + ")."));
            }
            // 3. temp blocks without sort method
            if (node.tempWritten > 0 && sortMethodLower.isEmpty() && node.hashBatches <= 1) {
                advice.add(new Advice(3, "Temp 블록 디스크 기록 (spill)",
                    node.label() + " — Temp Written " + node.tempWritten + " blocks, Temp Read " + node.tempRead + " blocks",
                    "중간 결과가 work_mem을 초과했습니다. work_mem 상향 또는 쿼리 단순화/인덱스 추가를 검토하세요."));
            }
            // 4. row estimate misestimate
            if (hasActualTimes && node.misEstimateRatio >= 10
                && (Math.max(node.estRowsAllLoops, node.actRowsAllLoops) >= 10 || node.misEstimateRatio >= 100)) {
                double score = node.misEstimateRatio >= 1000 ? 5 : node.misEstimateRatio >= 100 ? 4 : 3;
                advice.add(new Advice(score, "행 추정 오차 (est " + fmt(node.estRowsAllLoops) + " → actual " + fmt(node.actRowsAllLoops) + ")",
                    node.label() + " — 추정/실제 배율 " + String.format(Locale.ROOT, "%.1f배", node.misEstimateRatio)
                        + ", self " + ms(node.selfMs) + " (" + pct(node.selfPct) + ")",
                    "통계 갱신(ANALYZE " + (node.relation.isEmpty() ? "테이블" : node.relation) + "), 확장 통계(CREATE STATISTICS), 조건 선택도·상관관계를 확인하세요."));
            }
            // 5. Seq Scan with filter discarding rows
            if ("Seq Scan".equals(node.nodeType) && node.rowsRemovedByFilter > 0 && hasActualTimes) {
                double kept = Math.max(node.actualRows, 1);
                if (node.rowsRemovedByFilter > kept * 0.9) {
                    double score = node.selfPct >= 20 ? 4 : 3;
                    advice.add(new Advice(score, "Seq Scan이 대부분의 행을 버림",
                        node.label() + " — 필터로 제거 " + fmt(node.rowsRemovedByFilter) + "행 / 반환 " + fmt(node.actualRows)
                            + "행, self " + ms(node.selfMs) + " (" + pct(node.selfPct) + ")",
                        "Filter: " + PgDbaSql.truncate(node.filter, 200) + " → 필터 컬럼에 부분/복합 인덱스(또는 통계)를 검토하세요."));
                } else if (node.selfPct >= 30 && node.actRowsAllLoops >= 1000) {
                    advice.add(new Advice(2, "큰 Seq Scan이 병목",
                        node.label() + " — rows " + fmt(node.actRowsAllLoops) + ", self " + ms(node.selfMs) + " (" + pct(node.selfPct) + ")",
                        "WHERE/JOIN 조건을 커버하는 인덱스가 있는지 확인하세요."));
                }
            }
            // 6. Index Only Scan heap fetches
            if ("Index Only Scan".equals(node.nodeType) && node.heapFetches > 0 && node.heapFetches > Math.max(node.actualRows, 1)) {
                advice.add(new Advice(node.selfPct >= 20 ? 3 : 2, "Index Only Scan heap fetch 과다",
                    node.label() + " — Heap Fetches " + fmt(node.heapFetches) + " / rows " + fmt(node.actRowsAllLoops),
                    "visibility map가 미갱신 상태입니다. VACUUM (또는 autovacuum 지연 확인) 후 재시도하세요."));
            }
            // 7. Nested Loop with many loops on inner side
            if ("Nested Loop".equals(node.nodeType) && node.children.size() >= 2) {
                Node inner = node.children.get(1);
                if (inner.actualLoops >= 1000 && inner.selfMs > executionBase * 0.2) {
                    advice.add(new Advice(3, "Nested Loop 반복 과다",
                        node.label() + " — 내부 노드 " + inner.nodeType + " 반복 " + fmt(inner.actualLoops) + "회, self " + ms(inner.selfMs),
                        "조인 키에 인덱스를 확인하거나 Hash Join이 유리한지 검토하세요 (또는 대량 조인 순서/통계)."));
                }
            }
            // 8. Join Filter discarding many rows
            if (node.rowsRemovedByJoinFilter > 0) {
                double kept = Math.max(node.actualRows, 1);
                if (node.rowsRemovedByJoinFilter > kept * 2) {
                    advice.add(new Advice(2, "Join Filter로 대부분의 행 제거",
                        node.label() + " — Join Filter 제거 " + fmt(node.rowsRemovedByJoinFilter) + "행 / 반환 " + fmt(node.actualRows),
                        "조인 조건을 ON 절로 옮기거나 조인 순서를 바꾸고, 조인 키 인덱스를 확인하세요."));
                }
            }
            // 9. In-memory sort of large row set
            if (!node.sortMethod.isEmpty() && !sortMethodLower.contains("external") && !sortMethodLower.contains("disk")
                && node.peakMemoryKb >= 1024 && node.sortKey.length() > 0) {
                advice.add(new Advice(2, "메모리 정렬 비용 (Sort)",
                    node.label() + " — " + node.sortMethod + ", " + node.peakMemoryKb + " kB, rows " + fmt(node.actRowsAllLoops),
                    "Sort Key(" + PgDbaSql.truncate(node.sortKey, 160) + ")를 선두로 하는 인덱스로 정렬을 제거할 수 있는지 검토하세요."));
            }
        }
        // global cache hit
        if (cacheHitPct >= 0 && cacheHitPct < 90 && totalSharedRead > 100) {
            advice.add(new Advice(3, "버퍼 캐시 적중률 낮음 (" + String.format(Locale.ROOT, "%.1f%%", cacheHitPct) + ")",
                "Shared Hit " + fmt(totalSharedHit) + " blocks (" + PgDbaSql.bytes((long) totalSharedHit * 8192) + ") / Read "
                    + fmt(totalSharedRead) + " blocks (" + PgDbaSql.bytes((long) totalSharedRead * 8192) + ")",
                "shared_buffers·캐시 크기, 반복 스캔(누락 인덱스), 테이블 bloat를 확인하세요."));
        }
        // planning time
        if (planningTimeMs > 0 && executionTimeMs > 0 && planningTimeMs > executionTimeMs * 0.2 && planningTimeMs > 10) {
            advice.add(new Advice(2, "Planning Time 비중 높음",
                "Planning " + ms(planningTimeMs) + " / Execution " + ms(executionTimeMs),
                "prepared statement 사용, 많은 파티션/조인/expressional index 실험, gen_plan/통계 확인을 검토하세요."));
        }
        // top self-time node
        if (!selfTimeRanking.isEmpty() && hasActualTimes) {
            Node top = selfTimeRanking.get(0);
            if (top.selfPct >= 40 && executionBase > 0) {
                advice.add(new Advice(2, "최대 병목 노드: " + top.nodeType,
                    top.label() + " — self " + ms(top.selfMs) + " (" + pct(top.selfPct) + "), loops " + fmt(top.actualLoops),
                    "이 노드의 필터/인덱스/정렬 조건을 우선 점검하세요."));
            }
        }
        advice.sort(Comparator.comparingDouble((Advice a) -> a.score).reversed());
        if (advice.size() > 15) {
            advice.subList(15, advice.size()).clear();
        }
    }

    // --------------------------------------------------------------- getters

    public String getRawJson() {
        return rawJson;
    }

    public String getQuery() {
        return query;
    }

    public double getPlanningTimeMs() {
        return planningTimeMs;
    }

    public double getExecutionTimeMs() {
        return executionTimeMs;
    }

    public boolean hasActualTimes() {
        return hasActualTimes;
    }

    public Node getRoot() {
        return root;
    }

    public List<Node> getNodes() {
        return nodes;
    }

    public List<Node> getSelfTimeRanking() {
        return selfTimeRanking;
    }

    public List<Advice> getAdvice() {
        return advice;
    }

    public double getTotalSharedHit() {
        return totalSharedHit;
    }

    public double getTotalSharedRead() {
        return totalSharedRead;
    }

    public double getTotalTempWritten() {
        return totalTempWritten;
    }

    public double getCacheHitPct() {
        return cacheHitPct;
    }

    @NotNull
    public String summaryText() {
        StringBuilder text = new StringBuilder();
        text.append("Execution Time: ").append(executionTimeMs >= 0 ? ms(executionTimeMs) : "(EXPLAIN만 — ANALYZE 실행 안 됨)")
            .append(" · Planning Time: ").append(planningTimeMs >= 0 ? ms(planningTimeMs) : "-").append("\n");
        text.append("Buffers: Shared Hit ").append(fmt(totalSharedHit)).append(" (").append(PgDbaSql.bytes((long) totalSharedHit * 8192))
            .append(") · Shared Read ").append(fmt(totalSharedRead)).append(" (").append(PgDbaSql.bytes((long) totalSharedRead * 8192)).append(")")
            .append(" · Cache Hit ").append(cacheHitPct >= 0 ? String.format(Locale.ROOT, "%.1f%%", cacheHitPct) : "-").append("\n");
        text.append("Temp: Read ").append(fmt(totalTempRead)).append(" blocks · Written ").append(fmt(totalTempWritten))
            .append(" blocks · 노드 ").append(nodes.size()).append("개 · 조언 ").append(advice.size()).append("건");
        if (jitTimeMs >= 0) {
            text.append(" · JIT ").append(ms(jitTimeMs));
        }
        return text.toString();
    }

    @NotNull
    public static String ms(double value) {
        if (value >= 1000) {
            return String.format(Locale.ROOT, "%.2f s", value / 1000.0);
        }
        return String.format(Locale.ROOT, "%.3f ms", value);
    }

    @NotNull
    public static String pct(double value) {
        return String.format(Locale.ROOT, "%.1f%%", value);
    }

    @NotNull
    public static String fmt(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.001) {
            return String.format(Locale.ROOT, "%,.0f", value);
        }
        return String.format(Locale.ROOT, "%,.1f", value);
    }

    @NotNull
    private static String nvl(@Nullable String value) {
        return value == null ? "" : value;
    }

    @Nullable
    private static String str(@NotNull JsonObject object, @NotNull String key) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive()) {
            return element.getAsString();
        }
        return element.toString();
    }

    private static double dbl(@NotNull JsonObject object, @NotNull String key, double def) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) {
            return def;
        }
        try {
            return element.getAsDouble();
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static long lng(@NotNull JsonObject object, @NotNull String key, long def) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) {
            return def;
        }
        try {
            return element.getAsLong();
        } catch (RuntimeException e) {
            return def;
        }
    }

    // ------------------------------------------------------------ HTML export

    /**
     * Builds a single self-contained offline HTML page: PEV2 (Vue + Bootstrap + pev2 bundle inlined from local cache,
     * downloaded once from jsDelivr) when assets are available, otherwise a built-in viewer.
     *
     * @return HTML and whether it is the PEV2 version (returned via {@link ExportResult})
     */
    @NotNull
    public ExportResult buildOfflineHtml() {
        String title = "PG DBA EXPLAIN — " + PgDbaSql.nowText();
        try {
            String vue = loadAsset("vue-3.5.13.global.prod.js", VUE_URL);
            String bootstrapCss = loadAsset("bootstrap-5.3.3.min.css", BOOTSTRAP_URL);
            String pev2Js = loadAsset("pev2-" + PEV2_VERSION + ".umd.js", PEV2_JS_URL);
            String pev2Css = loadAsset("pev2-" + PEV2_VERSION + ".css", PEV2_CSS_URL);
            String html = buildPev2Html(title, vue, bootstrapCss, pev2Js, pev2Css, rawJson, query);
            return new ExportResult(html, true);
        } catch (Exception e) {
            // offline fallback
            String html = buildBuiltInHtml(title);
            return new ExportResult(html, false);
        }
    }

    public static final class ExportResult {
        public final String html;
        public final boolean pev2;

        public ExportResult(String html, boolean pev2) {
            this.html = html;
            this.pev2 = pev2;
        }
    }

    @NotNull
    private static String loadAsset(@NotNull String fileName, @NotNull String url) throws IOException {
        Path dir = PgDbaLocalStore.cacheDir().resolve("pev2-" + PEV2_VERSION);
        Files.createDirectories(dir);
        Path file = dir.resolve(fileName);
        if (Files.isRegularFile(file) && Files.size(file) > 1024) {
            return Files.readString(file, StandardCharsets.UTF_8);
        }
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200 || response.body() == null || response.body().length() < 1024) {
                throw new IOException("HTTP " + response.statusCode() + " for " + url);
            }
            String body = response.body();
            Files.writeString(file, body, StandardCharsets.UTF_8);
            return body;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    @NotNull
    private static String buildPev2Html(
        @NotNull String title,
        @NotNull String vue,
        @NotNull String bootstrapCss,
        @NotNull String pev2Js,
        @NotNull String pev2Css,
        @NotNull String planJson,
        @NotNull String query
    ) {
        String planLiteral = GSON.toJson(planJson);
        String queryLiteral = GSON.toJson(query);
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html>\n<html lang=\"ko\">\n<head>\n<meta charset=\"utf-8\">\n<title>")
            .append(escapeHtml(title)).append("</title>\n<style>\n").append(bootstrapCss).append("\n</style>\n<style>\n")
            .append(pev2Css).append("\n</style>\n</head>\n<body>\n<div id=\"app\" class=\"d-flex flex-column vh-100\">\n")
            .append("<pev2 :plan-source=\"plan\" :plan-query=\"query\" />\n</div>\n")
            .append("<script>\n").append(safeInlineScript(vue)).append("\n</script>\n")
            .append("<script>\n").append(safeInlineScript(pev2Js)).append("\n</script>\n")
            .append("<script>\n")
            .append("const planSource = ").append(planLiteral).append(";\n")
            .append("const queryText = ").append(queryLiteral).append(";\n")
            .append("const app = Vue.createApp({ data() { return { plan: planSource, query: queryText }; } });\n")
            .append("app.component(\"pev2\", pev2.Plan);\n")
            .append("app.mount(\"#app\");\n")
            .append("</script>\n</body>\n</html>\n");
        return html.toString();
    }

    @NotNull
    private String buildBuiltInHtml(@NotNull String title) {
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html>\n<html lang=\"ko\">\n<head>\n<meta charset=\"utf-8\">\n<title>")
            .append(escapeHtml(title)).append("</title>\n<style>\n")
            .append("body{font-family:Segoe UI,Malgun Gothic,sans-serif;margin:24px;color:#222}h1{font-size:18px}")
            .append("table{border-collapse:collapse;width:100%;font-size:13px;margin:12px 0}th,td{border:1px solid #ccc;padding:4px 6px;text-align:left;vertical-align:top}")
            .append("th{background:#f0f0f0}.tree{font-family:Consolas,monospace;font-size:12px;white-space:pre-wrap;background:#fafafa;border:1px solid #ddd;padding:10px}")
            .append(".score{font-weight:bold;color:#b00}pre{background:#f6f6f6;border:1px solid #ddd;padding:10px;white-space:pre-wrap}</style>\n</head>\n<body>\n")
            .append("<h1>").append(escapeHtml(title)).append("</h1>\n")
            .append("<p>PEV2 자산을 내려받지 못해 내장 뷰어로 표시합니다 (오프라인).</p>\n")
            .append("<pre>").append(escapeHtml(summaryText())).append("</pre>\n");
        html.append("<h2>조언 (점수순)</h2>\n<ol>\n");
        for (Advice item : advice) {
            html.append("<li><b>").append(String.format(Locale.ROOT, "[%.0f] ", item.score)).append(escapeHtml(item.title)).append("</b><br>")
                .append(escapeHtml(item.detail)).append("<br><i>").append(escapeHtml(item.remediation)).append("</i></li>\n");
        }
        html.append("</ol>\n<h2>실행 계획 트리</h2>\n<div class=\"tree\">");
        appendHtmlTree(html, root);
        html.append("</div>\n");
        if (!query.isEmpty()) {
            html.append("<h2>SQL</h2>\n<pre>").append(escapeHtml(query)).append("</pre>\n");
        }
        html.append("</body>\n</html>\n");
        return html.toString();
    }

    private static void appendHtmlTree(@NotNull StringBuilder html, @Nullable Node node) {
        if (node == null) {
            return;
        }
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < node.depth; i++) {
            line.append("    ");
        }
        if (node.depth > 0) {
            line.append("-> ");
        }
        line.append(node.label());
        line.append("  (cost=").append(String.format(Locale.ROOT, "%.2f..%.2f", node.startupCost, node.totalCost))
            .append(" rows=").append(fmt(node.planRows)).append(")");
        if (hasActual(node)) {
            line.append("  (actual time=").append(String.format(Locale.ROOT, "%.3f..%.3f", node.actualStartupMs, node.actualTotalMs))
                .append(" rows=").append(fmt(node.actualRows)).append(" loops=").append(fmt(node.actualLoops)).append(")");
        }
        line.append("  [self ").append(ms(node.selfMs)).append("]");
        if (!node.sortMethod.isEmpty()) {
            line.append("  Sort Method: ").append(node.sortMethod);
        }
        html.append(escapeHtml(line.toString())).append("\n");
        for (Node child : node.children) {
            appendHtmlTree(html, child);
        }
    }

    private static boolean hasActual(@NotNull Node node) {
        return node.actualLoops > 0 && (node.actualTotalMs > 0 || node.actualRows > 0);
    }

    @NotNull
    private static String safeInlineScript(@NotNull String script) {
        return script.replace("</script", "<\\/script").replace("<!--", "<\\!--");
    }

    @NotNull
    private static String escapeHtml(@Nullable String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
