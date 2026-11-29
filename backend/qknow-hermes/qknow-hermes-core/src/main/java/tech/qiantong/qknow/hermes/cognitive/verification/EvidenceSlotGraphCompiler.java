package tech.qiantong.qknow.hermes.cognitive.verification;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turn-0 零 LLM 结构化证据槽位超图编译器（Phase 12.3 ESCF，定理 3）。
 * <p>
 * 在任务启动瞬间零 LLM 开销确定性编译三类关键结构化证据槽位：
 * <ol>
 *     <li>多跳从句链（{@code BRIDGE_HOP_ENTITY -> TARGET_FINAL_ENTITY}），识别 {@code which/where/that/whose/of the} 等嵌套桥接深度；</li>
 *     <li>表格主实体完整值列表与竞争分母口径槽位（{@code TABLE_ENTITY_KEY}, {@code TABLE_DENOMINATOR_SCOPE}, {@code TABLE_FORMULA_OPERATOR}）；</li>
 *     <li>多会话计数与见证绑定槽位（{@code MULTI_SESSION_ENUMERATION}）。</li>
 * </ol>
 * </p>
 */
public class EvidenceSlotGraphCompiler {

    private static final Pattern MULTI_HOP_CONNECTOR_PATTERN = Pattern.compile(
            "(?:,\\s*which\\b|\\bwhich\\b|\\bwho\\b|\\bwhere\\b|\\bthat\\b|\\bwhose\\b|\\bof the\\b|\\bin the country\\b|\\bthat aired\\b|\\bwhich created\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern COUNT_ENUM_PATTERN = Pattern.compile(
            "(?:\\bhow many\\b|\\btotal number of\\b|\\blist all\\b|\\bcount of\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern RATIO_OR_SHARE_PATTERN = Pattern.compile(
            "(?:\\bshare\\b|\\bproportion\\b|\\bpercentage\\b|\\bpercent\\b|\\bratio\\b|\\brate\\b|\\bchange\\b|\\bdiff(?:erence)?\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private final AtomicLong totalCompiledGraphs = new AtomicLong(0L);
    private final AtomicLong multiHopGraphs = new AtomicLong(0L);
    private final AtomicLong tableAmbiguityGraphs = new AtomicLong(0L);
    private final AtomicLong enumerationGraphs = new AtomicLong(0L);

    /**
     * 编译当前样本的结构化证据槽位超图（Zero-LLM）。
     */
    public EvidenceSlotGraph compile(
            String requestId,
            String question,
            QuestionRequirementSpec baseSpec,
            String tableJson,
            boolean hasDatedChunks
    ) {
        String safeReq = (requestId == null || requestId.isBlank()) ? "req-escf" : requestId.trim();
        String safeQ = question != null ? question.trim() : "";
        String lowerQ = safeQ.toLowerCase(Locale.ROOT);

        List<EvidenceSlotNode> slots = new ArrayList<>();
        int hopEst = estimateHopCount(lowerQ);

        // 1. 编译多跳桥接槽位链（例如 H1 -> H2 -> H_target）
        if (hopEst >= 2) {
            String prevId = null;
            for (int h = 1; h < hopEst; h++) {
                String slotId = "hop_" + h;
                slots.add(new EvidenceSlotNode(
                        slotId,
                        EvidenceSlotType.BRIDGE_HOP_ENTITY,
                        "Intermediate bridge entity step " + h + " for multi-hop chain",
                        prevId == null ? List.of() : List.of(prevId),
                        List.of(),
                        "",
                        false,
                        false,
                        ""
                ));
                prevId = slotId;
            }
            slots.add(new EvidenceSlotNode(
                    "hop_target",
                    EvidenceSlotType.TARGET_FINAL_ENTITY,
                    "Ultimate target answer entity grounded against final question modifier",
                    prevId == null ? List.of() : List.of(prevId),
                    List.of(),
                    "",
                    false,
                    false,
                    ""
            ));
            multiHopGraphs.incrementAndGet();
        } else {
            slots.add(new EvidenceSlotNode(
                    "target_main",
                    EvidenceSlotType.TARGET_FINAL_ENTITY,
                    "Primary factual or quantitative answer slot",
                    List.of(),
                    List.of(),
                    "",
                    false,
                    false,
                    ""
            ));
        }

        // 2. 编译表格列名、主实体完整单元格集合与竞争分母口径槽位
        List<String> tableColumns = new ArrayList<>();
        List<String> tableEntityValues = new ArrayList<>();
        boolean ambiguousTableDenom = false;

        if (tableJson != null && !tableJson.isBlank()) {
            ParsedTable parsed = parseTableJson(tableJson);
            tableColumns.addAll(parsed.columns());
            tableEntityValues.addAll(parsed.entityValues());

            slots.add(new EvidenceSlotNode(
                    "table_entity_key",
                    EvidenceSlotType.TABLE_ENTITY_KEY,
                    "Exact un-truncated table entity cell name matching table column",
                    List.of(),
                    tableEntityValues,
                    "",
                    false,
                    false,
                    ""
            ));

            ambiguousTableDenom = detectAmbiguousTableDenominator(lowerQ, baseSpec, parsed);
            if (ambiguousTableDenom || (baseSpec != null && baseSpec.requiresCodeActWitness())) {
                slots.add(new EvidenceSlotNode(
                        "table_denominator_scope",
                        EvidenceSlotType.TABLE_DENOMINATOR_SCOPE,
                        "Verified denominator/total column and unit definition alignment",
                        List.of("table_entity_key"),
                        tableColumns,
                        "",
                        false,
                        ambiguousTableDenom,
                        ambiguousTableDenom ? "Multiple candidate numeric columns or share-vs-raw definition ambiguity" : ""
                ));
                slots.add(new EvidenceSlotNode(
                        "table_formula_operator",
                        EvidenceSlotType.TABLE_FORMULA_OPERATOR,
                        "Deterministic formula verified via CodeAct with header/definition audit",
                        List.of("table_denominator_scope"),
                        List.of(),
                        "",
                        false,
                        ambiguousTableDenom,
                        ""
                ));
            }
            if (ambiguousTableDenom) {
                tableAmbiguityGraphs.incrementAndGet();
            }
        }

        // 3. 编译多会话计数 + 见证枚举槽位
        boolean requiresEnumWithCount = hasDatedChunks && COUNT_ENUM_PATTERN.matcher(lowerQ).find();
        if (requiresEnumWithCount) {
            slots.add(new EvidenceSlotNode(
                    "multi_session_enumeration",
                    EvidenceSlotType.MULTI_SESSION_ENUMERATION,
                    "Complete cross-session count plus distinct named entity/pair witnesses",
                    List.of(),
                    List.of(),
                    "",
                    false,
                    false,
                    ""
            ));
            enumerationGraphs.incrementAndGet();
        }

        // 4. 若含显式时间约束，追加时间窗口边界槽位
        if (baseSpec != null && baseSpec.requiresTemporalWindow()) {
            slots.add(new EvidenceSlotNode(
                    "temporal_window_bound",
                    EvidenceSlotType.TEMPORAL_WINDOW_BOUND,
                    "Relative and absolute date anchor alignment against RefNow",
                    List.of(),
                    List.of(),
                    "",
                    false,
                    false,
                    ""
            ));
        }

        totalCompiledGraphs.incrementAndGet();
        return new EvidenceSlotGraph(
                safeReq,
                safeQ,
                hopEst,
                slots,
                tableColumns,
                tableEntityValues,
                ambiguousTableDenom,
                requiresEnumWithCount,
                System.currentTimeMillis()
        );
    }

    private static int estimateHopCount(String lowerQ) {
        if (lowerQ.isEmpty()) {
            return 1;
        }
        Matcher m = MULTI_HOP_CONNECTOR_PATTERN.matcher(lowerQ);
        int hits = 0;
        while (m.find()) {
            hits++;
        }
        // 含两个以上关系从句且长度较长一般为 3-4 跳多跳链
        if (hits >= 3 || (hits >= 2 && lowerQ.length() > 110)) {
            return Math.min(4, hits + 1);
        }
        if (hits >= 1 && (lowerQ.contains("the country") || lowerQ.contains("the state")
                || lowerQ.contains("presidential election") || lowerQ.contains("winner of"))) {
            return Math.max(2, Math.min(4, hits + 1));
        }
        if (hits >= 2) {
            return 2;
        }
        return 1;
    }

    private record ParsedTable(
            List<String> columns,
            List<String> entityValues,
            List<Integer> numericColIndices
    ) {}

    private static ParsedTable parseTableJson(String tableJson) {
        List<String> cols = new ArrayList<>();
        Set<String> entities = new LinkedHashSet<>();
        List<Integer> numericCols = new ArrayList<>();
        try {
            JSONObject obj = JSON.parseObject(tableJson);
            if (obj == null) {
                return new ParsedTable(List.of(), List.of(), List.of());
            }
            JSONArray colsArr = obj.getJSONArray("columns");
            JSONArray dataArr = obj.getJSONArray("data");
            if (colsArr != null) {
                for (int i = 0; i < colsArr.size(); i++) {
                    cols.add(String.valueOf(colsArr.get(i)));
                }
            }
            if (dataArr != null && !cols.isEmpty()) {
                int colCount = cols.size();
                int[] nonNumericCounts = new int[colCount];
                int[] numericCounts = new int[colCount];
                @SuppressWarnings("unchecked")
                Set<String>[] colDistinctTexts = new Set[colCount];
                for (int c = 0; c < colCount; c++) {
                    colDistinctTexts[c] = new LinkedHashSet<>();
                }

                for (int r = 0; r < dataArr.size(); r++) {
                    JSONArray row = dataArr.getJSONArray(r);
                    if (row == null) {
                        continue;
                    }
                    for (int c = 0; c < Math.min(colCount, row.size()); c++) {
                        Object rawCell = row.get(c);
                        String val = rawCell != null ? String.valueOf(rawCell).trim() : "";
                        if (val.isEmpty()) {
                            continue;
                        }
                        if (isMostlyNumeric(val)) {
                            numericCounts[c]++;
                        } else {
                            nonNumericCounts[c]++;
                            colDistinctTexts[c].add(val);
                        }
                    }
                }

                int bestTextCol = 0;
                int bestUniqueTextScore = -1;
                for (int c = 0; c < colCount; c++) {
                    if (numericCounts[c] > nonNumericCounts[c]) {
                        numericCols.add(c);
                    }
                    if (nonNumericCounts[c] >= numericCounts[c] && colDistinctTexts[c].size() > bestUniqueTextScore) {
                        bestUniqueTextScore = colDistinctTexts[c].size();
                        bestTextCol = c;
                    }
                }
                if (bestTextCol < colCount) {
                    entities.addAll(colDistinctTexts[bestTextCol]);
                }
                // 第 0 列若同样是具名实体列，一并收入完整名称字典
                if (bestTextCol != 0 && colCount > 0 && nonNumericCounts[0] > 0) {
                    entities.addAll(colDistinctTexts[0]);
                }
            }
        } catch (Exception ignored) {
        }
        return new ParsedTable(cols, new ArrayList<>(entities), numericCols);
    }

    private static boolean detectAmbiguousTableDenominator(
            String lowerQ,
            QuestionRequirementSpec baseSpec,
            ParsedTable parsed
    ) {
        if (parsed.columns().isEmpty()) {
            return false;
        }
        boolean asksRatioOrShare = lowerQ.contains("proportion")
                || lowerQ.contains("percentage")
                || lowerQ.contains("percent")
                || lowerQ.contains("ratio")
                || lowerQ.contains("share")
                || (baseSpec != null && (baseSpec.metricType() == QuestionRequirementSpec.MetricType.RATIO_SHARE
                || baseSpec.metricType() == QuestionRequirementSpec.MetricType.PERCENTAGE_CHANGE));

        int denomCandidateCols = 0;
        boolean hasSeatOrDumaCol = false;
        for (String col : parsed.columns()) {
            String lc = col.toLowerCase(Locale.ROOT);
            if (lc.contains("total") || lc.contains("elected") || lc.contains("seats")
                    || lc.contains("mps") || lc.contains("population") || lc.contains("sum")
                    || lc.contains("duma") || lc.contains("%") || lc.contains("share")) {
                denomCandidateCols++;
            }
            if (lc.contains("seat") || lc.contains("duma") || lc.contains("share") || lc.contains("%")) {
                hasSeatOrDumaCol = true;
            }
        }
        boolean explicitShareChangeTable = (lowerQ.contains("share change")
                || lowerQ.contains("seat change")
                || lowerQ.contains("seat share")
                || lowerQ.contains("percentage share"))
                && (denomCandidateCols >= 1 || lowerQ.contains("duma") || hasSeatOrDumaCol);

        return (asksRatioOrShare && denomCandidateCols >= 2) || explicitShareChangeTable;
    }

    private static boolean isMostlyNumeric(String val) {
        String clean = val.replace(",", "").replace("%", "").replace("$", "").trim();
        if (clean.isEmpty()) {
            return false;
        }
        try {
            Double.parseDouble(clean);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalCompiledGraphs", totalCompiledGraphs.get());
        map.put("multiHopGraphs", multiHopGraphs.get());
        map.put("tableAmbiguityGraphs", tableAmbiguityGraphs.get());
        map.put("enumerationGraphs", enumerationGraphs.get());
        return Collections.unmodifiableMap(map);
    }
}
