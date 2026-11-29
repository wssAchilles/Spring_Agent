package tech.qiantong.qknow.hermes.memory.multihop;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.flow.stategraph.engine.BridgeContractGate;
import tech.qiantong.qknow.hermes.flow.stategraph.engine.ScopedNodeContextView;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHippocampalGraphEngine;
import tech.qiantong.qknow.hermes.memory.hybrid.Bm25HypersphericalHybridIndex;
import tech.qiantong.qknow.hermes.memory.hybrid.HybridScoredChunk;
import tech.qiantong.qknow.hermes.memory.hybrid.QueryFocusedMultiWindowExtractor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
 * H-PMSE 超球面分通道自适应个性化 PageRank 与残差波前多跳子图预扩展引擎（Phase 13.1，定理 13.1）。
 * <p>
 * 针对长尾多跳样本串行检索膨胀墙，并显式修复开源 HippoRAG 两项代码级缺陷：
 * <ol>
 *     <li>对结构边通道 {@code P_struct,q} 与超球面同义词边通道 {@code P_syn,q} 独立行归一化后按
 *         {@code P_q = (1 - mu) P_struct,q + mu P_syn,q} 混合，消除共现整数权重与余弦权重的量纲混杂；</li>
 *     <li>对实体 IDF 种子分布 {@code r_ent} 与段落先验分布 {@code r_doc} 独立 L1 归一化并做双通道凸组合；</li>
 *     <li>在 {@code S^1023} 上施以查询自适应热核加权与条件残差正交投影
 *         {@code q^(h+1) = Norm(q^(h) - gamma * max(0, <q^(h), e_h>) e_h + eta * b_h)}，
 *         联合 {@link BridgeContractGate} 有界分叉（{@code B <= 2}）一次性物化多跳局部波前束，
 *         同时兼容 LongMemEval {@code datedEpisodicMode} 按时间戳升序展开。</li>
 * </ol>
 * </p>
 */
public class HypersphericalMultiHopPprWavefrontEngine {

    public static final int DEFAULT_MAX_HOPS = 4;
    public static final int DEFAULT_MAX_BEAM_WIDTH = 2;
    public static final double DEFAULT_PPR_ALPHA = 0.50;
    public static final int DEFAULT_MAX_PPR_ITERATIONS = 12;
    public static final double DEFAULT_PPR_TOLERANCE = 1e-4;
    public static final double DEFAULT_SYNONYMY_CHANNEL_MU = 0.25;
    public static final double DEFAULT_DOC_RESET_BETA = 0.15;
    public static final double DEFAULT_HEAT_TAU = 0.42;
    public static final double DEFAULT_ORTHOGONAL_GAMMA = 0.45;
    public static final double DEFAULT_BRIDGE_ETA = 0.55;
    public static final double DEFAULT_SYNONYMY_COSINE_MIN = 0.78;
    private static final int VECTOR_DIM = 1024;

    private static final Pattern PROPER_ENTITY_PATTERN = Pattern.compile(
            "\\b[A-Z][a-zA-Z0-9'&-]{2,}(?:\\s+(?:of|the|and|for|in|de|la|du|&)?\\s*[A-Z][a-zA-Z0-9'&-]{1,}){0,4}\\b"
    );
    private static final Pattern MULTI_HOP_CONNECTOR_PATTERN = Pattern.compile(
            "(?:,\\s*which\\b|\\bwhich\\b|\\bwhere\\b|\\bthat\\b|\\bwhose\\b|\\bof the\\b|\\bin the country\\b|\\bwhen\\b)",
            Pattern.CASE_INSENSITIVE
    );

    /**
     * 只读输入文档/会话单元（零外部持久化强耦合）。
     */
    public record WavefrontPassageDoc(
            String title,
            String content,
            String timestampStr
    ) {
        public WavefrontPassageDoc {
            title = title != null ? title : "";
            content = content != null ? content : "";
            timestampStr = timestampStr != null ? timestampStr : "";
        }
    }

    private final BridgeContractGate bridgeContractGate;
    private final UnitSphereEmbeddingResolver embeddingResolver;

    private final AtomicLong totalExpansions = new AtomicLong(0L);
    private final AtomicLong totalPprIterations = new AtomicLong(0L);
    private final AtomicLong totalPassagesExpanded = new AtomicLong(0L);
    private final AtomicLong totalSpeculativeForks = new AtomicLong(0L);
    private final AtomicLong datedModeExpansions = new AtomicLong(0L);
    private final AtomicLong zone0Violations = new AtomicLong(0L);

    public HypersphericalMultiHopPprWavefrontEngine() {
        this(new BridgeContractGate(), null);
    }

    public HypersphericalMultiHopPprWavefrontEngine(
            BridgeContractGate bridgeContractGate,
            UnitSphereEmbeddingResolver embeddingResolver
    ) {
        this.bridgeContractGate = bridgeContractGate != null ? bridgeContractGate : new BridgeContractGate();
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * 在千问 {@code S^1023} 单位超球面上计算下一跳条件残差正交查询向量（定理 13.1）：
     * {@code q^(h+1) = Norm(q^(h) - gamma * max(0, <q^(h), e_h>) * e_h + eta * b_h)}。
     */
    public static float[] computeResidualSphericalQuery(
            float[] prevQueryUnit1024,
            float[] hopPassageUnit1024,
            float[] bridgeEntityUnit1024,
            double gamma,
            double eta
    ) {
        int dim = VECTOR_DIM;
        float[] q = normalizeOrFallback(prevQueryUnit1024, dim);
        float[] e = (hopPassageUnit1024 != null && hopPassageUnit1024.length == dim)
                ? normalizeOrFallback(hopPassageUnit1024, dim) : null;
        float[] b = (bridgeEntityUnit1024 != null && bridgeEntityUnit1024.length == dim)
                ? normalizeOrFallback(bridgeEntityUnit1024, dim) : null;

        double align = e != null ? Math.max(0.0, dot(q, e)) : 0.0;
        double safeGamma = Double.isNaN(gamma) ? DEFAULT_ORTHOGONAL_GAMMA : Math.max(0.0, Math.min(1.0, gamma));
        double safeEta = Double.isNaN(eta) ? DEFAULT_BRIDGE_ETA : Math.max(0.0, Math.min(1.5, eta));

        double[] combined = new double[dim];
        double normSq = 0.0;
        for (int i = 0; i < dim; i++) {
            double v = q[i]
                    - (e != null ? safeGamma * align * e[i] : 0.0)
                    + (b != null ? safeEta * b[i] : 0.0);
            combined[i] = v;
            normSq += v * v;
        }
        if (normSq <= 1e-12) {
            return q;
        }
        double inv = 1.0 / Math.sqrt(normSq);
        float[] out = new float[dim];
        for (int i = 0; i < dim; i++) {
            out[i] = (float) (combined[i] * inv);
        }
        return out;
    }

    /**
     * 在 Turn-0 零 LLM 调用一次性物化多跳局部证据波前束。
     */
    public MultiHopWavefrontBundle expandWavefront(
            String requestId,
            String question,
            float[] queryUnit1024,
            List<WavefrontPassageDoc> corpusDocs,
            Bm25HypersphericalHybridIndex hybridIndex,
            BiTemporalHippocampalGraphEngine hippoEngine,
            String zone0SystemPrompt,
            long refNowMs,
            int maxHops,
            int maxTotalBudgetChars,
            boolean datedEpisodicMode
    ) {
        return expandWavefront(
                requestId, question, queryUnit1024, corpusDocs, hybridIndex, hippoEngine,
                zone0SystemPrompt, refNowMs, maxHops, maxTotalBudgetChars, datedEpisodicMode, List.of()
        );
    }

    /**
     * H-NSCDS v12 (Phase 17.3, CAS-PC) 带子句限定触发短语与年代-角色联合约束优先级标题的波前扩展重载。
     */
    public MultiHopWavefrontBundle expandWavefront(
            String requestId,
            String question,
            float[] queryUnit1024,
            List<WavefrontPassageDoc> corpusDocs,
            Bm25HypersphericalHybridIndex hybridIndex,
            BiTemporalHippocampalGraphEngine hippoEngine,
            String zone0SystemPrompt,
            long refNowMs,
            int maxHops,
            int maxTotalBudgetChars,
            boolean datedEpisodicMode,
            List<String> clauseAnchoredPriorityTitles
    ) {
        long t0 = System.nanoTime();
        String safeReq = (requestId == null || requestId.isBlank()) ? "req-hpmse" : requestId.trim();
        String safeQ = question != null ? question.trim() : "";
        String zone0ShaBefore = ScopedNodeContextView.computeSha256(zone0SystemPrompt);
        int boundedHops = Math.max(1, Math.min(DEFAULT_MAX_HOPS, maxHops <= 0 ? DEFAULT_MAX_HOPS : maxHops));
        int safeBudget = Math.max(900, maxTotalBudgetChars <= 0 ? (datedEpisodicMode ? 3600 : 2800) : maxTotalBudgetChars);

        if (corpusDocs == null || corpusDocs.isEmpty()) {
            boolean intact = verifyShaEqual(zone0ShaBefore, ScopedNodeContextView.computeSha256(zone0SystemPrompt));
            WavefrontExpansionReceipt emptyRec = new WavefrontExpansionReceipt(
                    safeReq, 1, 0, 0, 0.0, 0, 0, DEFAULT_MAX_BEAM_WIDTH,
                    datedEpisodicMode, intact, Math.max(1L, (System.nanoTime() - t0) / 1000L), 0.0, System.currentTimeMillis()
            );
            return new MultiHopWavefrontBundle(List.of(), List.of(), List.of(), Map.of(), "", emptyRec);
        }

        // 所有局部图谱同义词、热核与波前向量均采用同构 S^1023 LSH 零网络单位投影，杜绝远端 RTT 阻塞
        float[] qLsh = projectUnit1024(safeQ);
        float[] qExt = (queryUnit1024 != null && queryUnit1024.length == VECTOR_DIM)
                ? normalizeOrFallback(queryUnit1024, VECTOR_DIM) : qLsh;

        int numDocs = corpusDocs.size();
        Map<String, WavefrontPassageDoc> docByTitle = new LinkedHashMap<>();
        Map<String, Integer> docIndexByTitle = new LinkedHashMap<>();
        Map<String, String> cleanTitleToRawTitle = new LinkedHashMap<>();
        List<float[]> docVecs = new ArrayList<>(numDocs);

        for (int i = 0; i < numDocs; i++) {
            WavefrontPassageDoc doc = corpusDocs.get(i);
            docByTitle.putIfAbsent(doc.title(), doc);
            docIndexByTitle.putIfAbsent(doc.title(), i);
            String clean = stripTitleIndexSuffix(doc.title());
            if (clean.length() >= 3) {
                cleanTitleToRawTitle.putIfAbsent(clean.toLowerCase(Locale.ROOT), doc.title());
            }
            String digestText = doc.title() + "\n" + (doc.content().length() > 800 ? doc.content().substring(0, 800) : doc.content());
            docVecs.add(projectUnit1024(digestText));
        }

        // 1. Step A：构建短语节点 + 段落节点的局部异构图，按双通道独立归一化热核边权迭代 PPR
        Map<String, Integer> phraseToNodeIdx = new LinkedHashMap<>();
        List<String> phraseTexts = new ArrayList<>();
        List<Set<Integer>> docToPhrases = new ArrayList<>(numDocs);
        Map<Integer, Integer> phraseDocFreq = new HashMap<>();

        for (int d = 0; d < numDocs; d++) {
            WavefrontPassageDoc doc = corpusDocs.get(d);
            Set<Integer> localSet = new LinkedHashSet<>();
            String cleanDocTitle = stripTitleIndexSuffix(doc.title());
            if (!cleanDocTitle.isBlank()) {
                int pIdx = getOrCreatePhraseIdx(cleanDocTitle, phraseToNodeIdx, phraseTexts);
                localSet.add(pIdx);
            }
            // 提取文本中显式交叉引用的其他文档标题与专有短语
            String lowerContent = doc.content().toLowerCase(Locale.ROOT);
            for (String cleanCandidate : cleanTitleToRawTitle.keySet()) {
                if (cleanCandidate.length() >= 4 && lowerContent.contains(cleanCandidate)) {
                    int pIdx = getOrCreatePhraseIdx(cleanCandidate, phraseToNodeIdx, phraseTexts);
                    localSet.add(pIdx);
                }
            }
            for (String cand : extractCandidateEntities(doc.title(), doc.content(), 8)) {
                int pIdx = getOrCreatePhraseIdx(cand, phraseToNodeIdx, phraseTexts);
                localSet.add(pIdx);
            }
            for (int pIdx : localSet) {
                phraseDocFreq.merge(pIdx, 1, Integer::sum);
            }
            docToPhrases.add(localSet);
        }

        int numPhrases = phraseTexts.size();
        int totalNodes = numDocs + numPhrases;
        float[][] nodeVecs = new float[totalNodes][];
        for (int d = 0; d < numDocs; d++) {
            nodeVecs[d] = docVecs.get(d);
        }
        for (int p = 0; p < numPhrases; p++) {
            nodeVecs[numDocs + p] = projectUnit1024(phraseTexts.get(p));
        }

        // 结构边通道 structAdj & 同义词边通道 synAdj（彻底消除共现权重与余弦权重混杂）
        List<List<WeightedNeighbor>> structAdj = new ArrayList<>(totalNodes);
        List<List<WeightedNeighbor>> synAdj = new ArrayList<>(totalNodes);
        for (int i = 0; i < totalNodes; i++) {
            structAdj.add(new ArrayList<>());
            synAdj.add(new ArrayList<>());
        }

        // (a) Passage <-> Phrase 包含边 + Query 热核
        for (int d = 0; d < numDocs; d++) {
            for (int pIdx : docToPhrases.get(d)) {
                int pNode = numDocs + pIdx;
                double w = heatKernelWeight(qLsh, nodeVecs[d], nodeVecs[pNode]);
                structAdj.get(d).add(new WeightedNeighbor(pNode, w));
                structAdj.get(pNode).add(new WeightedNeighbor(d, w));
            }
        }

        // (b) Phrase <-> Phrase 同义词通道（仅限高相似度 S^1023 余弦边 >= 0.78）
        int synCompareCap = Math.min(numPhrases, 90);
        for (int i = 0; i < synCompareCap; i++) {
            for (int j = i + 1; j < synCompareCap; j++) {
                if (phraseTexts.get(i).equalsIgnoreCase(phraseTexts.get(j))) {
                    continue;
                }
                double sim = dot(nodeVecs[numDocs + i], nodeVecs[numDocs + j]);
                if (sim >= DEFAULT_SYNONYMY_COSINE_MIN) {
                    double w = sim * heatKernelWeight(qLsh, nodeVecs[numDocs + i], nodeVecs[numDocs + j]);
                    synAdj.get(numDocs + i).add(new WeightedNeighbor(numDocs + j, w));
                    synAdj.get(numDocs + j).add(new WeightedNeighbor(numDocs + i, w));
                }
            }
        }

        // 构造双通道独立 L1 归一化重置向量 r_q = (1 - beta) * r_ent^IDF + beta * r_doc^cos
        double[] rEnt = new double[totalNodes];
        double rEntSum = 0.0;
        Set<String> queryTerms = new LinkedHashSet<>(Bm25HypersphericalHybridIndex.tokenize(safeQ));
        String lowerQ = safeQ.toLowerCase(Locale.ROOT);
        for (int p = 0; p < numPhrases; p++) {
            String pLower = phraseTexts.get(p).toLowerCase(Locale.ROOT);
            double sim = Math.max(0.0, dot(qLsh, nodeVecs[numDocs + p]));
            boolean lexHit = lowerQ.contains(pLower);
            if (!lexHit) {
                for (String qt : queryTerms) {
                    if (qt.length() >= 3 && pLower.contains(qt)) {
                        lexHit = true;
                        break;
                    }
                }
            }
            if (lexHit || sim >= 0.25) {
                int df = Math.max(1, phraseDocFreq.getOrDefault(p, 1));
                double score = (lexHit ? (sim + 0.45) : sim) / df;
                rEnt[numDocs + p] = score;
                rEntSum += score;
            }
        }

        Set<String> casPriorityLower = new LinkedHashSet<>();
        if (clauseAnchoredPriorityTitles != null) {
            for (String pt : clauseAnchoredPriorityTitles) {
                if (pt != null && !pt.isBlank()) {
                    casPriorityLower.add(pt.trim().toLowerCase(Locale.ROOT));
                }
            }
        }

        double[] rDoc = new double[totalNodes];
        double rDocSum = 0.0;
        for (int d = 0; d < numDocs; d++) {
            double sim = Math.max(0.0, dot(qLsh, nodeVecs[d]));
            String docTitle = corpusDocs.get(d).title() != null ? corpusDocs.get(d).title() : "";
            int lexHits = countLexicalHits(queryTerms, docTitle + " " + corpusDocs.get(d).content());
            double score = sim + lexHits * 0.12;
            if (!casPriorityLower.isEmpty() && casPriorityLower.contains(docTitle.trim().toLowerCase(Locale.ROOT))) {
                score += 0.85;
            }
            rDoc[d] = score;
            rDocSum += score;
        }

        double[] resetVec = new double[totalNodes];
        double resetTotal = 0.0;
        for (int i = 0; i < totalNodes; i++) {
            double entPart = rEntSum > 1e-12 ? (rEnt[i] / rEntSum) : 0.0;
            double docPart = rDocSum > 1e-12 ? (rDoc[i] / rDocSum) : (i < numDocs ? 1.0 / numDocs : 0.0);
            double beta = rEntSum > 1e-12 ? DEFAULT_DOC_RESET_BETA : 1.0;
            resetVec[i] = (1.0 - beta) * entPart + beta * docPart;
            resetTotal += resetVec[i];
        }
        if (resetTotal > 1e-12) {
            for (int i = 0; i < totalNodes; i++) {
                resetVec[i] /= resetTotal;
            }
        }

        // 执行定界分通道归一化幂迭代 PPR（t <= 12）
        double[] pi = resetVec.clone();
        int executedIters = 0;
        double lastResidualL1 = 1.0;
        for (int iter = 1; iter <= DEFAULT_MAX_PPR_ITERATIONS; iter++) {
            executedIters = iter;
            double[] next = new double[totalNodes];
            for (int i = 0; i < totalNodes; i++) {
                next[i] = DEFAULT_PPR_ALPHA * resetVec[i];
            }
            for (int u = 0; u < totalNodes; u++) {
                double mass = pi[u];
                if (mass <= 1e-12) {
                    continue;
                }
                List<WeightedNeighbor> sNeighbors = structAdj.get(u);
                List<WeightedNeighbor> yNeighbors = synAdj.get(u);
                boolean hasStruct = !sNeighbors.isEmpty();
                boolean hasSyn = !yNeighbors.isEmpty();
                if (!hasStruct && !hasSyn) {
                    next[u] += (1.0 - DEFAULT_PPR_ALPHA) * mass;
                    continue;
                }
                double structShare = hasSyn ? (1.0 - DEFAULT_SYNONYMY_CHANNEL_MU) : 1.0;
                double synShare = hasStruct ? DEFAULT_SYNONYMY_CHANNEL_MU : 1.0;
                if (hasStruct) {
                    double outSum = sumWeights(sNeighbors);
                    if (outSum > 1e-12) {
                        double factor = (1.0 - DEFAULT_PPR_ALPHA) * mass * structShare / outSum;
                        for (WeightedNeighbor nb : sNeighbors) {
                            next[nb.node()] += factor * nb.weight();
                        }
                    }
                }
                if (hasSyn) {
                    double outSum = sumWeights(yNeighbors);
                    if (outSum > 1e-12) {
                        double factor = (1.0 - DEFAULT_PPR_ALPHA) * mass * synShare / outSum;
                        for (WeightedNeighbor nb : yNeighbors) {
                            next[nb.node()] += factor * nb.weight();
                        }
                    }
                }
            }
            double l1Diff = 0.0;
            for (int i = 0; i < totalNodes; i++) {
                l1Diff += Math.abs(next[i] - pi[i]);
            }
            pi = next;
            lastResidualL1 = l1Diff;
            if (l1Diff < DEFAULT_PPR_TOLERANCE) {
                break;
            }
        }

        // 汇总并归一化各段落 PPR 稳态分
        final double[] finalPi = pi;
        Map<String, Double> passagePprScores = new LinkedHashMap<>();
        double maxDocPpr = 1e-12;
        for (int d = 0; d < numDocs; d++) {
            maxDocPpr = Math.max(maxDocPpr, finalPi[d]);
        }
        List<Integer> rankedDocIndices = new ArrayList<>(numDocs);
        for (int d = 0; d < numDocs; d++) {
            passagePprScores.put(corpusDocs.get(d).title(), finalPi[d] / maxDocPpr);
            rankedDocIndices.add(d);
        }
        rankedDocIndices.sort((a, b) -> Double.compare(finalPi[b], finalPi[a]));

        // 2. Step B：条件残差正交波前多跳扩展（H <= 4, B <= 2）
        int estHops = estimateHopDepth(safeQ, datedEpisodicMode, boundedHops);
        List<MultiHopBridgeStep> resolvedSteps = new ArrayList<>();
        Set<String> expandedSet = new LinkedHashSet<>();
        int totalForks = 0;
        double maxOrthGain = 0.0;

        if (datedEpisodicMode) {
            // LongMemEval 跨会话模式：混合检索 + PPR 联合召回高命中会话，严格按日期升序排列展开
            int targetSessions = Math.min(numDocs, 6);
            if (hybridIndex != null) {
                var hOut = hybridIndex.search(safeReq + ":wave-dated", safeQ, qExt, passagePprScores, targetSessions);
                for (HybridScoredChunk hit : hOut.hits()) {
                    expandedSet.add(hit.entry().docTitle());
                }
            }
            for (int i = 0; i < rankedDocIndices.size() && expandedSet.size() < targetSessions; i++) {
                expandedSet.add(corpusDocs.get(rankedDocIndices.get(i)).title());
            }
            List<WavefrontPassageDoc> orderedDatedDocs = new ArrayList<>();
            for (String t : expandedSet) {
                WavefrontPassageDoc d = docByTitle.get(t);
                if (d != null) {
                    orderedDatedDocs.add(d);
                }
            }
            orderedDatedDocs.sort(Comparator.comparing(WavefrontPassageDoc::timestampStr));
            int perDocMax = Math.max(420, safeBudget / Math.max(1, orderedDatedDocs.size()));
            for (int idx = 0; idx < orderedDatedDocs.size(); idx++) {
                WavefrontPassageDoc d = orderedDatedDocs.get(idx);
                String snippet = QueryFocusedMultiWindowExtractor.extractMultiWindowEvidence(
                        d.title(), d.content(), safeQ, perDocMax, 380, 2, true
                );
                String tsLabel = d.timestampStr().isBlank() ? "" : "[SessionDate: " + d.timestampStr() + "] ";
                double pScore = passagePprScores.getOrDefault(d.title(), 0.0);
                double cosQ = dot(qLsh, docVecs.get(docIndexByTitle.getOrDefault(d.title(), 0)));
                resolvedSteps.add(new MultiHopBridgeStep(
                        idx + 1, d.title(), d.timestampStr(), d.title(), pScore, cosQ, 1.0, false, tsLabel + snippet
                ));
            }
        } else {
            // 多跳图谱模式：每跳在 S^1023 上执行残差正交查询更新并用 BridgeContractGate 控宽 <= 2
            List<String> frontierTitles = new ArrayList<>();
            int initialSeeds = Math.min(2, rankedDocIndices.size());
            for (int i = 0; i < initialSeeds; i++) {
                String seedTitle = corpusDocs.get(rankedDocIndices.get(i)).title();
                frontierTitles.add(seedTitle);
                expandedSet.add(seedTitle);
            }

            float[] currentQuery = qLsh;
            int maxExpandedDocs = Math.min(numDocs, 6);
            int perCardBudget = Math.max(360, safeBudget / Math.max(2, maxExpandedDocs));

            for (int hop = 1; hop <= estHops && !frontierTitles.isEmpty() && expandedSet.size() <= maxExpandedDocs; hop++) {
                List<String> nextFrontier = new ArrayList<>();
                for (String srcTitle : frontierTitles) {
                    WavefrontPassageDoc srcDoc = docByTitle.get(srcTitle);
                    if (srcDoc == null) {
                        continue;
                    }
                    int srcIdx = docIndexByTitle.getOrDefault(srcTitle, 0);
                    double srcPpr = passagePprScores.getOrDefault(srcTitle, 0.0);
                    String cardSnippet = QueryFocusedMultiWindowExtractor.extractMultiWindowEvidence(
                            srcDoc.title(), srcDoc.content(), safeQ, perCardBudget, 340, 2, true
                    );

                    // 在当前文档中识别待跟进的未读目标标题或专有实体作为候选桥接
                    List<String> candBridges = new ArrayList<>();
                    List<float[]> candVecs = new ArrayList<>();
                    for (Map.Entry<String, String> e : cleanTitleToRawTitle.entrySet()) {
                        String rawCandTitle = e.getValue();
                        if (!expandedSet.contains(rawCandTitle)
                                && srcDoc.content().toLowerCase(Locale.ROOT).contains(e.getKey())) {
                            candBridges.add(e.getKey());
                            candVecs.add(projectUnit1024(e.getKey()));
                        }
                    }
                    if (candBridges.isEmpty()) {
                        for (String ent : extractCandidateEntities(srcDoc.title(), srcDoc.content(), 4)) {
                            if (!ent.equalsIgnoreCase(stripTitleIndexSuffix(srcDoc.title()))) {
                                candBridges.add(ent);
                                candVecs.add(projectUnit1024(ent));
                            }
                        }
                    }

                    if (candBridges.isEmpty()) {
                        resolvedSteps.add(new MultiHopBridgeStep(
                                hop, srcTitle, stripTitleIndexSuffix(srcTitle), srcTitle,
                                srcPpr, dot(currentQuery, docVecs.get(srcIdx)), 1.0, false, cardSnippet
                        ));
                        continue;
                    }

                    var gateDecision = bridgeContractGate.evaluateBridge(
                            safeQ, candBridges, candVecs, currentQuery, srcDoc.content(), 0.05,
                            BridgeContractGate.DEFAULT_FORK_MARGIN_THRESHOLD
                    );
                    if (gateDecision.speculativeForkTriggered()) {
                        totalForks++;
                    }
                    List<String> selectedBridges = gateDecision.passed()
                            ? gateDecision.selectedBridgeEntities()
                            : List.of(candBridges.get(0));

                    for (String bridge : selectedBridges) {
                        if (nextFrontier.size() >= DEFAULT_MAX_BEAM_WIDTH || expandedSet.size() >= maxExpandedDocs) {
                            break;
                        }
                        float[] bVec = projectUnit1024(bridge);
                        float[] residualQ = computeResidualSphericalQuery(
                                currentQuery, docVecs.get(srcIdx), bVec, DEFAULT_ORTHOGONAL_GAMMA, DEFAULT_BRIDGE_ETA
                        );
                        double gain = Math.max(0.0, dot(currentQuery, docVecs.get(srcIdx)) - dot(residualQ, docVecs.get(srcIdx)));
                        maxOrthGain = Math.max(maxOrthGain, gain);

                        String nextTitle = findBestNextTargetTitle(
                                bridge, residualQ, cleanTitleToRawTitle, corpusDocs, docVecs,
                                passagePprScores, expandedSet, hybridIndex, safeReq + ":h" + hop
                        );
                        resolvedSteps.add(new MultiHopBridgeStep(
                                hop, srcTitle, bridge, nextTitle != null ? nextTitle : srcTitle,
                                srcPpr, dot(residualQ, docVecs.get(srcIdx)), gateDecision.top2Margin(),
                                gateDecision.speculativeForkTriggered(), cardSnippet
                        ));
                        if (nextTitle != null && expandedSet.add(nextTitle)) {
                            nextFrontier.add(nextTitle);
                            // 同步确保最终落点卡写入证据束
                            if (hop == estHops && expandedSet.size() <= maxExpandedDocs) {
                                WavefrontPassageDoc leaf = docByTitle.get(nextTitle);
                                if (leaf != null) {
                                    String leafSnippet = QueryFocusedMultiWindowExtractor.extractMultiWindowEvidence(
                                            leaf.title(), leaf.content(), safeQ, perCardBudget, 340, 2, true
                                    );
                                    resolvedSteps.add(new MultiHopBridgeStep(
                                            hop + 1, nextTitle, stripTitleIndexSuffix(nextTitle), nextTitle,
                                            passagePprScores.getOrDefault(nextTitle, 0.0),
                                            dot(residualQ, docVecs.get(docIndexByTitle.getOrDefault(nextTitle, 0))),
                                            1.0, false, leafSnippet
                                    ));
                                }
                            }
                        }
                        currentQuery = residualQ;
                    }
                }
                frontierTitles = nextFrontier;
            }
        }

        // 收集尚未展开的高 PPR 竞争候选标题供审验与补查参考
        List<String> unresolvedCompeting = new ArrayList<>();
        for (int idx : rankedDocIndices) {
            String t = corpusDocs.get(idx).title();
            if (!expandedSet.contains(t) && unresolvedCompeting.size() < 4) {
                unresolvedCompeting.add(t);
            }
        }

        boolean intact = verifyShaEqual(zone0ShaBefore, ScopedNodeContextView.computeSha256(zone0SystemPrompt));
        if (!intact) {
            zone0Violations.incrementAndGet();
        }
        String rendered = renderPromptBlock(
                estHops, executedIters, totalForks, datedEpisodicMode,
                resolvedSteps, unresolvedCompeting, safeBudget
        );

        long elapsedUs = Math.max(1L, (System.nanoTime() - t0) / 1000L);
        totalExpansions.incrementAndGet();
        totalPprIterations.addAndGet(executedIters);
        totalPassagesExpanded.addAndGet(expandedSet.size());
        totalSpeculativeForks.addAndGet(totalForks);
        if (datedEpisodicMode) {
            datedModeExpansions.incrementAndGet();
        }

        WavefrontExpansionReceipt receipt = new WavefrontExpansionReceipt(
                safeReq, estHops, resolvedSteps.stream().mapToInt(MultiHopBridgeStep::hopIndex).max().orElse(0),
                executedIters, lastResidualL1, expandedSet.size(), totalForks, DEFAULT_MAX_BEAM_WIDTH,
                datedEpisodicMode, intact, elapsedUs, maxOrthGain, System.currentTimeMillis()
        );
        return new MultiHopWavefrontBundle(
                resolvedSteps, new ArrayList<>(expandedSet), unresolvedCompeting, passagePprScores, rendered, receipt
        );
    }

    private static String renderPromptBlock(
            int estHops,
            int pprIters,
            int forks,
            boolean datedMode,
            List<MultiHopBridgeStep> steps,
            List<String> unresolvedCompeting,
            int budgetChars
    ) {
        if (steps.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(budgetChars + 256, 4800));
        sb.append("<h_pmse_wavefront_bundle hops=\"").append(estHops)
                .append("\" ppr_iters=\"").append(pprIters)
                .append("\" forks=\"").append(forks)
                .append("\" mode=\"").append(datedMode ? "chronological_episodic" : "multihop_ppr")
                .append("\">\n");
        if (!datedMode) {
            sb.append("Candidate Multi-Hop Leads (verify exact question modifiers via tools before concluding):\n");
        }
        Set<String> emittedTitles = new LinkedHashSet<>();
        for (MultiHopBridgeStep step : steps) {
            String header = "- [Hop " + step.hopIndex() + "] `" + step.sourceTitle() + "`";
            if (datedMode && !step.bridgeEntity().isBlank()) {
                header += " [SessionDate: " + step.bridgeEntity() + "]";
            } else if (!step.bridgeEntity().isBlank() && !step.targetTitle().equals(step.sourceTitle())) {
                header += " --(" + step.bridgeEntity() + ")--> `" + step.targetTitle() + "`";
            }
            header += " (ppr=" + String.format(Locale.ROOT, "%.3f", step.pprScore()) + ")\n";
            if (sb.length() + header.length() >= budgetChars) {
                break;
            }
            sb.append(header);
            String emitKey = datedMode ? step.sourceTitle() : (step.sourceTitle() + "#" + step.targetTitle());
            if (!step.focusedEvidenceSnippet().isBlank() && emittedTitles.add(emitKey)) {
                int remain = Math.max(0, budgetChars - sb.length() - 120);
                if (remain >= 80) {
                    String snip = step.focusedEvidenceSnippet().replaceAll("\\s+", " ").trim();
                    if (snip.length() > remain) {
                        snip = snip.substring(0, remain) + "...";
                    }
                    sb.append("  Evidence: ").append(snip).append('\n');
                }
            }
        }
        if (!unresolvedCompeting.isEmpty()) {
            sb.append("Remaining high-PPR competing candidates (inspect via batch_read_passages if modifier ambiguity remains): ")
                    .append(unresolvedCompeting).append('\n');
        }
        sb.append("</h_pmse_wavefront_bundle>");
        return sb.toString();
    }

    private static String findBestNextTargetTitle(
            String bridgeEntity,
            float[] residualQuery,
            Map<String, String> cleanTitleToRawTitle,
            List<WavefrontPassageDoc> docs,
            List<float[]> docVecs,
            Map<String, Double> passagePprScores,
            Set<String> alreadyExpanded,
            Bm25HypersphericalHybridIndex hybridIndex,
            String reqId
    ) {
        String lowerBridge = bridgeEntity.toLowerCase(Locale.ROOT).trim();
        String directTitle = cleanTitleToRawTitle.get(lowerBridge);
        if (directTitle != null && !alreadyExpanded.contains(directTitle)) {
            return directTitle;
        }
        double bestScore = -1e9;
        String bestTitle = null;
        if (hybridIndex != null) {
            var res = hybridIndex.search(reqId, bridgeEntity, residualQuery, passagePprScores, 4);
            for (HybridScoredChunk hit : res.hits()) {
                if (!alreadyExpanded.contains(hit.entry().docTitle())) {
                    return hit.entry().docTitle();
                }
            }
        }
        for (int i = 0; i < docs.size(); i++) {
            String title = docs.get(i).title();
            if (alreadyExpanded.contains(title)) {
                continue;
            }
            String clean = stripTitleIndexSuffix(title).toLowerCase(Locale.ROOT);
            double bonus = (clean.equals(lowerBridge) || docs.get(i).content().toLowerCase(Locale.ROOT).contains(lowerBridge)) ? 0.85 : 0.0;
            double score = bonus + 0.55 * dot(residualQuery, docVecs.get(i)) + 0.45 * passagePprScores.getOrDefault(title, 0.0);
            if (score > bestScore) {
                bestScore = score;
                bestTitle = title;
            }
        }
        return bestTitle;
    }

    private static int estimateHopDepth(String question, boolean datedEpisodicMode, int cap) {
        if (datedEpisodicMode) {
            return Math.min(cap, 3);
        }
        String lower = question.toLowerCase(Locale.ROOT);
        Matcher m = MULTI_HOP_CONNECTOR_PATTERN.matcher(lower);
        int hits = 0;
        while (m.find()) {
            hits++;
        }
        if (hits >= 3 || (hits >= 2 && lower.length() > 110)) {
            return Math.min(cap, Math.max(3, hits + 1));
        }
        if (hits >= 1 || lower.length() > 80) {
            return Math.min(cap, 2);
        }
        return Math.min(cap, 2);
    }

    private static double heatKernelWeight(float[] q, float[] u, float[] v) {
        double cosSum = dot(q, u) + dot(q, v);
        double exponent = -(2.0 - cosSum) / (2.0 * DEFAULT_HEAT_TAU * DEFAULT_HEAT_TAU);
        return Math.max(1e-4, Math.exp(Math.max(-10.0, Math.min(2.0, exponent))));
    }

    private static List<String> extractCandidateEntities(String title, String content, int cap) {
        Set<String> set = new LinkedHashSet<>();
        String cleanTitle = stripTitleIndexSuffix(title);
        if (cleanTitle.length() >= 3) {
            set.add(cleanTitle);
        }
        if (content != null && !content.isBlank()) {
            String scan = content.length() > 1200 ? content.substring(0, 1200) : content;
            Matcher m = PROPER_ENTITY_PATTERN.matcher(scan);
            while (m.find() && set.size() < cap) {
                String ent = m.group().trim();
                if (ent.length() >= 4 && !ent.equalsIgnoreCase("Final Answer")
                        && !ent.equalsIgnoreCase("The") && !ent.equalsIgnoreCase("User")
                        && !ent.equalsIgnoreCase("Assistant")) {
                    set.add(ent);
                }
            }
        }
        return new ArrayList<>(set);
    }

    private static int getOrCreatePhraseIdx(String phrase, Map<String, Integer> map, List<String> list) {
        String key = phrase.trim().toLowerCase(Locale.ROOT);
        Integer existing = map.get(key);
        if (existing != null) {
            return existing;
        }
        int idx = list.size();
        map.put(key, idx);
        list.add(phrase.trim());
        return idx;
    }

    private static int countLexicalHits(Set<String> queryTerms, String text) {
        if (queryTerms.isEmpty() || text == null || text.isBlank()) {
            return 0;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        int hits = 0;
        for (String t : queryTerms) {
            if (lower.contains(t)) {
                hits++;
            }
        }
        return hits;
    }

    private static double sumWeights(List<WeightedNeighbor> list) {
        double s = 0.0;
        for (WeightedNeighbor n : list) {
            s += n.weight();
        }
        return s;
    }

    private static String stripTitleIndexSuffix(String title) {
        if (title == null) {
            return "";
        }
        return title.replaceAll("#\\d+$", "").trim();
    }

    private static float[] projectUnit1024(String text) {
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                text != null && !text.isBlank() ? text : "empty", VECTOR_DIM);
    }

    private static float[] normalizeOrFallback(float[] v, int dim) {
        if (v == null || v.length != dim) {
            float[] f = new float[dim];
            f[0] = 1.0f;
            return f;
        }
        double normSq = 0.0;
        for (float x : v) {
            normSq += (double) x * x;
        }
        if (normSq <= 1e-12) {
            float[] f = new float[dim];
            f[0] = 1.0f;
            return f;
        }
        double inv = 1.0 / Math.sqrt(normSq);
        float[] out = new float[dim];
        for (int i = 0; i < dim; i++) {
            out[i] = (float) (v[i] * inv);
        }
        return out;
    }

    private static double dot(float[] a, float[] b) {
        int len = Math.min(a.length, b.length);
        double s = 0.0;
        for (int i = 0; i < len; i++) {
            s += (double) a[i] * b[i];
        }
        return Math.max(-1.0, Math.min(1.0, s));
    }

    private static boolean verifyShaEqual(String a, String b) {
        return MessageDigest.isEqual(
                (a != null ? a : "").getBytes(StandardCharsets.UTF_8),
                (b != null ? b : "").getBytes(StandardCharsets.UTF_8)
        );
    }

    public Map<String, Object> getTelemetryStats() {
        long exp = totalExpansions.get();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalExpansions", exp);
        map.put("avgPprIterations", exp == 0 ? 0.0 : Math.round(((double) totalPprIterations.get() / exp) * 100.0) / 100.0);
        map.put("totalPassagesExpanded", totalPassagesExpanded.get());
        map.put("totalSpeculativeForks", totalSpeculativeForks.get());
        map.put("datedModeExpansions", datedModeExpansions.get());
        map.put("zone0Violations", zone0Violations.get());
        return Collections.unmodifiableMap(map);
    }

    private record WeightedNeighbor(int node, double weight) {}
}
