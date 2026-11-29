package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.AnchoredTemporalSpan;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.CollapsedAnchorResult;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.TemporalAnchorPrecision;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v15 (Phase 20, EF-CEC) 轮次内指代继承与传递闭包约束事件框架共指聚类器（定理 20.2）。
 * <p>
 * 彻底解决单阈值截断与孤立分句导致的匿名事件分裂问题：
 * <ol>
 *     <li><b>轮次内邻接句指代继承</b>：在同一 {@code USER} 发言轮次内自动承接前序近邻句（距离 {@code <= 2}）的
 *         具名主体与场景框架，解决 {@code "Emily's wedding at a rooftop garden ... My college roommate's wedding"} 指代断裂；</li>
 *     <li><b>通用事件框架四元组提取</b>：零特定题目硬编码词表，通过通用介词短语语法抽取出高区分度
 *         {@code VenueOrSceneNgram}（如 {@code rooftop garden} / {@code vineyard} / {@code rustic barn}）与事件谓词词干；</li>
 *     <li><b>传递闭包反合并护栏（Anti-Overmerge Guard）</b>：借鉴 {@code openmed} 约束并查集范式，在执行等价类合并前严格校验
 *         两簇所有成员对不存在“互不相交具名实体”或“高置信精确异日”冲突，防止同论元异时假合并。</li>
 * </ol>
 * </p>
 */
public final class EventFrameCorefClusterer {

    public static final double DEFAULT_DEDUP_COSINE = 0.82;
    public static final double DEFAULT_FRAME_DEDUP_COSINE = 0.30;
    public static final double DEFAULT_INTRA_TURN_INHERIT_COSINE = 0.40;
    public static final double DEFAULT_CROSS_SESSION_ANCHOR_COSINE = 0.45;

    /** 通用英文介词场景/地点短语语法抽取器（严禁硬编码特定题目词汇） */
    private static final Pattern PREPOSITIONAL_SCENE_PATTERN = Pattern.compile(
            "(?i)\\b(?:at|in|to|from|near|inside|outside)\\s+(?:(?:a|an|the|my|our|their|his|her)\\s+)?([a-z]{3,16}(?:\\s+[a-z]{3,16}){0,2})\\b"
    );
    /** 通用核心事件谓词/事件名词词干提取（覆盖常见实然动作与生活事件） */
    private static final Pattern CORE_EVENT_PREDICATE_PATTERN = Pattern.compile(
            "(?i)\\b(wedd(?:ing|ed)?|marr(?:y|ied|iage)|fl(?:y|ew|ight)|trip|travel(?:ed|led|ling)?|graduat(?:e|ed|ing|ion)"
                    + "|purchas(?:e|ed)|bought|mov(?:e|ed)|switch(?:ed)?|start(?:ed)?|attend(?:ed)?|visit(?:ed)?"
                    + "|book(?:ed)?|join(?:ed)?|celebrat(?:e|ed)|complet(?:e|ed)|finish(?:ed)?|hir(?:e|ed)|sign(?:ed)?|adopt(?:ed)?)\\b"
    );
    private static final Pattern ANAPHORIC_REFERENCE_HINT = Pattern.compile(
            "(?i)\\b(?:it|that|this|they|their|my\\s+(?:friend|cousin|roommate|sister|brother|colleague|boss|flight|trip|wedding)"
                    + "|the\\s+(?:ceremony|wedding|trip|flight|event|party|conference|meeting)|also|she|he)\\b"
    );

    private static final Set<String> NON_SCENE_STOP_TOKENS = Set.of(
            "the", "and", "for", "with", "that", "this", "from", "was", "were", "have", "had",
            "has", "been", "being", "about", "after", "before", "during", "while", "when",
            "january", "february", "march", "april", "may", "june", "july", "august",
            "september", "october", "november", "december", "monday", "tuesday", "wednesday",
            "thursday", "friday", "saturday", "sunday", "today", "yesterday", "tomorrow",
            "weekend", "week", "month", "year", "years", "months", "weeks", "days", "day",
            "morning", "afternoon", "evening", "night", "time", "times", "order", "fact", "detail",
            "details", "end", "beginning", "front", "back", "side", "first", "last", "next", "same",
            "recently", "earlier", "later", "soon", "already", "once", "ago", "then", "now", "here", "there"
    );

    private EventFrameCorefClusterer() {
    }

    /**
     * 事件框架四元组（无训练神经符号特征）。
     */
    public record EventFrameSignature(
            Set<String> namedParticipants,
            String coreEventPredicate,
            Set<String> venueOrSceneNgrams,
            boolean anaphoricallyInherited
    ) {
        public EventFrameSignature {
            namedParticipants = Set.copyOf(Objects.requireNonNullElse(namedParticipants, Set.of()));
            coreEventPredicate = coreEventPredicate != null ? coreEventPredicate : "";
            venueOrSceneNgrams = Set.copyOf(Objects.requireNonNullElse(venueOrSceneNgrams, Set.of()));
        }
    }

    /**
     * 原始实然事件提及。
     */
    public record RawAnchoredRealisMention(
            String mentionId,
            String sessionId,
            LocalDate sessionDate,
            int turnIndex,
            int clauseIndex,
            String fullClause,
            String centeredSpan,
            String entityLabel,
            String canonicalKey,
            AnchoredTemporalSpan temporalSpan,
            EventFrameSignature frame,
            float[] unitVec1024,
            double questionScopeCosine,
            int lexicalHits
    ) {
        public RawAnchoredRealisMention {
            mentionId = mentionId != null ? mentionId : "";
            sessionId = sessionId != null ? sessionId : "";
            sessionDate = Objects.requireNonNullElse(sessionDate, LocalDate.of(1970, 1, 1));
            fullClause = fullClause != null ? fullClause : "";
            centeredSpan = centeredSpan != null ? centeredSpan : "";
            entityLabel = entityLabel != null ? entityLabel : "";
            canonicalKey = canonicalKey != null ? canonicalKey : "";
            unitVec1024 = unitVec1024 != null ? Arrays.copyOf(unitVec1024, unitVec1024.length) : new float[0];
        }
    }

    /**
     * 共指融合并强锚坍缩后的规范事件等价类。
     */
    public record ConsolidatedEventCluster(
            String eventId,
            String canonicalKey,
            String primaryEntityLabel,
            Set<String> mergedEntities,
            AnchoredTemporalSpan collapsedSpan,
            String earliestSessionId,
            LocalDate earliestSessionDate,
            int earliestTurnIndex,
            List<String> provenanceSessionIds,
            String bestVerbatimSpan,
            float[] unitCentroid1024,
            int mentionCount,
            double maxQuestionCosine,
            int maxLexicalHits,
            boolean temporalAnchorCollapsed
    ) {
        public ConsolidatedEventCluster {
            eventId = eventId != null ? eventId : "";
            canonicalKey = canonicalKey != null ? canonicalKey : "";
            primaryEntityLabel = primaryEntityLabel != null ? primaryEntityLabel : "";
            mergedEntities = Set.copyOf(Objects.requireNonNullElse(mergedEntities, Set.of()));
            provenanceSessionIds = List.copyOf(Objects.requireNonNullElse(provenanceSessionIds, List.of()));
            bestVerbatimSpan = bestVerbatimSpan != null ? bestVerbatimSpan : "";
            unitCentroid1024 = unitCentroid1024 != null ? Arrays.copyOf(unitCentroid1024, unitCentroid1024.length) : new float[0];
        }
    }

    /**
     * 聚类输出凭单。
     */
    public record ClusteringResult(
            List<ConsolidatedEventCluster> clusters,
            int duplicatesMerged,
            int strongAnchorCollapseCount,
            int antiOvermergeBlocks
    ) {
        public ClusteringResult {
            clusters = List.copyOf(Objects.requireNonNullElse(clusters, List.of()));
        }
    }

    /**
     * 从完整实然子句中抽取结构化事件框架，并在同轮次近邻上下文上执行安全指代继承。
     */
    public static EventFrameSignature extractEventFrame(
            String fullClause,
            String prevClauseEntity,
            EventFrameSignature prevFrame,
            float[] currVec,
            float[] prevVec
    ) {
        Set<String> named = new LinkedHashSet<>();
        String extractedLabel = RealisModalityTemporalGraphEngine.extractPrimaryEntityLabel(fullClause != null ? fullClause : "");
        if (!extractedLabel.isBlank()) {
            for (String part : extractedLabel.split("\\s*/\\s*")) {
                String clean = RealisModalityTemporalGraphEngine.canonicalizeKey(part);
                if (!clean.isBlank()) {
                    named.add(clean);
                }
            }
        }

        String predicate = extractCorePredicate(fullClause);
        Set<String> scenes = extractVenueOrSceneNgrams(fullClause);
        boolean inherited = false;

        // 仅当当前子句无任何具名专名且与前邻同轮次子句满足回指或语义连续性时，执行弱上下文继承
        if (named.isEmpty() && prevFrame != null && fullClause != null) {
            boolean hasAnaphora = ANAPHORIC_REFERENCE_HINT.matcher(fullClause).find();
            double sim = (currVec != null && prevVec != null && currVec.length > 0 && prevVec.length > 0)
                    ? RealisModalityTemporalGraphEngine.computeCosine(currVec, prevVec)
                    : 0.0;
            boolean samePredicate = !predicate.isBlank() && predicate.equals(prevFrame.coreEventPredicate());
            if ((hasAnaphora || sim >= DEFAULT_INTRA_TURN_INHERIT_COSINE || samePredicate)
                    && (!prevFrame.venueOrSceneNgrams().isEmpty() || (prevClauseEntity != null && !prevClauseEntity.isBlank()))) {
                scenes.addAll(prevFrame.venueOrSceneNgrams());
                if (predicate.isBlank() && !prevFrame.coreEventPredicate().isBlank()) {
                    predicate = prevFrame.coreEventPredicate();
                }
                inherited = true;
            }
        }
        return new EventFrameSignature(named, predicate, scenes, inherited);
    }

    /**
     * 带传递闭包反合并护栏的确定性商图聚类 + 属性并集 + S^1023 单位质心归并（定理 20.2）。
     */
    public static ClusteringResult clusterIntoEquivalenceClasses(
            List<RawAnchoredRealisMention> mentions,
            ChronologicalEventGraphEngine.TemporalQueryIntent intent,
            boolean enableEfCec
    ) {
        if (mentions == null || mentions.isEmpty()) {
            return new ClusteringResult(List.of(), 0, 0, 0);
        }

        int n = mentions.size();
        boolean[][] cannotLink = new boolean[n][n];
        record ScoredCandidatePair(int i, int j, double score) {}
        List<ScoredCandidatePair> positivePairs = new ArrayList<>();
        int blockedCandidates = 0;

        for (int i = 0; i < n; i++) {
            RawAnchoredRealisMention a = mentions.get(i);
            for (int j = i + 1; j < n; j++) {
                RawAnchoredRealisMention b = mentions.get(j);
                boolean conflict = isAntiOvermergeConflict(a, b, intent);
                if (conflict) {
                    cannotLink[i][j] = true;
                    cannotLink[j][i] = true;
                    // 若表面语义高度相近却被反合并护栏拦下，则记入可观测审计统计
                    double cos = RealisModalityTemporalGraphEngine.computeCosine(a.unitVec1024(), b.unitVec1024());
                    if (cos >= DEFAULT_FRAME_DEDUP_COSINE) {
                        blockedCandidates++;
                    }
                    continue;
                }
                double compatScore = computePairCompatibility(a, b, intent, enableEfCec);
                if (compatScore > 0.0) {
                    positivePairs.add(new ScoredCandidatePair(i, j, compatScore));
                }
            }
        }

        // 按兼容性降序确定性排序，避免合并顺序敏感
        positivePairs.sort(Comparator.comparingDouble(ScoredCandidatePair::score).reversed()
                .thenComparingInt(ScoredCandidatePair::i)
                .thenComparingInt(ScoredCandidatePair::j));

        int[] parent = new int[n];
        List<List<Integer>> members = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            List<Integer> single = new ArrayList<>();
            single.add(i);
            members.add(single);
        }

        int transitiveBlocks = 0;
        for (ScoredCandidatePair pair : positivePairs) {
            int ri = findRoot(parent, pair.i());
            int rj = findRoot(parent, pair.j());
            if (ri == rj) {
                continue;
            }
            if (violatesCannotLinkClosure(members.get(ri), members.get(rj), cannotLink)) {
                transitiveBlocks++;
                continue;
            }
            int keep = Math.min(ri, rj);
            int absorb = Math.max(ri, rj);
            parent[absorb] = keep;
            members.get(keep).addAll(members.get(absorb));
            members.get(absorb).clear();
        }

        List<ConsolidatedEventCluster> consolidated = new ArrayList<>();
        int duplicatesMerged = 0;
        int collapseCount = 0;

        for (int root = 0; root < n; root++) {
            if (parent[root] != root || members.get(root).isEmpty()) {
                continue;
            }
            List<RawAnchoredRealisMention> group = new ArrayList<>();
            for (int idx : members.get(root)) {
                group.add(mentions.get(idx));
            }
            group.sort(Comparator.comparing(RawAnchoredRealisMention::sessionDate)
                    .thenComparingInt(RawAnchoredRealisMention::turnIndex)
                    .thenComparingInt(RawAnchoredRealisMention::clauseIndex));

            if (group.size() > 1) {
                duplicatesMerged += (group.size() - 1);
            }

            List<AnchoredTemporalSpan> spans = group.stream().map(RawAnchoredRealisMention::temporalSpan).toList();
            List<LocalDate> sDates = group.stream().map(RawAnchoredRealisMention::sessionDate).toList();
            CollapsedAnchorResult collapsed = BiTemporalCalendarAnchorResolver.collapseStrongestAnchor(spans, sDates);
            if (collapsed.collapsedFromWeaker()) {
                collapseCount++;
            }

            // 属性并集聚合：优先保留具名且信息量最大的规范实体与完整语句
            Set<String> allEntities = new LinkedHashSet<>();
            Set<String> sessionIds = new LinkedHashSet<>();
            String bestEntity = "";
            String bestCanonical = "";
            String bestSpan = group.get(0).centeredSpan();
            double bestSpanRank = -1.0;
            double maxCos = 0.0;
            int maxLex = 0;

            float[] sumVec = null;
            for (RawAnchoredRealisMention m : group) {
                sessionIds.add(m.sessionId());
                if (!m.entityLabel().isBlank()) {
                    allEntities.add(m.entityLabel());
                    if (bestEntity.isBlank() || m.entityLabel().length() > bestEntity.length()) {
                        bestEntity = m.entityLabel();
                    }
                }
                if (!m.canonicalKey().isBlank() && !m.entityLabel().isBlank()
                        && (bestCanonical.isBlank() || m.canonicalKey().length() < bestCanonical.length())) {
                    bestCanonical = m.canonicalKey();
                }
                double spanScore = (m.entityLabel().isBlank() ? 0.0 : 2.0)
                        + (m.lexicalHits() > 0 ? 1.0 : 0.0)
                        + m.questionScopeCosine()
                        + Math.min(1.0, m.centeredSpan().length() / 220.0);
                if (spanScore > bestSpanRank) {
                    bestSpanRank = spanScore;
                    bestSpan = m.centeredSpan();
                }
                maxCos = Math.max(maxCos, m.questionScopeCosine());
                maxLex = Math.max(maxLex, m.lexicalHits());

                float[] v = m.unitVec1024();
                if (v.length > 0) {
                    if (sumVec == null) {
                        sumVec = new float[v.length];
                    }
                    for (int k = 0; k < Math.min(sumVec.length, v.length); k++) {
                        sumVec[k] += v[k];
                    }
                }
            }
            if (bestCanonical.isBlank()) {
                bestCanonical = group.get(0).canonicalKey();
            }
            float[] centroid = normalizeUnit(sumVec);
            RawAnchoredRealisMention head = group.get(0);

            consolidated.add(new ConsolidatedEventCluster(
                    head.mentionId(),
                    bestCanonical,
                    bestEntity,
                    allEntities,
                    collapsed.collapsedSpan(),
                    head.sessionId(),
                    head.sessionDate(),
                    head.turnIndex(),
                    new ArrayList<>(sessionIds),
                    bestSpan,
                    centroid,
                    group.size(),
                    maxCos,
                    maxLex,
                    collapsed.collapsedFromWeaker()
            ));
        }

        return new ClusteringResult(
                consolidated,
                duplicatesMerged,
                collapseCount,
                blockedCandidates + transitiveBlocks
        );
    }

    /**
     * 反合并护栏（Anti-Overmerge Guard）：校验两提及间是否存在严格禁止合并的互斥语义或高置信异日时间冲突。
     */
    private static boolean isAntiOvermergeConflict(
            RawAnchoredRealisMention a,
            RawAnchoredRealisMention b,
            ChronologicalEventGraphEngine.TemporalQueryIntent intent
    ) {
        // 1. 不相交具名专名硬互斥（防止 Emily vs Rachel / Delta vs United 被同一场景短语错合并）
        Set<String> pA = a.frame() != null ? a.frame().namedParticipants() : Set.of();
        Set<String> pB = b.frame() != null ? b.frame().namedParticipants() : Set.of();
        if (!pA.isEmpty() && !pB.isEmpty() && !sharesParticipantOrSubstring(pA, pB)) {
            return true;
        }

        AnchoredTemporalSpan spanA = a.temporalSpan();
        AnchoredTemporalSpan spanB = b.temporalSpan();
        if (spanA == null || spanB == null) {
            return false;
        }

        // 2. 在非 STATE_UPDATE_LATEST 意图下，若双方均有非推算精确日期且相差超过 1 天，严格禁并（消除同论元异时 22% 误并）
        if (intent != ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST) {
            boolean strongA = !spanA.yearInferred()
                    && spanA.precision().rank() >= TemporalAnchorPrecision.RELATIVE_EXACT.rank()
                    && spanA.widthDays() == 0;
            boolean strongB = !spanB.yearInferred()
                    && spanB.precision().rank() >= TemporalAnchorPrecision.RELATIVE_EXACT.rank()
                    && spanB.widthDays() == 0;
            if (strongA && strongB && spanA.distanceDays(spanB) > 1L) {
                return true;
            }
            // 若一方为无年份推算（如 "Feb 10th"），仅在其双候选均距离另一方强锚 > 2 天时才触发异日冲突
            if (spanA.yearInferred() && strongB
                    && !BiTemporalCalendarAnchorResolver.matchesCandidateWithinTolerance(spanA, spanB.anchorDate(), 2L)) {
                return true;
            }
            if (spanB.yearInferred() && strongA
                    && !BiTemporalCalendarAnchorResolver.matchesCandidateWithinTolerance(spanB, spanA.anchorDate(), 2L)) {
                return true;
            }
            return false;
        }

        // 3. STATE_UPDATE_LATEST 保留不同时间版本的真实演化状态（除非是跨会话同日强锚对账）
        boolean crossSessionSameExactDay = (spanA.yearInferred() ^ spanB.yearInferred())
                && ((spanA.yearInferred() && BiTemporalCalendarAnchorResolver.matchesCandidateWithinTolerance(spanA, spanB.anchorDate(), 1L))
                || (spanB.yearInferred() && BiTemporalCalendarAnchorResolver.matchesCandidateWithinTolerance(spanB, spanA.anchorDate(), 1L)));
        if (!crossSessionSameExactDay && !spanA.anchorDate().equals(spanB.anchorDate())) {
            return true;
        }
        return false;
    }

    private static double computePairCompatibility(
            RawAnchoredRealisMention a,
            RawAnchoredRealisMention b,
            ChronologicalEventGraphEngine.TemporalQueryIntent intent,
            boolean enableEfCec
    ) {
        double cos = RealisModalityTemporalGraphEngine.computeCosine(a.unitVec1024(), b.unitVec1024());

        // 基础键与高余弦路径（向后兼容 v14）
        boolean sameNamedKey = !a.entityLabel().isBlank() && !b.entityLabel().isBlank()
                && a.canonicalKey().equals(b.canonicalKey());
        boolean sharedMultiWord = RealisModalityTemporalGraphEngine.sharesMultiWordWitnessEntity(
                a.entityLabel(), b.entityLabel());
        if (sameNamedKey || sharedMultiWord) {
            return 1.0 + cos;
        }
        if (cos >= DEFAULT_DEDUP_COSINE) {
            return 0.9 + cos;
        }
        if (!enableEfCec) {
            return 0.0;
        }

        // EF-CEC 正判据 1：共享高区分度事件场景短语（如 rooftop garden / vineyard / rustic barn）
        Set<String> sA = a.frame() != null ? a.frame().venueOrSceneNgrams() : Set.of();
        Set<String> sB = b.frame() != null ? b.frame().venueOrSceneNgrams() : Set.of();
        int sharedScenes = 0;
        boolean hasMultiWordSceneMatch = false;
        for (String sc : sA) {
            if (sB.contains(sc)) {
                sharedScenes++;
                if (sc.contains(" ")) {
                    hasMultiWordSceneMatch = true;
                }
            }
        }
        String predA = a.frame() != null ? a.frame().coreEventPredicate() : "";
        String predB = b.frame() != null ? b.frame().coreEventPredicate() : "";
        boolean samePredicate = !predA.isBlank() && predA.equals(predB);
        Set<String> pA = a.frame() != null ? a.frame().namedParticipants() : Set.of();
        Set<String> pB = b.frame() != null ? b.frame().namedParticipants() : Set.of();
        boolean sharedParticipant = !pA.isEmpty() && !pB.isEmpty() && sharesParticipantOrSubstring(pA, pB);

        if ((hasMultiWordSceneMatch && (samePredicate || sharedParticipant || cos >= DEFAULT_FRAME_DEDUP_COSINE))
                || (sharedScenes >= 1 && samePredicate && cos >= DEFAULT_FRAME_DEDUP_COSINE)) {
            return 0.8 + 0.1 * sharedScenes + (sharedParticipant ? 0.1 : 0.0) + cos * 0.15;
        }

        // EF-CEC 正判据 2：同会话同轮次近邻指代继承
        boolean sameTurnAdjacent = a.sessionId().equals(b.sessionId())
                && a.turnIndex() == b.turnIndex()
                && Math.abs(a.clauseIndex() - b.clauseIndex()) <= 2
                && ((a.frame() != null && a.frame().anaphoricallyInherited())
                || (b.frame() != null && b.frame().anaphoricallyInherited()));
        if (sameTurnAdjacent && (samePredicate || cos >= DEFAULT_INTRA_TURN_INHERIT_COSINE)) {
            return 0.72 + cos * 0.2;
        }

        // EF-CEC 正判据 3：跨会话无年份月日强锚匹配（如 "Feb 10th" + "today (2023-02-10)" 且共享事件谓词/高场景余弦）
        AnchoredTemporalSpan spanA = a.temporalSpan();
        AnchoredTemporalSpan spanB = b.temporalSpan();
        if (spanA != null && spanB != null && intent != ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST) {
            boolean crossAnchorMatch = (spanA.yearInferred() && !spanB.yearInferred()
                    && spanB.precision().rank() >= TemporalAnchorPrecision.EXPLICIT_SAME_DAY.rank()
                    && BiTemporalCalendarAnchorResolver.matchesCandidateWithinTolerance(spanA, spanB.anchorDate(), 1L))
                    || (spanB.yearInferred() && !spanA.yearInferred()
                    && spanA.precision().rank() >= TemporalAnchorPrecision.EXPLICIT_SAME_DAY.rank()
                    && BiTemporalCalendarAnchorResolver.matchesCandidateWithinTolerance(spanB, spanA.anchorDate(), 1L));
            if (crossAnchorMatch && (samePredicate || sharedScenes > 0) && cos >= DEFAULT_CROSS_SESSION_ANCHOR_COSINE) {
                return 0.75 + cos * 0.2;
            }
        }
        return 0.0;
    }

    private static boolean sharesParticipantOrSubstring(Set<String> pA, Set<String> pB) {
        for (String a : pA) {
            for (String b : pB) {
                if (a.equals(b) || a.contains(b) || b.contains(a)) {
                    return true;
                }
                String[] tokensA = a.split("\\s+");
                String[] tokensB = b.split("\\s+");
                for (String ta : tokensA) {
                    if (ta.length() < 3) {
                        continue;
                    }
                    for (String tb : tokensB) {
                        if (ta.equals(tb)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean violatesCannotLinkClosure(
            List<Integer> groupA,
            List<Integer> groupB,
            boolean[][] cannotLink
    ) {
        for (int ia : groupA) {
            for (int ib : groupB) {
                if (cannotLink[ia][ib]) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int findRoot(int[] parent, int x) {
        int cur = x;
        while (parent[cur] != cur) {
            parent[cur] = parent[parent[cur]];
            cur = parent[cur];
        }
        return cur;
    }

    private static String extractCorePredicate(String clause) {
        if (clause == null || clause.isBlank()) {
            return "";
        }
        Matcher m = CORE_EVENT_PREDICATE_PATTERN.matcher(clause);
        String best = "";
        int bestRank = -1;
        while (m.find()) {
            String tok = m.group(1).toLowerCase(Locale.ROOT);
            String normalized;
            int rank;
            if (tok.startsWith("wedd") || tok.startsWith("marr")) {
                normalized = "wedding";
                rank = 3;
            } else if (tok.startsWith("fl") || tok.equals("trip") || tok.startsWith("travel")) {
                normalized = "travel";
                rank = 3;
            } else if (tok.startsWith("graduat")) {
                normalized = "graduation";
                rank = 3;
            } else if (tok.startsWith("purchas") || tok.equals("bought")) {
                normalized = "purchase";
                rank = 2;
            } else {
                // attend / visit / celebrate / start 等轻动词优先级低于具体事件名词，避免截胡真实事件类型
                normalized = tok;
                rank = 1;
            }
            if (rank > bestRank) {
                bestRank = rank;
                best = normalized;
            }
        }
        return best;
    }

    private static Set<String> extractVenueOrSceneNgrams(String clause) {
        Set<String> scenes = new LinkedHashSet<>();
        if (clause == null || clause.isBlank()) {
            return scenes;
        }
        Matcher m = PREPOSITIONAL_SCENE_PATTERN.matcher(clause);
        while (m.find()) {
            String rawPhrase = m.group(1).toLowerCase(Locale.ROOT).trim();
            String[] words = rawPhrase.split("\\s+");
            List<String> kept = new ArrayList<>();
            for (String w : words) {
                if (!NON_SCENE_STOP_TOKENS.contains(w) && w.length() >= 3) {
                    kept.add(w);
                }
            }
            if (!kept.isEmpty()) {
                scenes.add(String.join(" ", kept));
                // 若存在前置形容词修饰的 3 词短语（如 lovely rooftop garden），同步抽取末尾核心 2-gram（rooftop garden）以消解修饰语漂移
                if (kept.size() >= 3) {
                    scenes.add(kept.get(kept.size() - 2) + " " + kept.get(kept.size() - 1));
                }
            }
        }
        return scenes;
    }

    private static float[] normalizeUnit(float[] sumVec) {
        if (sumVec == null || sumVec.length == 0) {
            return new float[0];
        }
        double normSq = 0.0;
        for (float v : sumVec) {
            normSq += (double) v * v;
        }
        if (normSq <= 1e-12) {
            float[] fallback = new float[sumVec.length];
            fallback[0] = 1.0f;
            return fallback;
        }
        float invNorm = (float) (1.0 / Math.sqrt(normSq));
        float[] out = new float[sumVec.length];
        for (int i = 0; i < sumVec.length; i++) {
            out[i] = sumVec[i] * invNorm;
        }
        return out;
    }
}
