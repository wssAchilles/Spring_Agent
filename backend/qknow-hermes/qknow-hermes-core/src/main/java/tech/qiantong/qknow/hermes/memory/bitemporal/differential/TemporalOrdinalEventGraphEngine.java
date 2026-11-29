package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHippocampalGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.OrdinalEventChainReceipt;
import tech.qiantong.qknow.hermes.memory.bitemporal.TemporalPartialOrderRelation;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.AnchoredTemporalSpan;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.TemporalAnchorPrecision;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer.ClusteringResult;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer.ConsolidatedEventCluster;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer.EventFrameSignature;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer.RawAnchoredRealisMention;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.RealisModalityTemporalGraphEngine.ClauseModalityDecision;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.RealisModalityTemporalGraphEngine.EventRealisModality;

import java.time.LocalDate;
import java.time.ZoneOffset;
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
import java.util.regex.Pattern;

/**
 * H-NSCDS v15 (Phase 20, TO-CEG) 统一双时态事件时序-序数因果演化图编排引擎（定理 20.1–20.3）。
 * <p>
 * 统合三大正交无训练神经符号机制并挂载至双时态海马体记忆超图 {@link BiTemporalHippocampalGraphEngine}：
 * <ol>
 *     <li><b>BTR-EA</b>（{@link BiTemporalCalendarAnchorResolver}）：发生-发言双时态解耦与 5 级精度格强锚坍缩；</li>
 *     <li><b>EF-CEC</b>（{@link EventFrameCorefClusterer}）：轮次内指代继承与传递闭包反合并约束 $\mathbb{S}^{1023}$ 商图聚类；</li>
 *     <li><b>TO-PCM</b>：基于双时态字典序势函数 $\Phi(u) = (\hat{\tau}(u), t_{\text{say}}^{\text{first}}(u))$ 诱导
 *         严格无环 {@code PRECEDES / CONCURRENT_WITH / SUPERSEDES} 偏序边与首末演化链，并以单一紧凑 XML 块替换重叠时间账本。</li>
 * </ol>
 * </p>
 */
public class TemporalOrdinalEventGraphEngine {

    private static final Pattern SENTENCE_SPLIT_PATTERN = Pattern.compile("(?<=[.!?])\\s+|\\r?\\n");

    /**
     * 规范序数事件节点。
     */
    public record TemporalOrdinalEventNode(
            String eventId,
            String canonicalKey,
            String entityLabel,
            AnchoredTemporalSpan collapsedSpan,
            String resolvedIsoDate,
            String earliestSessionId,
            String earliestSessionIsoDate,
            int earliestTurnIndex,
            List<String> provenanceSessionIds,
            long exactDaysFromRef,
            String verbatimClauseSpan,
            boolean supersededByLaterEvent,
            int mergedMentionCount,
            double questionScopeCosine,
            int lexicalHits,
            boolean temporalAnchorCollapsed
    ) {
        public TemporalOrdinalEventNode {
            eventId = eventId != null ? eventId : "";
            canonicalKey = canonicalKey != null ? canonicalKey : "";
            entityLabel = entityLabel != null ? entityLabel : "";
            resolvedIsoDate = resolvedIsoDate != null ? resolvedIsoDate : "";
            earliestSessionId = earliestSessionId != null ? earliestSessionId : "";
            earliestSessionIsoDate = earliestSessionIsoDate != null ? earliestSessionIsoDate : "";
            provenanceSessionIds = List.copyOf(Objects.requireNonNullElse(provenanceSessionIds, List.of()));
            verbatimClauseSpan = verbatimClauseSpan != null ? verbatimClauseSpan : "";
        }
    }

    /**
     * Phase 20 完整编排凭单（可直接投影为后置枚举见证审计视图）。
     */
    public record TemporalOrdinalGraphReceipt(
            String requestId,
            ChronologicalEventGraphEngine.TemporalQueryIntent intent,
            List<TemporalOrdinalEventNode> orderedEvents,
            OrdinalEventChainReceipt ordinalChainReceipt,
            int rawEventsExtracted,
            int irrealisFilteredCount,
            int interrogativeFilteredCount,
            int strongAnchorsCollapsed,
            int duplicatesMerged,
            int antiOvermergeBlocks,
            int supersededStateCount,
            boolean latestRealisPreserved,
            List<String> distinctNamedWitnesses,
            String renderedUnifiedGraphBlock,
            long builtAtMs
    ) {
        public TemporalOrdinalGraphReceipt {
            requestId = requestId != null ? requestId : "";
            intent = Objects.requireNonNullElse(intent, ChronologicalEventGraphEngine.TemporalQueryIntent.GENERAL_EPISODIC);
            orderedEvents = List.copyOf(Objects.requireNonNullElse(orderedEvents, List.of()));
            distinctNamedWitnesses = List.copyOf(Objects.requireNonNullElse(distinctNamedWitnesses, List.of()));
            renderedUnifiedGraphBlock = renderedUnifiedGraphBlock != null ? renderedUnifiedGraphBlock : "";
        }

        /**
         * 转换为完整携带排序事件节点的 {@link ChronologicalEventGraphEngine.ChronologicalEventGraphReceipt}，
         * 供后置见证完整性审计器消费（彻底消除此前传入空 {@code List.of()} 的断层）。
         */
        public ChronologicalEventGraphEngine.ChronologicalEventGraphReceipt toChronologicalReceiptForWitnessAudit() {
            List<ChronologicalEventGraphEngine.CanonicalEventNode> nodes = new ArrayList<>(orderedEvents.size());
            for (TemporalOrdinalEventNode n : orderedEvents) {
                nodes.add(new ChronologicalEventGraphEngine.CanonicalEventNode(
                        n.eventId(),
                        n.canonicalKey(),
                        n.entityLabel(),
                        n.resolvedIsoDate(),
                        n.earliestSessionId(),
                        n.earliestSessionIsoDate(),
                        n.earliestTurnIndex(),
                        n.exactDaysFromRef(),
                        n.verbatimClauseSpan(),
                        n.supersededByLaterEvent(),
                        n.mergedMentionCount(),
                        n.questionScopeCosine()
                ));
            }
            return new ChronologicalEventGraphEngine.ChronologicalEventGraphReceipt(
                    requestId,
                    intent,
                    nodes,
                    rawEventsExtracted,
                    duplicatesMerged,
                    supersededStateCount,
                    distinctNamedWitnesses,
                    renderedUnifiedGraphBlock,
                    builtAtMs
            );
        }
    }

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final AtomicLong totalGraphsBuilt = new AtomicLong(0L);
    private final AtomicLong totalStrongAnchorsCollapsed = new AtomicLong(0L);
    private final AtomicLong totalAntiOvermergeBlocks = new AtomicLong(0L);
    private final AtomicLong totalOrdinalEdgesMaterialized = new AtomicLong(0L);

    public TemporalOrdinalEventGraphEngine() {
        this(null);
    }

    public TemporalOrdinalEventGraphEngine(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    public TemporalOrdinalGraphReceipt buildTemporalOrdinalGraph(
            String requestId,
            String question,
            float[] queryUnit1024,
            List<ProvenanceAnnotatedSession> sessions,
            LocalDate refDate,
            BiTemporalHippocampalGraphEngine hippocampalGraph,
            boolean enableBtrEa,
            boolean enableEfCec,
            boolean enableToPcm,
            int maxEvents
    ) {
        totalGraphsBuilt.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-toceg";
        String safeQ = question != null ? question.trim() : "";
        ChronologicalEventGraphEngine.TemporalQueryIntent intent =
                RealisModalityTemporalGraphEngine.classifyTemporalIntent(safeQ);
        if (sessions == null || sessions.isEmpty() || safeQ.isBlank()) {
            return new TemporalOrdinalGraphReceipt(
                    safeReq, intent, List.of(),
                    new OrdinalEventChainReceipt(safeReq, List.of(), "", "", List.of(), List.of(), true),
                    0, 0, 0, 0, 0, 0, 0, false, List.of(), "", System.currentTimeMillis()
            );
        }

        LocalDate safeRef = refDate != null ? refDate : LocalDate.now();
        String lowerQ = safeQ.toLowerCase(Locale.ROOT);
        boolean pastMonthWindowQuery = lowerQ.contains("past month")
                || lowerQ.contains("within a month")
                || lowerQ.contains("last 30 days");
        int cap = maxEvents > 0 ? maxEvents : RealisModalityTemporalGraphEngine.DEFAULT_MAX_GRAPH_EVENTS;
        float[] qVec = (queryUnit1024 != null && queryUnit1024.length > 0) ? queryUnit1024 : embedUnit(safeQ);
        Set<String> qTerms = RealisModalityTemporalGraphEngine.extractDistinctiveTerms(safeQ);

        List<RawAnchoredRealisMention> rawMentions = new ArrayList<>();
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

                // 轮次内相邻句指代上下文（距离 <= 2 句）
                String prevEntity = "";
                EventFrameSignature prevFrame = null;
                float[] prevVec = null;
                int prevRealisIdx = -99;

                for (int cIdx = 0; cIdx < clauses.length; cIdx++) {
                    String trimmed = clauses[cIdx] == null ? "" : clauses[cIdx].trim();
                    if (trimmed.length() < 12) {
                        continue;
                    }
                    ClauseModalityDecision modDecision =
                            RealisModalityTemporalGraphEngine.classifyClauseRealisModality(trimmed);
                    if (modDecision.modality() == EventRealisModality.INTERROGATIVE_NON_EVENT) {
                        interrogativeCount++;
                        continue;
                    }
                    if (modDecision.modality() == EventRealisModality.IRREALIS_INTENT_PLAN) {
                        irrealisCount++;
                        continue;
                    }

                    String fullClause = modDecision.effectiveRealisClause();
                    float[] clauseVec = embedUnit(fullClause);
                    double cos = RealisModalityTemporalGraphEngine.computeCosine(qVec, clauseVec);
                    int lexHits = RealisModalityTemporalGraphEngine.countLexicalHits(qTerms, fullClause);

                    boolean adjacentContext = (cIdx - prevRealisIdx <= 2) && prevFrame != null;
                    EventFrameSignature frame = enableEfCec
                            ? EventFrameCorefClusterer.extractEventFrame(
                            fullClause,
                            adjacentContext ? prevEntity : "",
                            adjacentContext ? prevFrame : null,
                            clauseVec,
                            adjacentContext ? prevVec : null)
                            : new EventFrameSignature(Set.of(), "", Set.of(), false);

                    String entityLabel = RealisModalityTemporalGraphEngine.extractPrimaryEntityLabel(fullClause);
                    if (entityLabel.isBlank() && adjacentContext && frame.anaphoricallyInherited() && !prevEntity.isBlank()) {
                        // 匿名回指且通过 EF-CEC 同轮次继承门控时暂存弱提示仅用于渲染窗口定位，不强制伪造 namedParticipants
                        prevRealisIdx = cIdx;
                    } else {
                        prevEntity = entityLabel;
                        prevFrame = frame;
                        prevVec = clauseVec;
                        prevRealisIdx = cIdx;
                    }

                    if (lexHits == 0 && cos < RealisModalityTemporalGraphEngine.DEFAULT_SCOPE_COSINE_THRESHOLD) {
                        continue;
                    }

                    AnchoredTemporalSpan span = enableBtrEa
                            ? BiTemporalCalendarAnchorResolver.resolveClauseAnchors(fullClause, sessionDate, safeRef, false)
                            : new AnchoredTemporalSpan(
                            sessionDate, sessionDate, sessionDate,
                            TemporalAnchorPrecision.SESSION_FALLBACK,
                            false, null, null,
                            sessionDate.getMonthValue(), sessionDate.getDayOfMonth(), ""
                    );

                    // 在 past month / within a month 相对窗口问句中，避免将口语 "last month" 硬判为上月 1 日导致错杀 30 天内有效消费/订单
                    long sessionDaysFromRef = ChronoUnit.DAYS.between(sessionDate, safeRef);
                    if (pastMonthWindowQuery
                            && span.precision() == TemporalAnchorPrecision.COARSE_WEEKEND_OR_MONTH
                            && span.rawExpression().toLowerCase(Locale.ROOT).contains("last month")
                            && sessionDaysFromRef >= 0 && sessionDaysFromRef <= 30) {
                        span = new AnchoredTemporalSpan(
                                sessionDate, sessionDate, sessionDate,
                                TemporalAnchorPrecision.SESSION_FALLBACK,
                                false, null, null,
                                sessionDate.getMonthValue(), sessionDate.getDayOfMonth(),
                                "last month (within30d_candidate)"
                        );
                    }

                    String canonKey = RealisModalityTemporalGraphEngine.canonicalizeKey(
                            entityLabel.isBlank() ? fullClause : entityLabel);
                    String centeredSpan = RealisModalityTemporalGraphEngine.centerWindowAroundEvidence(
                            fullClause, entityLabel, qTerms, RealisModalityTemporalGraphEngine.DEFAULT_RENDER_WINDOW_CHARS);

                    seq++;
                    rawMentions.add(new RawAnchoredRealisMention(
                            "tov_" + seq,
                            session.sessionId(),
                            sessionDate,
                            tIdx,
                            cIdx,
                            fullClause,
                            centeredSpan,
                            entityLabel,
                            canonKey,
                            span,
                            frame,
                            clauseVec,
                            cos,
                            lexHits
                    ));
                }
            }
        }

        if (rawMentions.isEmpty()) {
            return new TemporalOrdinalGraphReceipt(
                    safeReq, intent, List.of(),
                    new OrdinalEventChainReceipt(safeReq, List.of(), "", "", List.of(), List.of(), true),
                    0, irrealisCount, interrogativeCount, 0, 0, 0, 0, false, List.of(), "",
                    System.currentTimeMillis()
            );
        }

        // M2 (EF-CEC): 传递闭包约束商图聚类 + BTR-EA 强锚坍缩
        ClusteringResult clusterOut = EventFrameCorefClusterer.clusterIntoEquivalenceClasses(
                rawMentions, intent, enableEfCec
        );
        totalStrongAnchorsCollapsed.addAndGet(clusterOut.strongAnchorCollapseCount());
        totalAntiOvermergeBlocks.addAndGet(clusterOut.antiOvermergeBlocks());

        // 按双时态字典序势函数 Phi(u) = (anchorDate, earliestSessionDate, earliestTurnIndex) 严格排序
        List<ConsolidatedEventCluster> sortedClusters = new ArrayList<>(clusterOut.clusters());
        sortedClusters.sort(phiComparator());

        // 意图感知有界截取（保护 STATE_UPDATE_LATEST 尾部最新实然状态节点）
        List<ConsolidatedEventCluster> bounded;
        boolean latestPreserved;
        if (sortedClusters.size() <= cap) {
            bounded = sortedClusters;
            latestPreserved = !bounded.isEmpty();
        } else {
            bounded = selectBoundedPreservingLatest(sortedClusters, intent, cap);
            latestPreserved = !bounded.isEmpty();
        }

        // M3 (TO-PCM): 基于势函数诱导无环偏序边并挂载至双时态海马体图谱
        List<TemporalOrdinalEventNode> eventNodes = new ArrayList<>(bounded.size());
        Map<String, LocalDate> anchorDateByNodeId = new LinkedHashMap<>();
        for (ConsolidatedEventCluster c : bounded) {
            LocalDate anchor = c.collapsedSpan().anchorDate();
            long daysFromRef = ChronoUnit.DAYS.between(anchor, safeRef);
            eventNodes.add(new TemporalOrdinalEventNode(
                    c.eventId(),
                    c.canonicalKey(),
                    c.primaryEntityLabel(),
                    c.collapsedSpan(),
                    anchor.toString(),
                    c.earliestSessionId(),
                    c.earliestSessionDate().toString(),
                    c.earliestTurnIndex(),
                    c.provenanceSessionIds(),
                    daysFromRef,
                    c.bestVerbatimSpan(),
                    false,
                    c.mentionCount(),
                    c.maxQuestionCosine(),
                    c.maxLexicalHits(),
                    c.temporalAnchorCollapsed()
            ));
            anchorDateByNodeId.put(c.eventId(), anchor);
        }

        BiTemporalHippocampalGraphEngine targetHippo = hippocampalGraph != null
                ? hippocampalGraph
                : new BiTemporalHippocampalGraphEngine();
        long txNowMs = safeRef.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 86_399_000L;
        int supersededCount = 0;

        if (enableToPcm && !eventNodes.isEmpty()) {
            // 对同主题/实体在 STATE_UPDATE_LATEST 下标记覆写（严格沿 Phi 递增方向，绝不倒挂造环）
            if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST && eventNodes.size() >= 2) {
                TemporalOrdinalEventNode latestNode = eventNodes.get(eventNodes.size() - 1);
                float[] latestVec = bounded.get(eventNodes.size() - 1).unitCentroid1024();
                for (int i = 0; i < eventNodes.size() - 1; i++) {
                    TemporalOrdinalEventNode oldNode = eventNodes.get(i);
                    float[] oldVec = bounded.get(i).unitCentroid1024();
                    boolean sameTopic = oldNode.lexicalHits() > 0
                            || (!oldNode.canonicalKey().isBlank() && oldNode.canonicalKey().equals(latestNode.canonicalKey()))
                            || RealisModalityTemporalGraphEngine.computeCosine(latestVec, oldVec)
                            >= RealisModalityTemporalGraphEngine.DEFAULT_SUPERSEDES_TOPIC_COSINE;
                    if (sameTopic) {
                        eventNodes.set(i, new TemporalOrdinalEventNode(
                                oldNode.eventId(), oldNode.canonicalKey(), oldNode.entityLabel(),
                                oldNode.collapsedSpan(), oldNode.resolvedIsoDate(),
                                oldNode.earliestSessionId(), oldNode.earliestSessionIsoDate(), oldNode.earliestTurnIndex(),
                                oldNode.provenanceSessionIds(), oldNode.exactDaysFromRef(),
                                oldNode.verbatimClauseSpan(), true, oldNode.mergedMentionCount(),
                                oldNode.questionScopeCosine(), oldNode.lexicalHits(), oldNode.temporalAnchorCollapsed()
                        ));
                        supersededCount++;
                        targetHippo.ingestOrdinalPartialOrderEdge(
                                safeReq,
                                oldNode.eventId(),
                                latestNode.eventId(),
                                TemporalPartialOrderRelation.SUPERSEDES,
                                latestVec.length == 1024 ? latestVec : embedUnit(latestNode.verbatimClauseSpan()),
                                latestNode.collapsedSpan().anchorDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                                txNowMs,
                                latestNode.earliestSessionId(),
                                oldNode.eventId(),
                                ChronoUnit.DAYS.between(oldNode.collapsedSpan().anchorDate(), latestNode.collapsedSpan().anchorDate())
                        );
                    }
                }
            }

            // 沿势函数 Phi 严格层次构造 PRECEDES / CONCURRENT_WITH 边（O(k^2) 检查区间相交，保证 Hasse 极小无环传输）
            for (int i = 0; i < eventNodes.size(); i++) {
                TemporalOrdinalEventNode u = eventNodes.get(i);
                AnchoredTemporalSpan uSpan = u.collapsedSpan();
                LocalDate minSuccStart = null;

                for (int j = i + 1; j < eventNodes.size(); j++) {
                    TemporalOrdinalEventNode v = eventNodes.get(j);
                    AnchoredTemporalSpan vSpan = v.collapsedSpan();
                    float[] edgeVec = bounded.get(j).unitCentroid1024();
                    if (edgeVec.length != 1024) {
                        edgeVec = embedUnit(v.verbatimClauseSpan());
                    }
                    long validMs = vSpan.anchorDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();

                    if (uSpan.overlaps(vSpan)) {
                        targetHippo.ingestOrdinalPartialOrderEdge(
                                safeReq, u.eventId(), v.eventId(),
                                TemporalPartialOrderRelation.CONCURRENT_WITH,
                                edgeVec, validMs, txNowMs, u.earliestSessionId(), null, 0L
                        );
                    } else if (uSpan.rangeEnd().isBefore(vSpan.rangeStart())) {
                        // 仅保留直接前驱（Hasse 骨架）：若存在更早后继且完全早于当前 v，则跳过传递冗余边
                        if (minSuccStart == null || !vSpan.rangeStart().isAfter(minSuccStart)) {
                            long exactDelta = ChronoUnit.DAYS.between(uSpan.anchorDate(), vSpan.anchorDate());
                            targetHippo.ingestOrdinalPartialOrderEdge(
                                    safeReq, u.eventId(), v.eventId(),
                                    TemporalPartialOrderRelation.PRECEDES,
                                    edgeVec, validMs, txNowMs, v.earliestSessionId(), null, exactDelta
                            );
                            if (minSuccStart == null || vSpan.rangeEnd().isBefore(minSuccStart)) {
                                minSuccStart = vSpan.rangeEnd();
                            }
                        }
                    }
                }
            }
        }

        List<String> candidateNodeIds = eventNodes.stream().map(TemporalOrdinalEventNode::eventId).toList();
        OrdinalEventChainReceipt chainReceipt = targetHippo.materializeOrdinalEventChain(
                safeReq, candidateNodeIds, anchorDateByNodeId, txNowMs, txNowMs
        );
        totalOrdinalEdgesMaterialized.addAndGet(chainReceipt.partialOrderEdges().size());

        Set<String> witnesses = new LinkedHashSet<>();
        for (TemporalOrdinalEventNode node : eventNodes) {
            if (!node.entityLabel().isBlank()) {
                witnesses.add(node.entityLabel());
            }
        }

        String rendered = renderUnifiedOrdinalGraphBlock(
                intent,
                eventNodes,
                chainReceipt,
                irrealisCount,
                interrogativeCount,
                clusterOut.strongAnchorCollapseCount(),
                clusterOut.duplicatesMerged(),
                clusterOut.antiOvermergeBlocks(),
                supersededCount
        );

        return new TemporalOrdinalGraphReceipt(
                safeReq,
                intent,
                eventNodes,
                chainReceipt,
                rawMentions.size(),
                irrealisCount,
                interrogativeCount,
                clusterOut.strongAnchorCollapseCount(),
                clusterOut.duplicatesMerged(),
                clusterOut.antiOvermergeBlocks(),
                supersededCount,
                latestPreserved,
                new ArrayList<>(witnesses),
                rendered,
                System.currentTimeMillis()
        );
    }

    private static Comparator<ConsolidatedEventCluster> phiComparator() {
        return Comparator
                .comparing((ConsolidatedEventCluster c) -> c.collapsedSpan().anchorDate())
                .thenComparing(ConsolidatedEventCluster::earliestSessionDate)
                .thenComparingInt(ConsolidatedEventCluster::earliestTurnIndex)
                .thenComparing(ConsolidatedEventCluster::eventId);
    }

    private static List<ConsolidatedEventCluster> selectBoundedPreservingLatest(
            List<ConsolidatedEventCluster> sortedAsc,
            ChronologicalEventGraphEngine.TemporalQueryIntent intent,
            int cap
    ) {
        Set<ConsolidatedEventCluster> selected = new LinkedHashSet<>();
        List<ConsolidatedEventCluster> pool = new ArrayList<>(sortedAsc);
        if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST && !pool.isEmpty()) {
            ConsolidatedEventCluster tailBest = pool.get(pool.size() - 1);
            for (int i = pool.size() - 1; i >= Math.max(0, pool.size() - 3); i--) {
                if (pool.get(i).maxLexicalHits() > tailBest.maxLexicalHits()) {
                    tailBest = pool.get(i);
                }
            }
            selected.add(tailBest);
            pool.remove(tailBest);
        }
        pool.sort(Comparator.comparingDouble((ConsolidatedEventCluster c) ->
                (c.maxLexicalHits() > 0 ? 2.0 : 0.0)
                        + c.maxQuestionCosine()
                        + (c.primaryEntityLabel().isBlank() ? 0.0 : 0.35)).reversed());
        for (ConsolidatedEventCluster c : pool) {
            if (selected.size() >= cap) {
                break;
            }
            selected.add(c);
        }
        List<ConsolidatedEventCluster> reordered = new ArrayList<>(selected);
        reordered.sort(phiComparator());
        return reordered;
    }

    private static String renderUnifiedOrdinalGraphBlock(
            ChronologicalEventGraphEngine.TemporalQueryIntent intent,
            List<TemporalOrdinalEventNode> nodes,
            OrdinalEventChainReceipt chain,
            int irrealisFiltered,
            int interrogativesFiltered,
            int collapsedAnchors,
            int dupMerged,
            int antiOvermergeBlocks,
            int supersededCount
    ) {
        StringBuilder sb = new StringBuilder("<temporal_ordinal_event_graph modality=\"REALIS_ONLY\" intent=\"")
                .append(intent.name())
                .append("\" unique_events=\"").append(nodes.size())
                .append("\" acyclic=\"").append(chain != null && chain.acyclicVerified())
                .append("\" collapsed_anchors=\"").append(collapsedAnchors)
                .append("\" coref_merged=\"").append(dupMerged)
                .append("\" anti_overmerge_blocks=\"").append(antiOvermergeBlocks)
                .append("\" irrealis_filtered=\"").append(irrealisFiltered)
                .append("\" interrogatives_filtered=\"").append(interrogativesFiltered)
                .append("\" superseded_states=\"").append(supersededCount)
                .append("\">\n");

        Map<String, Integer> rankByNodeId = new LinkedHashMap<>();
        for (int i = 0; i < nodes.size(); i++) {
            rankByNodeId.put(nodes.get(i).eventId(), i + 1);
        }
        String earliestId = chain != null ? chain.earliestNodeId() : "";
        String latestAuthId = chain != null ? chain.latestAuthoritativeNodeId() : "";

        for (int i = 0; i < nodes.size(); i++) {
            TemporalOrdinalEventNode n = nodes.get(i);
            long dRef = n.exactDaysFromRef();
            TemporalAnchorPrecision prec = n.collapsedSpan().precision();
            boolean showResolvedAudit = prec == TemporalAnchorPrecision.EXPLICIT_YMD
                    || prec == TemporalAnchorPrecision.EXPLICIT_SAME_DAY
                    || prec == TemporalAnchorPrecision.EXPLICIT_MD_INFERRED
                    || prec == TemporalAnchorPrecision.RELATIVE_EXACT
                    || !n.resolvedIsoDate().equals(n.earliestSessionIsoDate());
            sb.append("#").append(i + 1)
                    .append(" [OccurredOn=").append(n.resolvedIsoDate())
                    .append(" (").append(prec.name());
            if (showResolvedAudit) {
                sb.append("; ResolvedFromSession=").append(n.earliestSessionIsoDate())
                        .append("; ").append(DeAliasedTemporalAnchorResolver.IDEMPOTENCY_GUARD_TOKEN);
            }
            sb.append(") | DeltaFromRef=").append(dRef).append("d")
                    .append(" | within7d=").append(dRef >= 0 && dRef <= 7)
                    .append(" | within30d=").append(dRef >= 0 && dRef <= 30)
                    .append(" | sessions=").append(String.join(",", n.provenanceSessionIds()))
                    .append("]");
            if (n.collapsedSpan().rawExpression().contains("within30d_candidate")) {
                sb.append(" [PAST_MONTH_30D_CANDIDATE]");
            }
            if (n.eventId().equals(earliestId)) {
                sb.append(" [Earliest]");
            }
            if (n.supersededByLaterEvent()) {
                sb.append(" [SUPERSEDED]");
            } else if (n.eventId().equals(latestAuthId)
                    && intent == ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST) {
                sb.append(" [LatestAuthoritative]");
            }
            if (n.mergedMentionCount() > 1) {
                sb.append(" [MERGED_MENTIONS=").append(n.mergedMentionCount()).append("]");
            }
            if (n.temporalAnchorCollapsed()) {
                sb.append(" [ANCHOR_COLLAPSED]");
            }
            if (!n.entityLabel().isBlank()) {
                sb.append(" <entity=").append(n.entityLabel()).append(">");
            }
            sb.append(" ").append(n.verbatimClauseSpan()).append('\n');
        }

        if (chain != null && !chain.partialOrderEdges().isEmpty()) {
            sb.append("[OrdinalEdges] ");
            List<String> renderedEdges = new ArrayList<>();
            for (OrdinalEventChainReceipt.OrdinalPartialOrderEdge edge : chain.partialOrderEdges()) {
                Integer rFrom = rankByNodeId.get(edge.fromNodeId());
                Integer rTo = rankByNodeId.get(edge.toNodeId());
                if (rFrom == null || rTo == null) {
                    continue;
                }
                if (edge.relation() == TemporalPartialOrderRelation.PRECEDES) {
                    String deltaStr = edge.exactDayDelta() != null ? ("(+" + edge.exactDayDelta() + "d)") : "";
                    renderedEdges.add("#" + rFrom + " --PRECEDES" + deltaStr + "--> #" + rTo);
                } else if (edge.relation() == TemporalPartialOrderRelation.CONCURRENT_WITH) {
                    renderedEdges.add("#" + rFrom + " ==CONCURRENT== #" + rTo);
                } else {
                    renderedEdges.add("#" + rFrom + " --SUPERSEDES--> #" + rTo);
                }
            }
            sb.append(String.join(" ; ", renderedEdges)).append('\n');
        }

        if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.ENUMERATION_WITH_WITNESSES) {
            sb.append("[TO-CEG Compact Witness Format] Keep Final Answer concise without parenthetical commentary: ")
                    .append("e.g., `3 (<Entity1>, <Entity2>, <Entity3>)`.\n");
        } else if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.CHRONOLOGICAL_ORDERING) {
            sb.append("[TO-CEG Strict Ordinal Order] Realis events are ordered by OccurredOn date; preserve ALL distinct events in exact #1 -> #N order. ")
                    .append("All OccurredOn dates above have already resolved relative phrases (e.g., \"yesterday\", \"two weeks ago\") from their session date — NEVER subtract relative phrases a second time.\n");
        } else if (intent == ChronologicalEventGraphEngine.TemporalQueryIntent.DURATION_ARITHMETIC) {
            sb.append("[TO-CEG Deterministic Span] Prefer precomputed exact PRECEDES(+Nd) and DeltaFromRef day counts above. NEVER subtract resolved relative phrases twice.\n");
        }
        sb.append("</temporal_ordinal_event_graph>");
        return sb.toString();
    }

    private float[] embedUnit(String text) {
        String clamped = text.length() > 512 ? text.substring(0, 512) : text;
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(clamped);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clamped, 1024);
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalGraphsBuilt", totalGraphsBuilt.get());
        stats.put("totalStrongAnchorsCollapsed", totalStrongAnchorsCollapsed.get());
        stats.put("totalAntiOvermergeBlocks", totalAntiOvermergeBlocks.get());
        stats.put("totalOrdinalEdgesMaterialized", totalOrdinalEdgesMaterialized.get());
        return Collections.unmodifiableMap(stats);
    }
}
