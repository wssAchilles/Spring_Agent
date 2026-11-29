package tech.qiantong.qknow.hermes.cognitive.verification;

import tech.qiantong.qknow.hermes.tool.codeact.VerifiedCodeActReceipt;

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
 * 结构化证据槽位动态闭合与竞争假设证伪引擎（Phase 12.3 ESCF，定理 3）。
 * <p>
 * 结合 Turn-0 编译生成的 {@link EvidenceSlotGraph} 与千问 {@code S^1023} 单位超球面 Top-1/Top-2
 * 竞争余弦边际 {@code Delta_cos}，实现零 LLM 成本的四类客观缺陷精确拦截与反事实证伪触发：
 * <ol>
 *     <li>{@code ESCF_TABLE_ENTITY_TRUNCATED}：表内实体名真子串截断（如 {@code Kayin State} vs {@code Kayin State Hluttaw}）；</li>
 *     <li>{@code ESCF_TABLE_DENOMINATOR_AMBIGUITY}：表格竞争分母/定义口径歧义（未对照多候选分母列或原值差 vs 比例差）；</li>
 *     <li>{@code ESCF_COMPETING_HYPOTHESIS_UNFALSIFIED}：多跳竞争分支未读或超球面边际 {@code Delta_cos < delta*} 且关键限定动词未锚定；</li>
 *     <li>{@code ESCF_ENUMERATION_WITNESS_OMITTED}：多会话计数题最终答案遗漏具名见证列表。</li>
 * </ol>
 * </p>
 */
public class EvidenceSlotClosureEngine {

    public static final double DEFAULT_SHARPNESS_BETA = 12.0;
    public static final double DEFAULT_PROBE_ERROR_ALPHA = 0.10;
    /**
     * 定理 3 最优触发临界余弦边际：{@code delta* = -(2/beta) * log(2 * sqrt(alpha * (1 - alpha)))}（约 {@code 0.085}）。
     */
    public static final double DEFAULT_BHATTACHARYYA_DELTA_STAR =
            -(2.0 / DEFAULT_SHARPNESS_BETA)
                    * Math.log(2.0 * Math.sqrt(DEFAULT_PROBE_ERROR_ALPHA * (1.0 - DEFAULT_PROBE_ERROR_ALPHA)));

    private static final Pattern FINAL_ANSWER_EXTRACT_PATTERN = Pattern.compile(
            "(?is)final\\s+answer\\s*:\\s*(.+)$"
    );

    private static final Pattern CONSTRAINING_MODIFIER_PATTERN = Pattern.compile(
            "\\b(created|founded|ascendancy|born|directed|composed|married|hosted|produced)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern PURE_NUMBER_PATTERN = Pattern.compile(
            "^\\s*(?:[a-z]+\\s+)?\\d+(?:\\.\\d+)?\\s*(?:weddings?|times?|items?|devices?)?\\.?\\s*$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern EXPLICIT_MULTI_WITNESS_TOPIC_PATTERN = Pattern.compile(
            "\\b(weddings?|couples?|airlines?|books?|trips?|events?|list\\s+all|which\\s+ones)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private final AtomicLong totalAudits = new AtomicLong(0L);
    private final AtomicLong totalObjectiveDefectsDetected = new AtomicLong(0L);
    private final AtomicLong entityTruncationDefects = new AtomicLong(0L);
    private final AtomicLong tableDenominatorDefects = new AtomicLong(0L);
    private final AtomicLong competingHypothesisDefects = new AtomicLong(0L);
    private final AtomicLong enumerationDefects = new AtomicLong(0L);
    private final AtomicLong bhattacharyyaTriggers = new AtomicLong(0L);

    /**
     * 提供给 M-DSG 门控器实时消费的 ESCF 风险信号包。
     */
    public record StepEscfRiskSignal(
            double escfRiskScore,
            double minCompetingCosineMargin,
            boolean escalationRequired
    ) {}

    /**
     * Phase 13.3 (NS-DDV) 新增：2-4 跳早跳实体死锁诊断报告。
     */
    public record EarlyHopDeadlockReport(
            boolean deadlockDetected,
            List<String> unanchoredModifierVerbs,
            List<String> unreadCompetingCandidates,
            String diagnosticHint
    ) {}

    /**
     * Phase 13.3 (NS-DDV) 新增：针对 2-4 跳样本的早跳实体死锁检测（下探覆盖 2 跳且对齐关键限定动词）。
     */
    public EarlyHopDeadlockReport detectEarlyHopDeadlock(
            EvidenceSlotGraph graph,
            String question,
            List<String> searchedTitles,
            List<String> readTitles,
            String accumulatedEvidence,
            double top2CosineMargin
    ) {
        if (graph == null || graph.estimatedHopCount() < 2) {
            return new EarlyHopDeadlockReport(false, List.of(), List.of(), "");
        }
        String lowerQ = (question != null && !question.isBlank())
                ? question.toLowerCase(Locale.ROOT)
                : graph.question().toLowerCase(Locale.ROOT);
        String lowerEv = accumulatedEvidence != null ? accumulatedEvidence.toLowerCase(Locale.ROOT) : "";
        List<String> unread = computeUnreadTitles(searchedTitles, readTitles);
        if (unread.isEmpty()) {
            return new EarlyHopDeadlockReport(false, List.of(), List.of(), "");
        }

        List<String> unanchoredVerbs = new ArrayList<>();
        Matcher vm = CONSTRAINING_MODIFIER_PATTERN.matcher(lowerQ);
        while (vm.find()) {
            String verb = vm.group(1).toLowerCase(Locale.ROOT);
            if (!lowerEv.contains(verb) && !unanchoredVerbs.contains(verb)) {
                unanchoredVerbs.add(verb);
            }
        }
        int reads = readTitles != null ? readTitles.size() : 0;
        boolean tightMarginAndUnread = top2CosineMargin < DEFAULT_BHATTACHARYYA_DELTA_STAR
                && reads < graph.estimatedHopCount();
        boolean deadlock = !unanchoredVerbs.isEmpty() || tightMarginAndUnread;
        if (!deadlock) {
            return new EarlyHopDeadlockReport(false, List.of(), List.of(), "");
        }
        List<String> topUnread = unread.subList(0, Math.min(3, unread.size()));
        String hint = "Early-hop deadlock risk detected (" + graph.estimatedHopCount()
                + "-hop): unanchored modifiers=" + unanchoredVerbs
                + ", unread competing candidates=" + topUnread
                + ". Verify unread branches before locking early bridge entity.";
        return new EarlyHopDeadlockReport(true, Collections.unmodifiableList(unanchoredVerbs), topUnread, hint);
    }

    /**
     * 在每次工具执行后零 LLM 更新槽位闭合状态与候选绑定集合。
     */
    public EvidenceSlotGraph updateSlotBindings(
            EvidenceSlotGraph graph,
            String latestToolName,
            String latestObservation,
            List<String> searchedTitles,
            List<String> readTitles,
            List<float[]> topCandidateVecs,
            float[] queryUnit1024
    ) {
        if (graph == null) {
            return null;
        }
        String obs = latestObservation != null ? latestObservation : "";
        String lowerObs = obs.toLowerCase(Locale.ROOT);
        int readCount = readTitles != null ? readTitles.size() : 0;
        int searchedCount = searchedTitles != null ? searchedTitles.size() : 0;
        double cosMargin = computeTop2CosineMargin(queryUnit1024, topCandidateVecs);
        boolean tightCompetition = cosMargin < DEFAULT_BHATTACHARYYA_DELTA_STAR;

        List<EvidenceSlotNode> updated = new ArrayList<>(graph.slots().size());
        int bridgeClosedQuota = Math.max(0, readCount);
        int bridgeIdx = 0;

        for (EvidenceSlotNode node : graph.slots()) {
            switch (node.slotType()) {
                case BRIDGE_HOP_ENTITY -> {
                    bridgeIdx++;
                    boolean closed = node.closed() || (bridgeClosedQuota >= bridgeIdx && !obs.isBlank());
                    List<String> cands = mergeDistinct(node.candidateBindings(), searchedTitles, 6);
                    String bound = !node.boundValue().isBlank()
                            ? node.boundValue()
                            : (readTitles != null && readTitles.size() >= bridgeIdx ? readTitles.get(bridgeIdx - 1) : "");
                    boolean conflict = tightCompetition || (cands.size() > Math.max(1, readCount));
                    updated.add(new EvidenceSlotNode(
                            node.slotId(), node.slotType(), node.description(), node.dependsOnSlotIds(),
                            cands, bound, closed, conflict,
                            conflict ? "Competing candidate passages remain in bridge tier" : ""
                    ));
                }
                case TARGET_FINAL_ENTITY -> {
                    boolean closed = node.closed() || (!obs.isBlank() && ("read_passage_chunk".equals(latestToolName)
                            || "batch_read_passages".equals(latestToolName)
                            || "execute_verified_codeact".equals(latestToolName)));
                    List<String> cands = mergeDistinct(node.candidateBindings(), searchedTitles, 6);
                    updated.add(new EvidenceSlotNode(
                            node.slotId(), node.slotType(), node.description(), node.dependsOnSlotIds(),
                            cands, node.boundValue(), closed, tightCompetition,
                            tightCompetition ? "Top-2 cosine margin below delta*" : ""
                    ));
                }
                case TABLE_ENTITY_KEY -> {
                    boolean entityMatched = false;
                    String matchedVal = node.boundValue();
                    for (String cell : graph.tableEntityValues()) {
                        if (cell != null && cell.length() >= 4 && lowerObs.contains(cell.toLowerCase(Locale.ROOT))) {
                            entityMatched = true;
                            matchedVal = cell;
                            break;
                        }
                    }
                    updated.add(new EvidenceSlotNode(
                            node.slotId(), node.slotType(), node.description(), node.dependsOnSlotIds(),
                            node.candidateBindings(), matchedVal, node.closed() || entityMatched, false, ""
                    ));
                }
                case TABLE_DENOMINATOR_SCOPE, TABLE_FORMULA_OPERATOR -> {
                    boolean executedCode = "execute_verified_codeact".equals(latestToolName)
                            || "compute_table_metric".equals(latestToolName);
                    updated.add(new EvidenceSlotNode(
                            node.slotId(), node.slotType(), node.description(), node.dependsOnSlotIds(),
                            node.candidateBindings(), executedCode ? latestToolName : node.boundValue(),
                            node.closed() || executedCode, node.competingConflictDetected(), node.conflictDiagnostic()
                    ));
                }
                case MULTI_SESSION_ENUMERATION -> {
                    boolean multiRead = readCount >= 2 || "batch_read_passages".equals(latestToolName);
                    updated.add(new EvidenceSlotNode(
                            node.slotId(), node.slotType(), node.description(), node.dependsOnSlotIds(),
                            mergeDistinct(node.candidateBindings(), readTitles, 8),
                            readCount + " sessions inspected",
                            node.closed() || multiRead,
                            searchedCount > readCount,
                            searchedCount > readCount ? "Unverified dated sessions remain" : ""
                    ));
                }
                case TEMPORAL_WINDOW_BOUND -> {
                    boolean hasTs = obs.contains("SessionDate:") || obs.contains("DeltaDaysFromRef:");
                    updated.add(new EvidenceSlotNode(
                            node.slotId(), node.slotType(), node.description(), node.dependsOnSlotIds(),
                            node.candidateBindings(), node.boundValue(), node.closed() || hasTs, false, ""
                    ));
                }
            }
        }

        return new EvidenceSlotGraph(
                graph.requestId(),
                graph.question(),
                graph.estimatedHopCount(),
                updated,
                graph.tableColumns(),
                graph.tableEntityValues(),
                graph.hasAmbiguousTableDenominator(),
                graph.requiresEnumerationWithCount(),
                graph.compiledAtMs()
        );
    }

    /**
     * 向 M-DSG 输出当前步的 ESCF 残差风险、竞争余弦边际与升档要求。
     */
    public StepEscfRiskSignal computeStepRiskSignal(
            EvidenceSlotGraph graph,
            List<float[]> topCandidateVecs,
            float[] queryUnit1024
    ) {
        double margin = computeTop2CosineMargin(queryUnit1024, topCandidateVecs);
        if (graph == null || graph.slots().isEmpty()) {
            boolean esc = margin < DEFAULT_BHATTACHARYYA_DELTA_STAR;
            return new StepEscfRiskSignal(esc ? 0.45 : 0.12, margin, esc);
        }
        int total = graph.slots().size();
        int closed = 0;
        int conflicts = 0;
        for (EvidenceSlotNode n : graph.slots()) {
            if (n.closed()) {
                closed++;
            }
            if (n.competingConflictDetected()) {
                conflicts++;
            }
        }
        double unclosedRatio = 1.0 - ((double) closed / total);
        double conflictBoost = Math.min(0.40, conflicts * 0.22);
        double marginBoost = margin < DEFAULT_BHATTACHARYYA_DELTA_STAR ? 0.30 : 0.0;
        double risk = Math.max(0.0, Math.min(1.0, 0.45 * unclosedRatio + conflictBoost + marginBoost));
        boolean escalate = graph.hasAmbiguousTableDenominator()
                || (conflicts > 0 && margin < DEFAULT_BHATTACHARYYA_DELTA_STAR && closed == 0);
        return new StepEscfRiskSignal(risk, margin, escalate);
    }

    /**
     * 在终局输出或触发 BCBT 仲裁前执行确定性零 LLM 槽位闭合与竞争假设证伪审验。
     */
    public SlotClosureAuditReceipt auditBeforeFinalization(
            EvidenceSlotGraph graph,
            String candidateAnswer,
            String reasoningText,
            String accumulatedEvidence,
            List<String> searchedTitles,
            List<String> readTitles,
            List<float[]> topCandidateVecs,
            float[] queryUnit1024,
            VerifiedCodeActReceipt codeActReceipt,
            String latestCodeActCode
    ) {
        totalAudits.incrementAndGet();
        String safeReq = graph != null ? graph.requestId() : "";
        String ansFull = candidateAnswer != null ? candidateAnswer.trim() : "";
        String finalLine = extractFinalAnswerSegment(ansFull);
        String lowerFinal = finalLine.toLowerCase(Locale.ROOT);
        String lowerQ = (graph != null ? graph.question() : "").toLowerCase(Locale.ROOT);
        String lowerEv = (accumulatedEvidence != null ? accumulatedEvidence : "").toLowerCase(Locale.ROOT);
        String codeStr = (latestCodeActCode != null ? latestCodeActCode : "")
                + "\n" + (codeActReceipt != null ? codeActReceipt.stdout() : "");
        String lowerCode = codeStr.toLowerCase(Locale.ROOT);

        double minMargin = computeTop2CosineMargin(queryUnit1024, topCandidateVecs);
        boolean bhattTrigger = minMargin < DEFAULT_BHATTACHARYYA_DELTA_STAR;
        if (bhattTrigger) {
            bhattacharyyaTriggers.incrementAndGet();
        }

        List<String> defectCodes = new ArrayList<>();
        List<String> competingHyps = new ArrayList<>();
        List<String> directives = new ArrayList<>();

        // 检测 1：表格主实体单元格真子串截断（如 "Kayin State" vs 完整表内名 "Kayin State Hluttaw"）
        if (graph != null && !graph.tableEntityValues().isEmpty() && !lowerFinal.isBlank()) {
            for (String fullCell : graph.tableEntityValues()) {
                if (fullCell == null || fullCell.length() < 6) {
                    continue;
                }
                String lowerCell = fullCell.toLowerCase(Locale.ROOT).trim();
                if (lowerFinal.contains(lowerCell)) {
                    continue;
                }
                // 提取完整表内名称的公共前缀（>= 2 词）检查答案是否对其做了不完整截断
                String[] cellWords = lowerCell.split("\\s+");
                if (cellWords.length >= 3) {
                    String prefixTwoWords = cellWords[0] + " " + cellWords[1];
                    if (lowerFinal.contains(prefixTwoWords)) {
                        defectCodes.add("ESCF_TABLE_ENTITY_TRUNCATED");
                        competingHyps.add(fullCell);
                        directives.add("Exact table cell '" + fullCell + "' was truncated in Final Answer ('"
                                + finalLine + "'); output exact full table entity string without shortening.");
                        entityTruncationDefects.incrementAndGet();
                        break;
                    }
                }
            }
        }

        // 检测 2：表格竞争分母或 Share Change 口径歧义（如 Total MPs vs Elected MPs，或 原始差值 vs 份额百分比差）
        if (graph != null && graph.hasAmbiguousTableDenominator()) {
            boolean hasAltDenominatorOrFormulaCheck = (lowerCode.contains("elected") && lowerCode.contains("total"))
                    || lowerCode.contains("denominator")
                    || (lowerCode.contains("share") && lowerCode.contains("raw"));
            if (!hasAltDenominatorOrFormulaCheck) {
                defectCodes.add("ESCF_TABLE_DENOMINATOR_AMBIGUITY");
                competingHyps.addAll(graph.tableColumns());
                directives.add("Table contains competing denominator/formula definitions among columns "
                        + graph.tableColumns()
                        + ". Use `execute_verified_codeact` to verify column semantics (total vs subset denominator, or raw seat difference vs percentage-point share difference) before locking Final Answer.");
                tableDenominatorDefects.incrementAndGet();
            }
        }

        // 检测 3：多跳竞争实体未证伪 / 早跳承诺偏置（仅在 3+ 跳且实际已读数不足 estimatedHopCount 时触发）
        if (graph != null && graph.estimatedHopCount() >= 3) {
            List<String> unread = computeUnreadTitles(searchedTitles, readTitles);
            boolean missingKeyModifierAnchor = hasUnanchoredModifierVerb(lowerQ, lowerEv);
            boolean insufficientReadsForHops = readTitles == null || readTitles.size() < graph.estimatedHopCount();
            boolean suspiciousTieOrUnread = !unread.isEmpty()
                    && insufficientReadsForHops
                    && (bhattTrigger || missingKeyModifierAnchor);
            if (suspiciousTieOrUnread) {
                defectCodes.add("ESCF_COMPETING_HYPOTHESIS_UNFALSIFIED");
                for (int i = 0; i < Math.min(3, unread.size()); i++) {
                    competingHyps.add(unread.get(i));
                }
                directives.add("Multi-hop question (" + graph.estimatedHopCount()
                        + "-hop) still has unread competing candidates " + unread.subList(0, Math.min(3, unread.size()))
                        + " under tight cosine margin (" + String.format(Locale.ROOT, "%.3f", minMargin)
                        + "). Falsify competing entity branches against all question modifiers before concluding.");
                competingHypothesisDefects.incrementAndGet();
            }
        }

        // 检测 4：多会话计数题最终答案丢弃枚举见证列表（仅针对显式列举类主题如 weddings/couples/airlines）
        if (graph != null && graph.requiresEnumerationWithCount() && !finalLine.isBlank()) {
            boolean finalOnlyBareCount = PURE_NUMBER_PATTERN.matcher(finalLine).matches();
            boolean explicitNumberedWitnesses =
                    (reasoningText != null && ((reasoningText.contains("(1)") && reasoningText.contains("(2)"))
                            || (reasoningText.contains("1.") && reasoningText.contains("2."))
                            || (reasoningText.contains("\n- ") && reasoningText.indexOf("\n- ") != reasoningText.lastIndexOf("\n- "))
                            || (reasoningText.contains("\n* ") && reasoningText.indexOf("\n* ") != reasoningText.lastIndexOf("\n* "))))
                    || (ansFull.contains("(1)") && ansFull.contains("(2)"))
                    || (ansFull.contains("\n- ") && ansFull.indexOf("\n- ") != ansFull.lastIndexOf("\n- "));
            boolean multiWitnessQuestion = EXPLICIT_MULTI_WITNESS_TOPIC_PATTERN.matcher(lowerQ).find();
            if (finalOnlyBareCount && explicitNumberedWitnesses && multiWitnessQuestion) {
                defectCodes.add("ESCF_ENUMERATION_WITNESS_OMITTED");
                directives.add("Counting question with multiple dated sessions outputs only a bare number ('"
                        + finalLine + "') in Final Answer; explicitly summarize both the count and every distinct verified entity/couple witness in Final Answer.");
                enumerationDefects.incrementAndGet();
            }
        }

        int totalSlots = graph != null ? graph.slots().size() : 1;
        int closedSlots = 0;
        if (graph != null) {
            for (EvidenceSlotNode node : graph.slots()) {
                if (node.closed()) {
                    closedSlots++;
                }
            }
        }
        double closureRatio = totalSlots > 0 ? (double) closedSlots / totalSlots : 1.0;
        boolean hasDefect = !defectCodes.isEmpty();
        if (hasDefect) {
            totalObjectiveDefectsDetected.incrementAndGet();
        }
        double residualRisk = Math.max(0.0, Math.min(1.0,
                (hasDefect ? 0.55 : 0.0) + (1.0 - closureRatio) * 0.35 + (bhattTrigger ? 0.25 : 0.0)));

        return new SlotClosureAuditReceipt(
                safeReq,
                totalSlots,
                closedSlots,
                closureRatio,
                minMargin,
                DEFAULT_BHATTACHARYYA_DELTA_STAR,
                bhattTrigger,
                hasDefect,
                defectCodes,
                competingHyps,
                directives,
                residualRisk,
                hasDefect || bhattTrigger,
                hasDefect,
                System.currentTimeMillis()
        );
    }

    private static boolean hasUnanchoredModifierVerb(String lowerQ, String lowerEv) {
        Matcher m = CONSTRAINING_MODIFIER_PATTERN.matcher(lowerQ);
        while (m.find()) {
            String verb = m.group(1).toLowerCase(Locale.ROOT);
            if (!lowerEv.contains(verb)) {
                return true;
            }
        }
        return false;
    }

    private static String extractFinalAnswerSegment(String ans) {
        if (ans == null || ans.isBlank()) {
            return "";
        }
        Matcher m = FINAL_ANSWER_EXTRACT_PATTERN.matcher(ans);
        if (m.find()) {
            return m.group(1).trim();
        }
        return ans;
    }

    private static List<String> computeUnreadTitles(List<String> searched, List<String> read) {
        if (searched == null || searched.isEmpty()) {
            return List.of();
        }
        Set<String> readSet = new LinkedHashSet<>();
        if (read != null) {
            for (String r : read) {
                if (r != null) {
                    readSet.add(r.trim());
                }
            }
        }
        List<String> unread = new ArrayList<>();
        for (String s : searched) {
            if (s != null && !s.isBlank() && !readSet.contains(s.trim()) && !unread.contains(s.trim())) {
                unread.add(s.trim());
            }
        }
        return unread;
    }

    private static List<String> mergeDistinct(List<String> existing, List<String> extra, int cap) {
        Set<String> set = new LinkedHashSet<>(existing != null ? existing : List.of());
        if (extra != null) {
            for (String item : extra) {
                if (item != null && !item.isBlank() && set.size() < cap) {
                    set.add(item);
                }
            }
        }
        return new ArrayList<>(set);
    }

    public static double computeTop2CosineMargin(float[] query, List<float[]> candidateVecs) {
        if (query == null || query.length == 0 || candidateVecs == null || candidateVecs.size() < 2) {
            return 1.0;
        }
        double top1 = -1.0;
        double top2 = -1.0;
        for (float[] cand : candidateVecs) {
            if (cand == null || cand.length != query.length) {
                continue;
            }
            double cos = cosine(query, cand);
            if (cos > top1) {
                top2 = top1;
                top1 = cos;
            } else if (cos > top2) {
                top2 = cos;
            }
        }
        if (top1 < -0.999 || top2 < -0.999) {
            return 1.0;
        }
        return Math.max(0.0, top1 - top2);
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        double denom = Math.sqrt(na * nb);
        return denom <= 1e-12 ? 0.0 : Math.max(-1.0, Math.min(1.0, dot / denom));
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalAudits", totalAudits.get());
        map.put("totalObjectiveDefectsDetected", totalObjectiveDefectsDetected.get());
        map.put("entityTruncationDefects", entityTruncationDefects.get());
        map.put("tableDenominatorDefects", tableDenominatorDefects.get());
        map.put("competingHypothesisDefects", competingHypothesisDefects.get());
        map.put("enumerationDefects", enumerationDefects.get());
        map.put("bhattacharyyaTriggers", bhattacharyyaTriggers.get());
        map.put("bhattacharyyaDeltaStar", Math.round(DEFAULT_BHATTACHARYYA_DELTA_STAR * 10000.0) / 10000.0);
        return Collections.unmodifiableMap(map);
    }
}
