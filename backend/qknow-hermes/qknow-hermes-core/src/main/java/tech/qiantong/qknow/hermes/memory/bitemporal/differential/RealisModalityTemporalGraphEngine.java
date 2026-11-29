package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;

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
 * H-NSCDS v14 (Phase 19.2, RM-CEG) 实然情态过滤时间事件图引擎（定理 19.2）。
 * <p>
 * 彻底解决既有 {@link ChronologicalEventGraphEngine} 的四大结构缺陷：
 * <ol>
 *     <li><b>非实然情态污染与疑问句入图</b>：通过三态 {@link EventRealisModality} 门控 + 转折分句切分，
 *         将 {@code I'm planning/considering/leaning towards/think I'll} 等未发生意向及疑问句隔离出实然主图；</li>
 *     <li><b>前向 {@code maxEvents=12} 硬截断丢失尾部最新状态</b>：扩展至 18 槽、按意图优先保真（对状态更新锁定时间尾部最新节点），
 *         并在截断定稿之后仅对共享主题/实体同槽位历史边标注 {@code [SUPERSEDED]}；</li>
 *     <li><b>过早 140 字符截断丢失句尾新实体</b>：先在完整子句上完成超球面嵌入与实体提取，渲染时放宽至 260 字符居中窗；</li>
 *     <li><b>序数排列意图漏判</b>：补齐 {@code first, second and third / 1st, 2nd / from first to last} 归入 {@code CHRONOLOGICAL_ORDERING}。</li>
 * </ol>
 * </p>
 */
public class RealisModalityTemporalGraphEngine {

    public static final double DEFAULT_SCOPE_COSINE_THRESHOLD = 0.34;
    public static final double DEFAULT_DEDUP_COSINE_THRESHOLD = 0.82;
    public static final double DEFAULT_SUPERSEDES_TOPIC_COSINE = 0.32;
    public static final int DEFAULT_MAX_GRAPH_EVENTS = 18;
    public static final int DEFAULT_RENDER_WINDOW_CHARS = 260;

    private static final Pattern SENTENCE_SPLIT_PATTERN = Pattern.compile("(?<=[.!?])\\s+|\\r?\\n");
    private static final Pattern INTERROGATIVE_START_PATTERN = Pattern.compile(
            "(?i)^(?:should|would|could|can|do\\s+you\\s+think|what\\s+if|which\\s+(?:one\\s+)?should|is\\s+it\\s+better|are\\s+there|how\\s+can)\\b"
    );
    private static final Pattern CONCESSIVE_PIVOT_PATTERN = Pattern.compile(
            "(?i)(?:,\\s+(?:but|however|though|yet)\\s+|\\b(?:ended\\s+up|eventually|instead\\s+i)\\b)"
    );
    private static final Pattern RELATIVE_CLAUSE_PIVOT_PATTERN = Pattern.compile(
            "(?i),\\s+(?:who|which)\\s+"
    );
    private static final Pattern REALIS_FACTUAL_PIVOT_MARKERS = Pattern.compile(
            "(?i)\\b(?:ended\\s+up|already|just\\s+got\\s+back|just\\s+earned|took\\s+a|had\\s+a|flew\\s+on|attended|graduated|bought|switched|actually\\s+went|finally\\s+bought|completed|finished|won|moved|passed|received|married|placed\\s+an\\s+order|spent)\\b"
    );
    private static final Pattern IRREALIS_INTENT_PATTERN = Pattern.compile(
            "(?i)\\b(?:will\\s+(?:be|attend|fly|go|buy|start|try|book|take)|'ll\\s+(?:probably|likely|definitely|take|book|try|go|check|consider|be)"
                    + "|going\\s+to|gonna|plan(?:s|ning)?\\s+(?:to|on|(?:a|an|my|our)\\s+(?:[a-z]+\\s+){0,3}trip)|consider(?:s|ing)?|leaning\\s+towards?"
                    + "|thinking\\s+(?:about|of)|i\\s+think\\s+i(?:'ll|\\s+will)|hop(?:e|es|ing)\\s+to|want(?:s|ing)?\\s+to|would\\s+like\\s+to"
                    + "|might\\s+(?:go|try|buy|fly|book|be)|looking\\s+(?:into|to\\s+book|to\\s+travel|for)"
                    + "|i(?:'m|\\s+am)\\s+(?:flying|taking\\s+a\\s+flight|going\\s+on)"
                    + "|deciding\\s+between|trying\\s+to\\s+decide|scheduled\\s+to|next\\s+(?:week|month|year)|upcoming|deadline|unsure\\s+about|open\\s+to)\\b"
    );
    private static final Pattern REFERENCE_DATE_SUFFIX_PATTERN = Pattern.compile(
            "(?i)\\(\\s*current\\s+reference\\s+date\\s*:[^)]*\\)"
    );
    private static final Pattern ORDINAL_CHRONOLOGY_PATTERN = Pattern.compile(
            "(?i)\\b(?:chronolog|in\\s+order|order\\s+of|order\\s+in\\s+which|order\\s+from|before\\s+or\\s+after"
                    + "|which\\s+came\\s+first|what\\s+came\\s+first|which\\s+happened\\s+first|what\\s+happened\\s+first"
                    + "|earliest|oldest\\s+to\\s+newest|sequence\\s+of|first\\s*,\\s*second|1st\\s*,\\s*2nd"
                    + "|from\\s+earliest\\s+to\\s+latest|from\\s+first\\s+to\\s+last|earlier\\s+or\\s+later)\\b"
    );
    private static final Pattern PROPER_ENTITY_PATTERN = Pattern.compile(
            "\\b([A-Z][a-zA-Z0-9'&\\-]{1,24}(?:\\s+(?:[A-Z][a-zA-Z0-9'&\\-]{1,20}|and\\s+[A-Z][a-zA-Z0-9'&\\-]{1,20}))?)\\b"
    );

    private static final Set<String> STOP_WORDS = Set.of(
            "what", "when", "where", "which", "who", "whom", "how", "many", "much", "long", "ago",
            "did", "does", "do", "was", "were", "have", "had", "has", "been", "with", "from", "that",
            "this", "these", "those", "the", "and", "for", "order", "first", "second", "third",
            "last", "latest", "current", "now", "year", "month", "week", "day", "days", "weeks",
            "months", "years", "total", "list", "among", "before", "today", "earliest"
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
            "They", "You", "Our", "Your", "His", "Her", "Their", "Speaking"
    );

    public enum EventRealisModality {
        REALIS_FACTUAL,
        IRREALIS_INTENT_PLAN,
        INTERROGATIVE_NON_EVENT
    }

    public record ClauseModalityDecision(
            EventRealisModality modality,
            String effectiveRealisClause,
            String triggerMatched
    ) {
        public ClauseModalityDecision {
            modality = Objects.requireNonNullElse(modality, EventRealisModality.REALIS_FACTUAL);
            effectiveRealisClause = effectiveRealisClause != null ? effectiveRealisClause : "";
            triggerMatched = triggerMatched != null ? triggerMatched : "";
        }
    }

    public record RealisTemporalEventNode(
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
            double questionScopeCosine,
            EventRealisModality modality,
            int lexicalHits
    ) {
        public RealisTemporalEventNode {
            eventId = eventId != null ? eventId : "";
            canonicalKey = canonicalKey != null ? canonicalKey : "";
            entityLabel = entityLabel != null ? entityLabel : "";
            resolvedIsoDate = resolvedIsoDate != null ? resolvedIsoDate : "";
            sessionId = sessionId != null ? sessionId : "";
            sessionIsoDate = sessionIsoDate != null ? sessionIsoDate : "";
            verbatimClauseSpan = verbatimClauseSpan != null ? verbatimClauseSpan : "";
            modality = Objects.requireNonNullElse(modality, EventRealisModality.REALIS_FACTUAL);
        }
    }

    public record RealisTemporalGraphReceipt(
            String requestId,
            ChronologicalEventGraphEngine.TemporalQueryIntent intent,
            List<RealisTemporalEventNode> topologicallyOrderedEvents,
            int rawEventsExtracted,
            int irrealisFilteredCount,
            int interrogativeFilteredCount,
            int duplicatesMerged,
            int supersededStateCount,
            boolean latestRealisPreserved,
            List<String> distinctNamedWitnesses,
            String renderedEventGraphBlock,
            long builtAtMs
    ) {
        public RealisTemporalGraphReceipt {
            requestId = requestId != null ? requestId : "";
            intent = Objects.requireNonNullElse(intent, ChronologicalEventGraphEngine.TemporalQueryIntent.GENERAL_EPISODIC);
            topologicallyOrderedEvents = List.copyOf(Objects.requireNonNullElse(topologicallyOrderedEvents, List.of()));
            distinctNamedWitnesses = List.copyOf(Objects.requireNonNullElse(distinctNamedWitnesses, List.of()));
            renderedEventGraphBlock = renderedEventGraphBlock != null ? renderedEventGraphBlock : "";
        }
    }

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final AtomicLong totalRealisGraphsBuilt = new AtomicLong(0L);
    private final AtomicLong totalIrrealisFiltered = new AtomicLong(0L);
    private final AtomicLong totalInterrogativesFiltered = new AtomicLong(0L);

    public RealisModalityTemporalGraphEngine() {
        this(null);
    }

    public RealisModalityTemporalGraphEngine(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * 三态实然情态判别（支持转折分句提取右半句实然事件，严格隔离意向计划与疑问句）。
     */
    public static ClauseModalityDecision classifyClauseRealisModality(String rawClause) {
        String clause = rawClause != null ? rawClause.trim() : "";
        if (clause.length() < 12) {
            return new ClauseModalityDecision(EventRealisModality.IRREALIS_INTENT_PLAN, "", "TOO_SHORT");
        }
        if (clause.endsWith("?") || INTERROGATIVE_START_PATTERN.matcher(clause).find()) {
            return new ClauseModalityDecision(EventRealisModality.INTERROGATIVE_NON_EVENT, "", "INTERROGATIVE");
        }

        // 检查“先考虑后实际发生”转折复合句（如 "I was considering A, but ended up buying B."）
        Matcher pivotMatcher = CONCESSIVE_PIVOT_PATTERN.matcher(clause);
        if (pivotMatcher.find()) {
            String left = clause.substring(0, pivotMatcher.start()).trim();
            String right = clause.substring(pivotMatcher.start()).replaceFirst("^[,\\s]+", "").trim();
            if (right.length() >= 10 && REALIS_FACTUAL_PIVOT_MARKERS.matcher(right).find()
                    && !IRREALIS_INTENT_PATTERN.matcher(right).find()) {
                return new ClauseModalityDecision(EventRealisModality.REALIS_FACTUAL, right, "CONCESSIVE_REALIS_RIGHT");
            }
            if (left.length() >= 12 && !IRREALIS_INTENT_PATTERN.matcher(left).find()
                    && IRREALIS_INTENT_PATTERN.matcher(right).find()) {
                return new ClauseModalityDecision(EventRealisModality.REALIS_FACTUAL, left, "CONCESSIVE_REALIS_LEFT");
            }
        }

        Matcher relPivot = RELATIVE_CLAUSE_PIVOT_PATTERN.matcher(clause);
        if (relPivot.find()) {
            String relRight = clause.substring(relPivot.start()).replaceFirst("^[,\\s]+", "").trim();
            if (relRight.length() >= 10 && REALIS_FACTUAL_PIVOT_MARKERS.matcher(relRight).find()
                    && !IRREALIS_INTENT_PATTERN.matcher(relRight).find()) {
                return new ClauseModalityDecision(EventRealisModality.REALIS_FACTUAL, clause, "RELATIVE_CLAUSE_REALIS");
            }
        }

        Matcher irr = IRREALIS_INTENT_PATTERN.matcher(clause);
        if (irr.find() && !REALIS_FACTUAL_PIVOT_MARKERS.matcher(clause).find()) {
            return new ClauseModalityDecision(EventRealisModality.IRREALIS_INTENT_PLAN, "", irr.group());
        }
        return new ClauseModalityDecision(EventRealisModality.REALIS_FACTUAL, clause, "");
    }

    /**
     * 构建实然情态净化后的跨会话时间拓扑图（仅采样 USER 权威轮次，尾部状态保护 + 截断后同槽位覆写）。
     */
    public RealisTemporalGraphReceipt buildRealisChronologicalEventGraph(
            String requestId,
            String question,
            float[] queryUnit1024,
            List<ProvenanceAnnotatedSession> sessions,
            LocalDate refDate,
            int maxEvents
    ) {
        totalRealisGraphsBuilt.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-rmceg";
        String safeQ = question != null ? question.trim() : "";
        ChronologicalEventGraphEngine.TemporalQueryIntent intent = classifyTemporalIntent(safeQ);
        if (sessions == null || sessions.isEmpty() || safeQ.isBlank()) {
            return new RealisTemporalGraphReceipt(
                    safeReq, intent, List.of(), 0, 0, 0, 0, 0, false, List.of(), "", System.currentTimeMillis()
            );
        }

        LocalDate safeRef = refDate != null ? refDate : LocalDate.now();
        int cap = maxEvents > 0 ? maxEvents : DEFAULT_MAX_GRAPH_EVENTS;
        float[] qVec = (queryUnit1024 != null && queryUnit1024.length > 0) ? queryUnit1024 : embedUnit(safeQ);
        Set<String> qTerms = extractDistinctiveTerms(safeQ);

        List<RealisTemporalEventNode> rawNodes = new ArrayList<>();
        int seq = 0;
        int irrealisCount = 0;
        int interrogativeCount = 0;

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
                    String trimmed = rawClause == null ? "" : rawClause.trim();
                    if (trimmed.length() < 12) {
                        continue;
                    }
                    ClauseModalityDecision modDecision = classifyClauseRealisModality(trimmed);
                    if (modDecision.modality() == EventRealisModality.INTERROGATIVE_NON_EVENT) {
                        interrogativeCount++;
                        continue;
                    }
                    if (modDecision.modality() == EventRealisModality.IRREALIS_INTENT_PLAN) {
                        irrealisCount++;
                        continue;
                    }

                    // 在未截断的完整实然子句上完成语义计算、词法命中与实体提取
                    String fullClause = modDecision.effectiveRealisClause();
                    double cos = computeCosine(qVec, embedUnit(fullClause));
                    int lexHits = countLexicalHits(qTerms, fullClause);
                    if (lexHits == 0 && cos < DEFAULT_SCOPE_COSINE_THRESHOLD) {
                        continue;
                    }

                    String resolvedIso = resolveClauseIsoDate(fullClause, sessionDate);
                    LocalDate resolvedDate = LocalDate.parse(resolvedIso);
                    long exactDays = ChronoUnit.DAYS.between(resolvedDate, safeRef);
                    String entityLabel = extractPrimaryEntityLabel(fullClause);
                    String canonKey = canonicalizeKey(entityLabel.isBlank() ? fullClause : entityLabel);
                    String centeredSpan = centerWindowAroundEvidence(fullClause, entityLabel, qTerms, DEFAULT_RENDER_WINDOW_CHARS);

                    seq++;
                    rawNodes.add(new RealisTemporalEventNode(
                            "rev_" + seq,
                            canonKey,
                            entityLabel,
                            resolvedIso,
                            session.sessionId(),
                            sessionDate.toString(),
                            tIdx,
                            exactDays,
                            centeredSpan,
                            false,
                            1,
                            cos,
                            EventRealisModality.REALIS_FACTUAL,
                            lexHits
                    ));
                }
            }
        }

        totalIrrealisFiltered.addAndGet(irrealisCount);
        totalInterrogativesFiltered.addAndGet(interrogativeCount);

        if (rawNodes.isEmpty()) {
            return new RealisTemporalGraphReceipt(
                    safeReq, intent, List.of(), 0, irrealisCount, interrogativeCount,
                    0, 0, false, List.of(), "", System.currentTimeMillis()
            );
        }

        // 先严格按时间升序排列，再执行规范键 / 多词见证共享 / S^1023 余弦等价类去重
        rawNodes.sort(Comparator.comparing(RealisTemporalEventNode::resolvedIsoDate)
                .thenComparing(RealisTemporalEventNode::sessionIsoDate)
                .thenComparingInt(RealisTemporalEventNode::turnIndex));

        List<RealisTemporalEventNode> merged = new ArrayList<>();
        List<float[]> mergedVecs = new ArrayList<>();
        int dupMerged = 0;

        for (RealisTemporalEventNode cand : rawNodes) {
            float[] cVec = embedUnit(cand.verbatimClauseSpan());
            int matchIdx = -1;
            for (int i = 0; i < merged.size(); i++) {
                RealisTemporalEventNode existing = merged.get(i);
                boolean sameKey = !cand.canonicalKey().isBlank() && cand.canonicalKey().equals(existing.canonicalKey());
                boolean sharedMultiWord = sharesMultiWordWitnessEntity(cand.entityLabel(), existing.entityLabel());
                boolean highSim = computeCosine(cVec, mergedVecs.get(i)) >= DEFAULT_DEDUP_COSINE_THRESHOLD;
                if (sameKey || sharedMultiWord || highSim) {
                    if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST
                            && !cand.resolvedIsoDate().equals(existing.resolvedIsoDate())) {
                        continue;
                    }
                    matchIdx = i;
                    break;
                }
            }
            if (matchIdx >= 0) {
                RealisTemporalEventNode ex = merged.get(matchIdx);
                merged.set(matchIdx, new RealisTemporalEventNode(
                        ex.eventId(), ex.canonicalKey(),
                        !ex.entityLabel().isBlank() ? ex.entityLabel() : cand.entityLabel(),
                        ex.resolvedIsoDate(), ex.sessionId(), ex.sessionIsoDate(), ex.turnIndex(),
                        ex.exactDaysFromRef(), ex.verbatimClauseSpan(), ex.supersededByLaterEvent(),
                        ex.duplicateMentionCount() + 1,
                        Math.max(ex.questionScopeCosine(), cand.questionScopeCosine()),
                        EventRealisModality.REALIS_FACTUAL,
                        Math.max(ex.lexicalHits(), cand.lexicalHits())
                ));
                dupMerged++;
            } else {
                merged.add(cand);
                mergedVecs.add(cVec);
            }
        }

        // 意图感知有界截取：严格保护尾部最新实然状态节点不被截断丢失
        List<RealisTemporalEventNode> bounded;
        boolean latestPreserved = false;
        if (merged.size() <= cap) {
            bounded = new ArrayList<>(merged);
            latestPreserved = !bounded.isEmpty();
        } else {
            bounded = selectBoundedPreservingLatest(merged, intent, cap);
            latestPreserved = !bounded.isEmpty();
        }

        // 在截断定稿之后，仅对 STATE_UPDATE_LATEST 中与尾部最新实然节点同槽位/强主题相关的早期边标为 SUPERSEDED
        int supersededCount = 0;
        if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST && bounded.size() >= 2) {
            RealisTemporalEventNode latestNode = bounded.get(bounded.size() - 1);
            float[] latestVec = embedUnit(latestNode.verbatimClauseSpan());
            for (int i = 0; i < bounded.size() - 1; i++) {
                RealisTemporalEventNode oldNode = bounded.get(i);
                boolean sameTopic = oldNode.lexicalHits() > 0
                        || (!oldNode.canonicalKey().isBlank() && oldNode.canonicalKey().equals(latestNode.canonicalKey()))
                        || computeCosine(latestVec, embedUnit(oldNode.verbatimClauseSpan())) >= DEFAULT_SUPERSEDES_TOPIC_COSINE;
                if (sameTopic) {
                    bounded.set(i, new RealisTemporalEventNode(
                            oldNode.eventId(), oldNode.canonicalKey(), oldNode.entityLabel(),
                            oldNode.resolvedIsoDate(), oldNode.sessionId(), oldNode.sessionIsoDate(),
                            oldNode.turnIndex(), oldNode.exactDaysFromRef(), oldNode.verbatimClauseSpan(),
                            true, oldNode.duplicateMentionCount(), oldNode.questionScopeCosine(),
                            oldNode.modality(), oldNode.lexicalHits()
                    ));
                    supersededCount++;
                }
            }
        }

        Set<String> witnesses = new LinkedHashSet<>();
        for (RealisTemporalEventNode node : bounded) {
            if (!node.entityLabel().isBlank()) {
                witnesses.add(node.entityLabel());
            }
        }

        String rendered = renderRealisGraphBlock(intent, bounded, irrealisCount, interrogativeCount, dupMerged, supersededCount);
        return new RealisTemporalGraphReceipt(
                safeReq, intent, bounded, rawNodes.size(), irrealisCount, interrogativeCount,
                dupMerged, supersededCount, latestPreserved, new ArrayList<>(witnesses),
                rendered, System.currentTimeMillis()
        );
    }

    public static ChronologicalEventGraphEngine.TemporalQueryIntent classifyTemporalIntent(String question) {
        String stripped = question != null
                ? REFERENCE_DATE_SUFFIX_PATTERN.matcher(question).replaceAll(" ").trim()
                : "";
        String lq = stripped.toLowerCase(Locale.ROOT);
        if (ORDINAL_CHRONOLOGY_PATTERN.matcher(lq).find()) {
            return ChronologicalEventGraphEngine.TemporalQueryIntent.CHRONOLOGICAL_ORDERING;
        }
        if (lq.contains("how many days") || lq.contains("how many weeks") || lq.contains("how long ago")) {
            return ChronologicalEventGraphEngine.TemporalQueryIntent.DURATION_ARITHMETIC;
        }
        if (lq.contains("how many") || lq.contains("list all")) {
            return ChronologicalEventGraphEngine.TemporalQueryIntent.ENUMERATION_WITH_WITNESSES;
        }
        if (lq.contains("current") || lq.contains("latest") || lq.contains("now ") || lq.contains("right now")
                || lq.contains("recently") || lq.contains("changed") || lq.contains("switched")
                || lq.contains("most recent") || lq.contains("anymore")) {
            return ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST;
        }
        return ChronologicalEventGraphEngine.TemporalQueryIntent.GENERAL_EPISODIC;
    }

    private static List<RealisTemporalEventNode> selectBoundedPreservingLatest(
            List<RealisTemporalEventNode> mergedAsc,
            ChronologicalEventGraphEngine.TemporalQueryIntent intent,
            int cap
    ) {
        Set<RealisTemporalEventNode> selected = new LinkedHashSet<>();
        List<RealisTemporalEventNode> pool = new ArrayList<>(mergedAsc);
        if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST && !pool.isEmpty()) {
            // 绝对保住时间最晚且具词法或最高余弦关联的实然尾节点
            RealisTemporalEventNode tailBest = pool.get(pool.size() - 1);
            for (int i = pool.size() - 1; i >= Math.max(0, pool.size() - 3); i--) {
                if (pool.get(i).lexicalHits() > tailBest.lexicalHits()) {
                    tailBest = pool.get(i);
                }
            }
            selected.add(tailBest);
            pool.remove(tailBest);
        }
        pool.sort(Comparator.comparingDouble((RealisTemporalEventNode n) -> relevanceScore(n)).reversed());
        for (RealisTemporalEventNode n : pool) {
            if (selected.size() >= cap) {
                break;
            }
            selected.add(n);
        }
        List<RealisTemporalEventNode> reordered = new ArrayList<>(selected);
        reordered.sort(Comparator.comparing(RealisTemporalEventNode::resolvedIsoDate)
                .thenComparing(RealisTemporalEventNode::sessionIsoDate)
                .thenComparingInt(RealisTemporalEventNode::turnIndex));
        return reordered;
    }

    private static double relevanceScore(RealisTemporalEventNode n) {
        return (n.lexicalHits() > 0 ? 2.0 : 0.0)
                + n.questionScopeCosine()
                + (n.entityLabel().isBlank() ? 0.0 : 0.35);
    }

    private static String renderRealisGraphBlock(
            ChronologicalEventGraphEngine.TemporalQueryIntent intent,
            List<RealisTemporalEventNode> nodes,
            int irrealisFiltered,
            int interrogativesFiltered,
            int dupMerged,
            int supersededCount
    ) {
        StringBuilder sb = new StringBuilder("<chronological_event_graph modality=\"REALIS_ONLY\" intent=\"")
                .append(intent.name())
                .append("\" unique_events=\"").append(nodes.size())
                .append("\" irrealis_filtered=\"").append(irrealisFiltered)
                .append("\" interrogatives_filtered=\"").append(interrogativesFiltered)
                .append("\" duplicates_merged=\"").append(dupMerged)
                .append("\" superseded_states=\"").append(supersededCount)
                .append("\">\n");
        for (int i = 0; i < nodes.size(); i++) {
            RealisTemporalEventNode n = nodes.get(i);
            sb.append("#").append(i + 1)
                    .append(" [").append(n.resolvedIsoDate())
                    .append(" | ").append(n.sessionId()).append("]");
            if (n.supersededByLaterEvent()) {
                sb.append(" [SUPERSEDED]");
            } else if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST && i == nodes.size() - 1) {
                sb.append(" [LATEST_AUTHORITATIVE_STATE]");
            }
            if (n.duplicateMentionCount() > 1) {
                sb.append(" [MERGED_MENTIONS=").append(n.duplicateMentionCount()).append("]");
            }
            sb.append(" ").append(n.verbatimClauseSpan()).append('\n');
        }
        if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.ENUMERATION_WITH_WITNESSES) {
            sb.append("[RM-CEG Compact Witness Format] Keep Final Answer concise without parenthetical commentary: ")
                    .append("e.g., `3 (<Entity1>, <Entity2>, <Entity3>)`.\n");
        } else if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.CHRONOLOGICAL_ORDERING) {
            sb.append("[RM-CEG Strict Realis Order] Only realis occurred events are listed above in ascending date order; preserve ALL distinct realis events in exact #1 -> #N order.\n");
        }
        sb.append("</chronological_event_graph>");
        return sb.toString();
    }

    public static String centerWindowAroundEvidence(
            String fullClause,
            String entityLabel,
            Set<String> qTerms,
            int maxChars
    ) {
        String normalized = fullClause.replaceAll("\\s+", " ").trim();
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        int anchor = -1;
        if (entityLabel != null && !entityLabel.isBlank()) {
            String firstEnt = entityLabel.split("\\s*/\\s*")[0].trim().toLowerCase(Locale.ROOT);
            anchor = lower.indexOf(firstEnt);
        }
        if (anchor < 0) {
            for (String t : qTerms) {
                int idx = lower.indexOf(t);
                if (idx >= 0) {
                    anchor = idx;
                    break;
                }
            }
        }
        if (anchor < 0 || anchor < maxChars - 40) {
            return normalized.substring(0, maxChars) + "...";
        }
        int start = Math.max(0, anchor - maxChars / 2);
        int end = Math.min(normalized.length(), start + maxChars);
        if (end - start < maxChars) {
            start = Math.max(0, end - maxChars);
        }
        return (start > 0 ? "..." : "") + normalized.substring(start, end) + (end < normalized.length() ? "..." : "");
    }

    private static String resolveClauseIsoDate(String clause, LocalDate sessionDate) {
        String lc = clause.toLowerCase(Locale.ROOT);
        if (lc.contains("yesterday") || lc.contains("yesterady")) {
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

    public static String extractPrimaryEntityLabel(String span) {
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

    public static String canonicalizeKey(String raw) {
        return raw == null ? "" : raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    public static Set<String> extractDistinctiveTerms(String question) {
        Set<String> terms = new LinkedHashSet<>();
        for (String t : question.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (t.length() >= 4 && !STOP_WORDS.contains(t)) {
                terms.add(t);
                if (t.endsWith("ies") && t.length() >= 5) {
                    terms.add(t.substring(0, t.length() - 3) + "y");
                    terms.add(t.substring(0, t.length() - 1));
                } else if (t.endsWith("s") && !t.endsWith("ss") && t.length() >= 5) {
                    terms.add(t.substring(0, t.length() - 1));
                }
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
                if (t.contains("graduat")) {
                    terms.add("graduat");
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

    public static int countLexicalHits(Set<String> terms, String text) {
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

    public static boolean sharesMultiWordWitnessEntity(String labelA, String labelB) {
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
                if (nb.contains(" ") && nb.length() >= 6 && na.equals(nb)) {
                    return true;
                }
            }
        }
        return false;
    }

    private float[] embedUnit(String text) {
        String clamped = text.length() > 512 ? text.substring(0, 512) : text;
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(clamped);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clamped, 1024);
    }

    public static double computeCosine(float[] a, float[] b) {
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

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalRealisGraphsBuilt", totalRealisGraphsBuilt.get());
        stats.put("totalIrrealisFiltered", totalIrrealisFiltered.get());
        stats.put("totalInterrogativesFiltered", totalInterrogativesFiltered.get());
        return Collections.unmodifiableMap(stats);
    }
}
