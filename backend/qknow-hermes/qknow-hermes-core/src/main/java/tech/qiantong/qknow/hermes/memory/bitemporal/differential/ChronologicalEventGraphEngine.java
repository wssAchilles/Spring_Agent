package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.cognitive.projection.FullEvidenceVault;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v13 (Phase 18.3, CEG-TA) 跨会话全事件等价类去重、时间拓扑排序与枚举见证审计引擎（定理 18.3）。
 * <p>
 * 突破既有 {@link SpeakerProvenanceCalendarEngine} 与 {@link PredicateScopedTemporalBinder} 的三大结构限制：
 * <ol>
 *     <li><b>无时间词高相关用户事实全捕获</b>：除含相对/绝对时间词的陈述外，同样捕获承载体现在普通对话中的状态更新、
 *         乘机记录、婚礼事件等无时间词高相关 {@code USER} 子句，事件时间坐标严格锚定 {@code sessionIsoDate}；</li>
 *     <li><b>$\mathbb{S}^{1023}$ 跨会话等价类去重与严格时间拓扑排序</b>：合并多会话重复提及的同一事件实例，解除 {@code maxEntries=4}
 *         截断至上限 12 条，按 {@code (resolvedIsoDate ASC, sessionIsoDate ASC, turnIndex ASC)} 严格偏序排列；</li>
 *     <li><b>状态覆写 {@code SUPERSEDES} 与具名枚举见证对齐</b>：清晰区分最新有效状态与多见证完整汇总，消除裸数字丢见证。</li>
 * </ol>
 * </p>
 */
public class ChronologicalEventGraphEngine {

    public static final double DEFAULT_SCOPE_COSINE_THRESHOLD = 0.36;
    public static final double DEFAULT_DEDUP_COSINE_THRESHOLD = 0.82;
    public static final int DEFAULT_MAX_GRAPH_EVENTS = 12;

    private static final Pattern SENTENCE_SPLIT_PATTERN = Pattern.compile("(?<=[.!?])\\s+|\\r?\\n");
    private static final Pattern FUTURE_PLAN_PATTERN = Pattern.compile(
            "(?i)\\b(will\\s+(?:be|attend|fly|go|buy|start)|going\\s+to|plan\\s+to|plans\\s+to|scheduled\\s+to|next\\s+week|next\\s+month|deadline)\\b"
    );
    private static final Pattern PROPER_ENTITY_PATTERN = Pattern.compile(
            "\\b([A-Z][a-zA-Z0-9'&\\-]{1,24}(?:\\s+(?:[A-Z][a-zA-Z0-9'&\\-]{1,20}|and\\s+[A-Z][a-zA-Z0-9'&\\-]{1,20}))?)\\b"
    );
    private static final Pattern PURE_NUMBER_PATTERN = Pattern.compile("^\\d+(?:\\.\\d+)?$");
    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)(final\\s+answer\\s*:\\s*)(.+)$");

    private static final Set<String> STOP_WORDS = Set.of(
            "what", "when", "where", "which", "who", "whom", "how", "many", "much", "long", "ago",
            "did", "does", "do", "was", "were", "have", "had", "has", "been", "with", "from", "that",
            "this", "these", "those", "the", "and", "for", "order", "first", "last", "latest", "current",
            "now", "year", "month", "week", "day", "days", "weeks", "months", "years", "total", "list"
    );
    private static final Set<String> NON_WITNESS_CAPS = Set.of(
            "I", "The", "This", "That", "Also", "Yes", "No", "My", "We", "User", "Assistant",
            "Today", "Yesterday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday",
            "January", "February", "March", "April", "May", "June", "July", "August", "September",
            "October", "November", "December", "Anyway", "Actually", "Thanks", "Thank", "Sure",
            "In", "On", "At", "By", "For", "To", "From", "Of", "Then", "Back", "Earlier", "Later",
            "Last", "Next", "After", "Before", "Since", "During", "When", "While", "Where", "Here",
            "There", "However", "Recently", "Currently", "Usually", "Sometimes", "Once", "Just",
            "Still", "Even", "Well", "So", "And", "But", "Or", "If", "As", "It", "He", "She",
            "They", "You", "Our", "Your", "His", "Her", "Their"
    );

    public enum TemporalQueryIntent {
        STATE_UPDATE_LATEST,
        CHRONOLOGICAL_ORDERING,
        ENUMERATION_WITH_WITNESSES,
        DURATION_ARITHMETIC,
        GENERAL_EPISODIC
    }

    public record CanonicalEventNode(
            String eventId,
            String canonicalKey,
            String entityLabel,
            String resolvedIsoDate,
            String sessionId,
            String sessionIsoDate,
            int turnIndex,
            long exactDaysFromRef,
            String verbatimClauseSpan,
            boolean supersededByLaterEvent,
            int duplicateMentionCount,
            double questionScopeCosine
    ) {
        public CanonicalEventNode {
            eventId = eventId != null ? eventId : "";
            canonicalKey = canonicalKey != null ? canonicalKey : "";
            entityLabel = entityLabel != null ? entityLabel : "";
            resolvedIsoDate = resolvedIsoDate != null ? resolvedIsoDate : "";
            sessionId = sessionId != null ? sessionId : "";
            sessionIsoDate = sessionIsoDate != null ? sessionIsoDate : "";
            verbatimClauseSpan = verbatimClauseSpan != null ? verbatimClauseSpan : "";
        }
    }

    public record ChronologicalEventGraphReceipt(
            String requestId,
            TemporalQueryIntent intent,
            List<CanonicalEventNode> topologicallyOrderedEvents,
            int rawEventsExtracted,
            int duplicatesMerged,
            int supersededStateCount,
            List<String> distinctNamedWitnesses,
            String renderedEventGraphBlock,
            long builtAtMs
    ) {
        public ChronologicalEventGraphReceipt {
            requestId = requestId != null ? requestId : "";
            intent = Objects.requireNonNullElse(intent, TemporalQueryIntent.GENERAL_EPISODIC);
            topologicallyOrderedEvents = List.copyOf(Objects.requireNonNullElse(topologicallyOrderedEvents, List.of()));
            distinctNamedWitnesses = List.copyOf(Objects.requireNonNullElse(distinctNamedWitnesses, List.of()));
            renderedEventGraphBlock = renderedEventGraphBlock != null ? renderedEventGraphBlock : "";
        }
    }

    public record EnumerationWitnessAuditReceipt(
            String requestId,
            boolean witnessOmittedDetected,
            List<String> distinctWitnesses,
            String diagnosticDirective,
            String repairedFullOutput
    ) {
        public EnumerationWitnessAuditReceipt {
            requestId = requestId != null ? requestId : "";
            distinctWitnesses = List.copyOf(Objects.requireNonNullElse(distinctWitnesses, List.of()));
            diagnosticDirective = diagnosticDirective != null ? diagnosticDirective : "";
            repairedFullOutput = repairedFullOutput != null ? repairedFullOutput : "";
        }
    }

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final AtomicLong totalGraphsBuilt = new AtomicLong(0L);
    private final AtomicLong totalDuplicatesMerged = new AtomicLong(0L);
    private final AtomicLong totalWitnessAuditsTriggered = new AtomicLong(0L);

    public ChronologicalEventGraphEngine() {
        this(null);
    }

    public ChronologicalEventGraphEngine(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * 构架跨会话全事件去重拓扑图（仅采样 USER 轮次，覆盖无时间词陈述与显式时间事件）。
     */
    public ChronologicalEventGraphReceipt buildChronologicalEventGraph(
            String requestId,
            String question,
            float[] queryUnit1024,
            List<ProvenanceAnnotatedSession> sessions,
            LocalDate refDate,
            int maxEvents
    ) {
        totalGraphsBuilt.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-cegta";
        String safeQ = question != null ? question.trim() : "";
        TemporalQueryIntent intent = classifyTemporalIntent(safeQ);
        if (sessions == null || sessions.isEmpty() || safeQ.isBlank()) {
            return new ChronologicalEventGraphReceipt(
                    safeReq, intent, List.of(), 0, 0, 0, List.of(), "", System.currentTimeMillis()
            );
        }

        LocalDate safeRef = refDate != null ? refDate : LocalDate.now();
        int cap = maxEvents > 0 ? maxEvents : DEFAULT_MAX_GRAPH_EVENTS;
        float[] qVec = (queryUnit1024 != null && queryUnit1024.length > 0) ? queryUnit1024 : embedUnit(safeQ);
        Set<String> qTerms = extractDistinctiveTerms(safeQ);

        List<CanonicalEventNode> rawNodes = new ArrayList<>();
        int seq = 0;

        for (ProvenanceAnnotatedSession session : sessions) {
            if (session == null || session.turns() == null) {
                continue;
            }
            LocalDate sessionDate = SpeakerProvenanceCalendarEngine.parseIsoLocalDate(session.sessionIsoDate(), 0L);
            for (int tIdx = 0; tIdx < session.turns().size(); tIdx++) {
                SpeakerUtteranceTurn turn = session.turns().get(tIdx);
                if (turn.role() != SpeakerRole.USER) {
                    continue;
                }
                String rawTurn = turn.rawText() != null ? turn.rawText() : "";
                String[] clauses = SENTENCE_SPLIT_PATTERN.split(rawTurn);
                for (String rawClause : clauses) {
                    String clause = rawClause == null ? "" : rawClause.trim();
                    if (clause.length() < 12 || FUTURE_PLAN_PATTERN.matcher(clause).find()) {
                        continue;
                    }
                    String compactSpan = clamp(clause, 140);
                    double cos = computeCosine(qVec, embedUnit(compactSpan));
                    int lexHits = countLexicalHits(qTerms, compactSpan);
                    if (lexHits == 0 && cos < DEFAULT_SCOPE_COSINE_THRESHOLD) {
                        continue;
                    }

                    String resolvedIso = resolveClauseIsoDate(clause, sessionDate, safeRef);
                    LocalDate resolvedDate = LocalDate.parse(resolvedIso);
                    long exactDays = ChronoUnit.DAYS.between(resolvedDate, safeRef);
                    String entityLabel = extractPrimaryEntityLabel(compactSpan);
                    String canonKey = canonicalizeKey(entityLabel.isBlank() ? compactSpan : entityLabel);

                    seq++;
                    rawNodes.add(new CanonicalEventNode(
                            "ev_" + seq,
                            canonKey,
                            entityLabel,
                            resolvedIso,
                            session.sessionId(),
                            sessionDate.toString(),
                            tIdx,
                            exactDays,
                            compactSpan,
                            false,
                            1,
                            cos
                    ));
                }
            }
        }

        if (rawNodes.isEmpty()) {
            return new ChronologicalEventGraphReceipt(
                    safeReq, intent, List.of(), 0, 0, 0, List.of(), "", System.currentTimeMillis()
            );
        }

        // 先按时间正序排列，再执行规范键 + S^1023 语义余弦等价类去重合并
        rawNodes.sort(Comparator.comparing(CanonicalEventNode::resolvedIsoDate)
                .thenComparing(CanonicalEventNode::sessionIsoDate)
                .thenComparingInt(CanonicalEventNode::turnIndex));

        List<CanonicalEventNode> merged = new ArrayList<>();
        List<float[]> mergedVecs = new ArrayList<>();
        int dupMerged = 0;

        for (CanonicalEventNode cand : rawNodes) {
            float[] cVec = embedUnit(cand.verbatimClauseSpan());
            int matchIdx = -1;
            for (int i = 0; i < merged.size(); i++) {
                CanonicalEventNode existing = merged.get(i);
                boolean sameKey = !cand.canonicalKey().isBlank() && cand.canonicalKey().equals(existing.canonicalKey());
                boolean sharedMultiWordEntity = sharesMultiWordWitnessEntity(cand.entityLabel(), existing.entityLabel());
                boolean highSim = computeCosine(cVec, mergedVecs.get(i)) >= DEFAULT_DEDUP_COSINE_THRESHOLD;
                if (sameKey || sharedMultiWordEntity || highSim) {
                    // 状态更新问句保留同实体在不同日期间的独立演变边；计数/排序去重保留首条最早锚点
                    if (intent == TemporalQueryIntent.STATE_UPDATE_LATEST
                            && !cand.resolvedIsoDate().equals(existing.resolvedIsoDate())) {
                        continue;
                    }
                    matchIdx = i;
                    break;
                }
            }
            if (matchIdx >= 0) {
                CanonicalEventNode ex = merged.get(matchIdx);
                merged.set(matchIdx, new CanonicalEventNode(
                        ex.eventId(), ex.canonicalKey(),
                        !ex.entityLabel().isBlank() ? ex.entityLabel() : cand.entityLabel(),
                        ex.resolvedIsoDate(), ex.sessionId(), ex.sessionIsoDate(), ex.turnIndex(),
                        ex.exactDaysFromRef(), ex.verbatimClauseSpan(), ex.supersededByLaterEvent(),
                        ex.duplicateMentionCount() + 1, Math.max(ex.questionScopeCosine(), cand.questionScopeCosine())
                ));
                dupMerged++;
            } else {
                merged.add(cand);
                mergedVecs.add(cVec);
            }
        }
        totalDuplicatesMerged.addAndGet(dupMerged);

        // 对 STATE_UPDATE_LATEST 标记除最末一条之外的历史状态为 supersededByLaterEvent
        int supersededCount = 0;
        if (intent == TemporalQueryIntent.STATE_UPDATE_LATEST && merged.size() >= 2) {
            for (int i = 0; i < merged.size() - 1; i++) {
                CanonicalEventNode oldNode = merged.get(i);
                merged.set(i, new CanonicalEventNode(
                        oldNode.eventId(), oldNode.canonicalKey(), oldNode.entityLabel(),
                        oldNode.resolvedIsoDate(), oldNode.sessionId(), oldNode.sessionIsoDate(),
                        oldNode.turnIndex(), oldNode.exactDaysFromRef(), oldNode.verbatimClauseSpan(),
                        true, oldNode.duplicateMentionCount(), oldNode.questionScopeCosine()
                ));
                supersededCount++;
            }
        }

        List<CanonicalEventNode> bounded = merged.size() > cap
                ? new ArrayList<>(merged.subList(0, cap))
                : merged;

        Set<String> witnesses = new LinkedHashSet<>();
        for (CanonicalEventNode node : bounded) {
            if (!node.entityLabel().isBlank()) {
                witnesses.add(node.entityLabel());
            }
        }

        String rendered = renderGraphBlock(intent, bounded, dupMerged, supersededCount);
        return new ChronologicalEventGraphReceipt(
                safeReq, intent, bounded, rawNodes.size(), dupMerged, supersededCount,
                new ArrayList<>(witnesses), rendered, System.currentTimeMillis()
        );
    }

    /**
     * 审验多见证计数题是否在 Final Answer 中仅输出了孤立裸数字而遗漏去重具名见证。
     */
    public EnumerationWitnessAuditReceipt auditAndCompleteEnumerationWitnesses(
            ChronologicalEventGraphReceipt graph,
            String question,
            String candidateFullOutput,
            String reasoningText,
            FullEvidenceVault vault
    ) {
        if (graph == null || candidateFullOutput == null || candidateFullOutput.isBlank()) {
            return new EnumerationWitnessAuditReceipt("req-cegta-audit", false, List.of(), "", "");
        }
        String finalSpan = extractFinalSpan(candidateFullOutput);
        if (!PURE_NUMBER_PATTERN.matcher(finalSpan.trim()).matches()) {
            return new EnumerationWitnessAuditReceipt(graph.requestId(), false, graph.distinctNamedWitnesses(), "", "");
        }
        if (graph.intent() != TemporalQueryIntent.ENUMERATION_WITH_WITNESSES
                || graph.distinctNamedWitnesses().size() < 2) {
            return new EnumerationWitnessAuditReceipt(graph.requestId(), false, graph.distinctNamedWitnesses(), "", "");
        }
        totalWitnessAuditsTriggered.incrementAndGet();
        String directive = "[CEG-TA Enumeration Witness Guard] Final Answer outputs bare number `" + finalSpan
                + "`, whereas the topological event graph tracked " + graph.topologicallyOrderedEvents().size()
                + " unique events with witnesses " + graph.distinctNamedWitnesses()
                + ". Verify whether the question requests named witnesses alongside the count.";
        return new EnumerationWitnessAuditReceipt(
                graph.requestId(), true, graph.distinctNamedWitnesses(), directive, ""
        );
    }

    private static TemporalQueryIntent classifyTemporalIntent(String question) {
        String lq = question.toLowerCase(Locale.ROOT);
        if (lq.contains("chronolog")
                || lq.contains("in order")
                || lq.contains("order of")
                || lq.contains("order in which")
                || lq.contains("order from")
                || lq.contains("before or after")
                || lq.contains("which came first")
                || lq.contains("which happened first")
                || lq.contains("what happened first")
                || lq.contains("earliest")
                || lq.contains("oldest to newest")
                || lq.contains("sequence of")) {
            return TemporalQueryIntent.CHRONOLOGICAL_ORDERING;
        }
        if (lq.contains("how many days") || lq.contains("how many weeks") || lq.contains("how long ago")) {
            return TemporalQueryIntent.DURATION_ARITHMETIC;
        }
        if (lq.contains("how many") || lq.contains("list all")) {
            return TemporalQueryIntent.ENUMERATION_WITH_WITNESSES;
        }
        if (lq.contains("current")
                || lq.contains("latest")
                || lq.contains("now ")
                || lq.contains("right now")
                || lq.contains("recently")
                || lq.contains("changed")
                || lq.contains("switched")
                || lq.contains("most recent")
                || lq.contains("anymore")) {
            return TemporalQueryIntent.STATE_UPDATE_LATEST;
        }
        return TemporalQueryIntent.GENERAL_EPISODIC;
    }

    private static String renderGraphBlock(
            TemporalQueryIntent intent,
            List<CanonicalEventNode> nodes,
            int dupMerged,
            int supersededCount
    ) {
        StringBuilder sb = new StringBuilder("<chronological_event_graph intent=\"")
                .append(intent.name())
                .append("\" unique_events=\"").append(nodes.size())
                .append("\" duplicates_merged=\"").append(dupMerged)
                .append("\" superseded_states=\"").append(supersededCount)
                .append("\">\n");
        for (int i = 0; i < nodes.size(); i++) {
            CanonicalEventNode n = nodes.get(i);
            sb.append("#").append(i + 1)
                    .append(" [").append(n.resolvedIsoDate())
                    .append(" | ").append(n.sessionId()).append("]");
            if (n.supersededByLaterEvent()) {
                sb.append(" [SUPERSEDED]");
            } else if (intent == TemporalQueryIntent.STATE_UPDATE_LATEST && i == nodes.size() - 1) {
                sb.append(" [LATEST_AUTHORITATIVE_STATE]");
            }
            if (n.duplicateMentionCount() > 1) {
                sb.append(" [MERGED_MENTIONS=").append(n.duplicateMentionCount()).append("]");
            }
            sb.append(" ").append(n.verbatimClauseSpan()).append('\n');
        }
        sb.append("</chronological_event_graph>");
        return sb.toString();
    }

    private static String resolveClauseIsoDate(String clause, LocalDate sessionDate, LocalDate refDate) {
        String lc = clause.toLowerCase(Locale.ROOT);
        if (lc.contains("yesterday")) {
            return sessionDate.minusDays(1).toString();
        }
        if (lc.contains("last week")) {
            return sessionDate.minusWeeks(1).toString();
        }
        Matcher agoM = Pattern.compile("(?i)\\b(\\d+|a|an|one|two|three|four|five|six)\\s+(days?|weeks?|months?)\\s+ago\\b").matcher(lc);
        if (agoM.find()) {
            int qty = switch (agoM.group(1)) {
                case "a", "an", "one" -> 1;
                case "two" -> 2;
                case "three" -> 3;
                case "four" -> 4;
                case "five" -> 5;
                case "six" -> 6;
                default -> Integer.parseInt(agoM.group(1));
            };
            String u = agoM.group(2);
            if (u.startsWith("day")) return sessionDate.minusDays(qty).toString();
            if (u.startsWith("week")) return sessionDate.minusWeeks(qty).toString();
            if (u.startsWith("month")) return sessionDate.minusMonths(qty).toString();
        }
        return sessionDate.toString();
    }

    private static String extractPrimaryEntityLabel(String span) {
        Matcher m = PROPER_ENTITY_PATTERN.matcher(span);
        List<String> cands = new ArrayList<>();
        while (m.find()) {
            String raw = m.group(1).trim();
            if (!NON_WITNESS_CAPS.contains(raw) && !NON_WITNESS_CAPS.contains(raw.split("\\s+")[0])) {
                cands.add(raw);
            }
        }
        return cands.isEmpty() ? "" : String.join(" / ", cands.subList(0, Math.min(2, cands.size())));
    }

    private static String canonicalizeKey(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    private static Set<String> extractDistinctiveTerms(String question) {
        Set<String> terms = new LinkedHashSet<>();
        for (String t : question.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (t.length() >= 4 && !STOP_WORDS.contains(t)) {
                terms.add(t);
                // 确定性英文名词复数词干还原
                if (t.endsWith("ies") && t.length() >= 5) {
                    terms.add(t.substring(0, t.length() - 3) + "y");
                    terms.add(t.substring(0, t.length() - 1));
                } else if (t.endsWith("s") && !t.endsWith("ss") && t.length() >= 5) {
                    terms.add(t.substring(0, t.length() - 1));
                }
                // 紧凑通用语言学语义同根扩展
                if (t.contains("airline") || t.contains("flight")) {
                    terms.add("airline");
                    terms.add("airway");
                    terms.add("flight");
                    terms.add("flew");
                    terms.add("ticket");
                    terms.add("trip");
                    terms.add("airport");
                }
                if (t.contains("wedding")) {
                    terms.add("wedding");
                    terms.add("married");
                    terms.add("marriage");
                }
                if (t.startsWith("grocer")) {
                    terms.add("grocer");
                    terms.add("market");
                    terms.add("store");
                }
            }
        }
        return terms;
    }

    private static boolean sharesMultiWordWitnessEntity(String labelA, String labelB) {
        if (labelA == null || labelA.isBlank() || labelB == null || labelB.isBlank()) {
            return false;
        }
        String[] partsA = labelA.split("\\s*/\\s*");
        String[] partsB = labelB.split("\\s*/\\s*");
        for (String a : partsA) {
            String na = canonicalizeKey(a);
            if (!na.contains(" ") || na.length() < 6) {
                continue;
            }
            for (String b : partsB) {
                String nb = canonicalizeKey(b);
                if (!nb.contains(" ") || nb.length() < 6) {
                    continue;
                }
                if (na.equals(nb)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int countLexicalHits(Set<String> terms, String text) {
        if (terms.isEmpty() || text == null || text.isBlank()) {
            return 0;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        int hits = 0;
        for (String t : terms) {
            if (lower.contains(t)) {
                hits++;
            }
        }
        return hits;
    }

    private float[] embedUnit(String text) {
        String clamped = text.length() > 512 ? text.substring(0, 512) : text;
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(clamped);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clamped, 1024);
    }

    private static double computeCosine(float[] a, float[] b) {
        if (a == null || b == null) {
            return 0.0;
        }
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        double denom = Math.sqrt(na * nb);
        return denom <= 1e-12 ? 0.0 : Math.max(-1.0, Math.min(1.0, dot / denom));
    }

    private static String extractFinalSpan(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        return m.find() ? m.group(2).trim() : "";
    }

    private static String clamp(String s, int maxLen) {
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalGraphsBuilt", totalGraphsBuilt.get());
        stats.put("totalDuplicatesMerged", totalDuplicatesMerged.get());
        stats.put("totalWitnessAuditsTriggered", totalWitnessAuditsTriggered.get());
        return Collections.unmodifiableMap(stats);
    }
}
