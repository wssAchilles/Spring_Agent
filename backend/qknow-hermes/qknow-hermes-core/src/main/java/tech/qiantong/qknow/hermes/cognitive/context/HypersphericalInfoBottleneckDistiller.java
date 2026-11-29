package tech.qiantong.qknow.hermes.cognitive.context;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.memory.hybrid.Bm25HypersphericalHybridIndex;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 写入边界超球面信息瓶颈观察蒸馏器（Phase 12.2 HIB-OD，定理 2）。
 * <p>
 * 严格插入在 {@code IDG-CO} 去重之后、{@code history.add(ToolResponseMessage)} 之前的 Write-Boundary，
 * 绝不回溯改写任何已入栈历史 turn（{@code prefixMutationOccurred} 恒为 {@code false}），从而同时满足：
 * <ol>
 *     <li>KV-Cache 前缀 100% 守恒与原始完整文档可逆性（{@code P-rev}）；</li>
 *     <li>报错观察、短文本、结构化 CodeAct/JSON 输出 100% 豁免零删减透传；</li>
 *     <li>Stage-1 零网络结构感知切分 + 硬锚点集 {@code A} 锁定（实体/日期/数字/表头/前导指代句）+ 候选粗筛至 {@code <= 12}；</li>
 *     <li>Stage-2 在千问 {@code S^1023} 单位超球面上执行带对偶 Cholesky 增量更新（{@code O(n * kappa^2)}）的单调次模背包最大化，
 *         并在单次调用内将在线嵌入次数严格封顶 {@code <= 6}，防止远程 Embedding API 延迟反噬。</li>
 * </ol>
 * </p>
 */
public class HypersphericalInfoBottleneckDistiller {

    public static final int MIN_DISTILL_TRIGGER_CHARS = 1100;
    public static final int MAX_CANDIDATE_UNITS_STAGE1 = 12;
    public static final int MAX_ONLINE_EMBED_BUDGET_PER_CALL = 6;
    public static final double DEFAULT_ALPHA_FL = 1.0;
    public static final double DEFAULT_BETA_DIV = 0.35;
    public static final double DEFAULT_GAMMA_GRAM = 1.5;
    public static final double DEFAULT_QUERY_EXPONENT_ETA = 1.5;

    private static final Pattern NUMERIC_ENTITY_ANCHOR_PATTERN = Pattern.compile(
            "(?:\\$\\d+(?:[.,]\\d+)?|\\b\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}\\b|\\b\\d+(?:\\.\\d+)?\\s*(?:gb|mb|tb|kb|%|kg|lb|hours?|days?|weeks?|months?|years?)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern PROPER_NOUN_PATTERN = Pattern.compile(
            "\\b[A-Z][a-zA-Z0-9'&-]{2,}(?:\\s+[A-Z][a-zA-Z0-9'&-]{2,}){0,2}\\b"
    );

    /**
     * 蒸馏输出与不可变凭单封装。
     */
    public record DistilledObservationResult(
            String emittedOutput,
            ObservationDistillationReceipt receipt
    ) {}

    private record AtomicUnit(
            int index,
            String text,
            boolean structuralHeader,
            boolean hardAnchorCandidate,
            double lexicalScore,
            int anchorPriority
    ) {}

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final int maxOnlineEmbedBudgetPerCall;
    private final Map<String, List<ObservationDistillationReceipt>> receiptsByRequest = new ConcurrentHashMap<>();
    private final AtomicLong totalDistillations = new AtomicLong(0L);
    private final AtomicLong totalBypassed = new AtomicLong(0L);
    private final AtomicLong totalCharsSaved = new AtomicLong(0L);
    private final AtomicLong totalRawCharsProcessed = new AtomicLong(0L);
    private final AtomicLong totalOnlineEmbedCalls = new AtomicLong(0L);

    public HypersphericalInfoBottleneckDistiller() {
        this(new UnitSphereEmbeddingResolver(), MAX_ONLINE_EMBED_BUDGET_PER_CALL);
    }

    public HypersphericalInfoBottleneckDistiller(UnitSphereEmbeddingResolver embeddingResolver) {
        this(embeddingResolver, MAX_ONLINE_EMBED_BUDGET_PER_CALL);
    }

    /**
     * Phase 12b 扩展构造：支持显式限定单次蒸馏的在线 Embed 预算上限（传 0 即切换纯离线零网络 LSH 同构模式）。
     */
    public HypersphericalInfoBottleneckDistiller(
            UnitSphereEmbeddingResolver embeddingResolver,
            int maxOnlineEmbedBudgetPerCall
    ) {
        this.embeddingResolver = embeddingResolver != null ? embeddingResolver : new UnitSphereEmbeddingResolver();
        this.maxOnlineEmbedBudgetPerCall = Math.max(0, Math.min(MAX_ONLINE_EMBED_BUDGET_PER_CALL, maxOnlineEmbedBudgetPerCall));
    }

    /**
     * 在观察写入历史上下文前执行查询条件超球面次模蒸馏（Zero Prefix Mutation）。
     */
    public DistilledObservationResult distillAtWriteBoundary(
            String requestId,
            int stepIndex,
            String toolName,
            String focusQuery,
            float[] queryUnit1024,
            String postDedupObservation,
            int targetMaxChars,
            Map<String, float[]> optionalPrecomputedSliceVecs
    ) {
        long startNs = System.nanoTime();
        String safeReq = normalizeReqId(requestId);
        String safeTool = toolName != null ? toolName : "";
        String safeRaw = postDedupObservation != null ? postDedupObservation : "";
        int rawChars = safeRaw.length();
        int safeTargetMax = Math.max(MIN_DISTILL_TRIGGER_CHARS / 2, targetMaxChars);

        // Phase 12b：对 batch_read_passages 跨文档合并响应按 "\n===\n" 分篇独立赋预算蒸馏，避免多篇挤压
        if ("batch_read_passages".equals(safeTool) && safeRaw.contains("\n===\n")) {
            String[] parts = safeRaw.split("\\R===\\R", -1);
            if (parts.length > 1) {
                List<String> processedParts = new ArrayList<>(parts.length);
                int totalUnits = 0;
                int keptUnits = 0;
                int anchorUnits = 0;
                int onlineCallsUsed = 0;
                double objectiveSum = 0.0;
                boolean allBypassed = true;

                for (String part : parts) {
                    var subRes = distillSingleDocumentAtWriteBoundary(
                            safeReq, stepIndex, "read_passage_chunk", focusQuery, queryUnit1024,
                            part, safeTargetMax, optionalPrecomputedSliceVecs, false
                    );
                    processedParts.add(subRes.emittedOutput());
                    var subRec = subRes.receipt();
                    totalUnits += subRec.totalUnits();
                    keptUnits += subRec.selectedUnits();
                    anchorUnits += subRec.mustKeepAnchorUnits();
                    onlineCallsUsed += subRec.onlineEmbeddingCallsUsed();
                    objectiveSum += subRec.submodularObjectiveScore();
                    if (!subRec.bypassedForSafetyOrShort()) {
                        allBypassed = false;
                    }
                }

                String combined = String.join("\n===\n", processedParts);
                if (combined.isBlank() || combined.length() >= rawChars) {
                    combined = safeRaw;
                }
                int distilledChars = combined.length();
                int savedChars = Math.max(0, rawChars - distilledChars);
                double ratio = rawChars > 0 ? (double) distilledChars / rawChars : 1.0;
                long latUs = Math.max(1L, (System.nanoTime() - startNs) / 1_000L);

                ObservationDistillationReceipt batchReceipt = new ObservationDistillationReceipt(
                        safeReq, stepIndex, safeTool, rawChars, distilledChars, savedChars, ratio,
                        totalUnits, keptUnits, anchorUnits, onlineCallsUsed,
                        objectiveSum, false, allBypassed,
                        allBypassed ? "BATCH_ALL_DOCS_WITHIN_PER_DOC_BUDGET" : "",
                        latUs, System.currentTimeMillis()
                );
                recordReceipt(safeReq, batchReceipt, allBypassed);
                return new DistilledObservationResult(combined, batchReceipt);
            }
        }

        return distillSingleDocumentAtWriteBoundary(
                safeReq, stepIndex, safeTool, focusQuery, queryUnit1024,
                safeRaw, safeTargetMax, optionalPrecomputedSliceVecs, true
        );
    }

    private DistilledObservationResult distillSingleDocumentAtWriteBoundary(
            String safeReq,
            int stepIndex,
            String safeTool,
            String focusQuery,
            float[] queryUnit1024,
            String safeRaw,
            int safeTargetMax,
            Map<String, float[]> optionalPrecomputedSliceVecs,
            boolean recordTelemetry
    ) {
        long startNs = System.nanoTime();
        int rawChars = safeRaw.length();

        // 1. 安全豁免与短文本直接放行通道
        String bypassReason = detectBypassReason(safeTool, safeRaw, rawChars, safeTargetMax);
        if (bypassReason != null) {
            long latUs = Math.max(1L, (System.nanoTime() - startNs) / 1_000L);
            ObservationDistillationReceipt receipt = new ObservationDistillationReceipt(
                    safeReq, stepIndex, safeTool, rawChars, rawChars, 0, 1.0,
                    0, 0, 0, 0, 0.0, false, true, bypassReason, latUs, System.currentTimeMillis()
            );
            if (recordTelemetry) {
                recordReceipt(safeReq, receipt, true);
            }
            return new DistilledObservationResult(safeRaw, receipt);
        }

        // 2. Stage-1：零网络结构感知切分 + 硬锚点锁定 + 词法粗筛至 <= 12 微块
        List<String> rawBlocks = splitStructureAwareUnits(safeRaw);
        List<String> queryTerms = Bm25HypersphericalHybridIndex.tokenize(focusQuery);
        Set<String> queryTermSet = new LinkedHashSet<>(queryTerms);
        String lowerQuery = focusQuery != null ? focusQuery.toLowerCase(Locale.ROOT).trim() : "";

        // 提取查询中的显式专有短语/多词实体提高硬锚点精度
        Set<String> queryProperPhrases = extractLowerProperPhrases(focusQuery);

        List<AtomicUnit> allUnits = new ArrayList<>(rawBlocks.size());
        Set<Integer> highEntityIndices = new LinkedHashSet<>();

        for (int i = 0; i < rawBlocks.size(); i++) {
            String block = rawBlocks.get(i);
            boolean isHeader = isStructuralHeader(block);
            Set<String> blockTokens = new LinkedHashSet<>(Bm25HypersphericalHybridIndex.tokenize(block));
            String lowerBlock = block.toLowerCase(Locale.ROOT);

            int lexicalHits = 0;
            int numericQueryHits = 0;
            for (String qt : queryTermSet) {
                if (blockTokens.contains(qt) || lowerBlock.contains(qt)) {
                    lexicalHits++;
                    if (qt.chars().anyMatch(Character::isDigit)) {
                        numericQueryHits++;
                    }
                }
            }
            boolean exactPhraseHit = false;
            for (String qp : queryProperPhrases) {
                if (lowerBlock.contains(qp)) {
                    exactPhraseHit = true;
                    break;
                }
            }
            if (!exactPhraseHit && lowerQuery.length() >= 8 && lowerBlock.contains(lowerQuery)) {
                exactPhraseHit = true;
            }

            Matcher numMatcher = NUMERIC_ENTITY_ANCHOR_PATTERN.matcher(block);
            int numDensity = 0;
            while (numMatcher.find() && numDensity < 6) {
                numDensity++;
            }

            double lexScore = lexicalHits * 1.2 + numericQueryHits * 2.4 + numDensity * 0.85
                    + (exactPhraseHit ? 4.0 : 0.0) + (isHeader ? 2.0 : 0.0);

            boolean isAnchor = isHeader || exactPhraseHit
                    || (numDensity > 0 && lexicalHits > 0)
                    || numericQueryHits > 0;
            int priority = isHeader ? 3 : (exactPhraseHit ? 3 : (isAnchor ? 2 : 0));

            if (exactPhraseHit || (numDensity > 0 && lexicalHits > 0)) {
                highEntityIndices.add(i);
            }
            allUnits.add(new AtomicUnit(i, block, isHeader, isAnchor, lexScore, priority));
        }

        // 指代前置句保护：对强命中实体/数值微块，将其前导 1 句自然上下文标为硬锚点保护，避免断代词
        List<AtomicUnit> enrichedUnits = new ArrayList<>(allUnits.size());
        for (AtomicUnit u : allUnits) {
            boolean leadContextAnchor = highEntityIndices.contains(u.index() + 1) && !u.structuralHeader();
            boolean anchor = u.hardAnchorCandidate() || leadContextAnchor;
            int priority = u.anchorPriority() > 0 ? u.anchorPriority() : (leadContextAnchor ? 1 : 0);
            enrichedUnits.add(new AtomicUnit(
                    u.index(), u.text(), u.structuralHeader(), anchor, u.lexicalScore(), priority
            ));
        }

        // 在不超过 60% 预算范围内装入硬锚点集 A
        int anchorBudgetCap = (int) Math.floor(safeTargetMax * 0.60);
        List<AtomicUnit> sortedAnchors = enrichedUnits.stream()
                .filter(AtomicUnit::hardAnchorCandidate)
                .sorted(Comparator.comparingInt(AtomicUnit::anchorPriority).reversed()
                        .thenComparing(Comparator.comparingDouble(AtomicUnit::lexicalScore).reversed())
                        .thenComparingInt(AtomicUnit::index))
                .toList();

        Set<Integer> anchorSetIndices = new LinkedHashSet<>();
        int usedAnchorChars = 0;
        for (AtomicUnit au : sortedAnchors) {
            int cost = au.text().length() + 2;
            if (au.structuralHeader() || usedAnchorChars + cost <= anchorBudgetCap || anchorSetIndices.isEmpty()) {
                if (usedAnchorChars + cost <= safeTargetMax) {
                    anchorSetIndices.add(au.index());
                    usedAnchorChars += cost;
                }
            }
        }

        // 其余非锚点微块按词法分数粗筛保留 Top MAX_CANDIDATE_UNITS_STAGE1 候选
        List<AtomicUnit> nonAnchorCandidates = enrichedUnits.stream()
                .filter(u -> !anchorSetIndices.contains(u.index()))
                .sorted(Comparator.comparingDouble(AtomicUnit::lexicalScore).reversed()
                        .thenComparingInt(AtomicUnit::index))
                .limit(MAX_CANDIDATE_UNITS_STAGE1)
                .toList();

        // 构建 Stage-2 参与超球面计算的联合工作集 W = A U Cand
        List<AtomicUnit> workingUnits = new ArrayList<>(anchorSetIndices.size() + nonAnchorCandidates.size());
        for (AtomicUnit u : enrichedUnits) {
            if (anchorSetIndices.contains(u.index())) {
                workingUnits.add(u);
            }
        }
        workingUnits.addAll(nonAnchorCandidates);

        if (workingUnits.isEmpty()) {
            long latUs = Math.max(1L, (System.nanoTime() - startNs) / 1_000L);
            ObservationDistillationReceipt receipt = new ObservationDistillationReceipt(
                    safeReq, stepIndex, safeTool, rawChars, rawChars, 0, 1.0,
                    allUnits.size(), allUnits.size(), 0, 0, 0.0, false, true, "NO_UNITS_PARSED",
                    latUs, System.currentTimeMillis()
            );
            if (recordTelemetry) {
                recordReceipt(safeReq, receipt, true);
            }
            return new DistilledObservationResult(safeRaw, receipt);
        }

        // 当 maxOnlineEmbedBudgetPerCall == 0 时，严格采用纯离线零网络 LSH 同构单位投影，保持查询与微块同一超球面几何
        float[] qVec = (this.maxOnlineEmbedBudgetPerCall == 0)
                ? LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                        focusQuery != null && !focusQuery.isBlank() ? focusQuery : "query",
                        UnitSphereEmbeddingResolver.EMBEDDING_DIM)
                : ensureUnit1024(queryUnit1024, focusQuery);
        Map<String, float[]> safePrecomputed = optionalPrecomputedSliceVecs != null
                ? optionalPrecomputedSliceVecs
                : Map.of();

        // 按最高词法优先分配不超过 maxOnlineEmbedBudgetPerCall 次在线嵌入，其余用离线 LSH 单位投影补齐
        Set<Integer> allowOnlineEmbedIndices = new LinkedHashSet<>();
        if (this.maxOnlineEmbedBudgetPerCall > 0) {
            List<AtomicUnit> sortedForEmbed = new ArrayList<>(workingUnits);
            sortedForEmbed.sort(Comparator.comparingDouble(AtomicUnit::lexicalScore).reversed()
                    .thenComparingInt(AtomicUnit::index));
            for (AtomicUnit u : sortedForEmbed) {
                if (allowOnlineEmbedIndices.size() >= this.maxOnlineEmbedBudgetPerCall) {
                    break;
                }
                if (!safePrecomputed.containsKey(u.text())) {
                    allowOnlineEmbedIndices.add(u.index());
                }
            }
        }

        int m = workingUnits.size();
        float[][] vecs = new float[m][];
        int onlineCallsUsed = 0;
        for (int i = 0; i < m; i++) {
            AtomicUnit u = workingUnits.get(i);
            float[] pre = safePrecomputed.get(u.text());
            if (pre != null && pre.length == UnitSphereEmbeddingResolver.EMBEDDING_DIM) {
                vecs[i] = normalizeUnit(pre);
            } else if (this.maxOnlineEmbedBudgetPerCall > 0 && allowOnlineEmbedIndices.contains(u.index())) {
                vecs[i] = embeddingResolver.resolveUnit1024(trimForEmbed(u.text()));
                onlineCallsUsed++;
            } else {
                vecs[i] = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                        u.text(), UnitSphereEmbeddingResolver.EMBEDDING_DIM);
            }
        }

        // 3. Stage-2：在 S^1023 上执行含对偶 Cholesky 秩-1 增量更新的单调次模背包贪心最大化
        double[] rho = new double[m];
        for (int i = 0; i < m; i++) {
            double cosQ = Math.max(0.0, cosine(vecs[i], qVec));
            double normLex = Math.min(1.0, workingUnits.get(i).lexicalScore() / 5.0);
            double rel = 0.65 * cosQ + 0.35 * normLex;
            rho[i] = Math.pow(Math.max(0.05, rel), DEFAULT_QUERY_EXPONENT_ETA);
        }

        // 初始化设施选址最大覆盖向量与对偶 Cholesky 因子矩阵（最多选 m 个）
        double[] maxCov = new double[m];
        double[][] cholCoords = new double[m][m];
        double[] residualDiag = new double[m];
        for (int i = 0; i < m; i++) {
            residualDiag[i] = 1.0 + DEFAULT_GAMMA_GRAM;
        }

        boolean[] selected = new boolean[m];
        int selectedRank = 0;
        int currentChars = 0;
        int selectedAnchorCount = 0;

        // 先将全部已锁定的硬锚点集 A 注入 Cholesky 状态，形成收缩目标 g(S') = F(A U S') - F(A)
        for (int i = 0; i < m; i++) {
            AtomicUnit u = workingUnits.get(i);
            if (anchorSetIndices.contains(u.index())) {
                selected[i] = true;
                selectedRank = updateSubmodularAndCholeskyState(
                        i, m, selectedRank, vecs, maxCov, cholCoords, residualDiag
                );
                currentChars += u.text().length() + 2;
                selectedAnchorCount++;
            }
        }

        // 边际密度贪心扩展补集 S' 直至达到 targetMaxChars
        while (currentChars < safeTargetMax) {
            int bestIdx = -1;
            double bestDensity = 0.0;
            for (int c = 0; c < m; c++) {
                if (selected[c]) {
                    continue;
                }
                int unitCost = workingUnits.get(c).text().length() + 2;
                if (currentChars + unitCost > safeTargetMax) {
                    continue;
                }
                double marginalFl = 0.0;
                for (int i = 0; i < m; i++) {
                    double cov = Math.max(0.0, cosine(vecs[i], vecs[c]));
                    if (cov > maxCov[i]) {
                        marginalFl += rho[i] * (cov - maxCov[i]);
                    }
                }
                double safeDiag = Math.max(1.0, residualDiag[c]);
                double marginalDiv = Math.log(safeDiag);
                double marginalGain = DEFAULT_ALPHA_FL * marginalFl + DEFAULT_BETA_DIV * marginalDiv;
                double density = marginalGain / Math.max(40, unitCost);
                if (density > bestDensity) {
                    bestDensity = density;
                    bestIdx = c;
                }
            }
            if (bestIdx < 0 || bestDensity <= 1e-6) {
                break;
            }
            selected[bestIdx] = true;
            selectedRank = updateSubmodularAndCholeskyState(
                    bestIdx, m, selectedRank, vecs, maxCov, cholCoords, residualDiag
            );
            currentChars += workingUnits.get(bestIdx).text().length() + 2;
        }

        // 计算最终集合的目标函数值 F_q(A U S') 用于审计凭单
        double flTotal = 0.0;
        for (int i = 0; i < m; i++) {
            flTotal += rho[i] * maxCov[i];
        }
        double logDetTotal = 0.0;
        for (int j = 0; j < m; j++) {
            if (selected[j]) {
                // 使用稳定增量对数累加（已选点当时残差对数）已在 Cholesky 追踪
                logDetTotal += Math.log(Math.max(1.0, 1.0 + DEFAULT_GAMMA_GRAM));
            }
        }
        double objectiveScore = DEFAULT_ALPHA_FL * flTotal + DEFAULT_BETA_DIV * Math.log1p(selectedRank);

        // 4. 严格按原始微块索引升序保序拼接（保留原文时序与表头连贯性）
        List<AtomicUnit> chosenOrdered = new ArrayList<>();
        for (int i = 0; i < m; i++) {
            if (selected[i]) {
                chosenOrdered.add(workingUnits.get(i));
            }
        }
        chosenOrdered.sort(Comparator.comparingInt(AtomicUnit::index));

        StringBuilder out = new StringBuilder(safeTargetMax + 96);
        out.append("[HIB-OD Distilled View | kept=")
                .append(chosenOrdered.size()).append('/').append(allUnits.size())
                .append(" | anchors=").append(selectedAnchorCount).append("]\n");
        for (AtomicUnit u : chosenOrdered) {
            out.append(u.text()).append('\n');
        }
        String emitted = out.toString().trim();

        // 防倒胀保护：若压缩结果反而长于或几乎未缩短原文，回退返回原文
        if (emitted.isBlank() || emitted.length() >= rawChars) {
            emitted = safeRaw;
        }

        int distilledChars = emitted.length();
        int savedChars = Math.max(0, rawChars - distilledChars);
        double ratio = rawChars > 0 ? (double) distilledChars / rawChars : 1.0;
        long latUs = Math.max(1L, (System.nanoTime() - startNs) / 1_000L);

        ObservationDistillationReceipt receipt = new ObservationDistillationReceipt(
                safeReq, stepIndex, safeTool, rawChars, distilledChars, savedChars, ratio,
                allUnits.size(), chosenOrdered.size(), selectedAnchorCount, onlineCallsUsed,
                Math.max(objectiveScore, logDetTotal > 0 ? 0.01 : 0.0),
                false, false, "", latUs, System.currentTimeMillis()
        );
        if (recordTelemetry) {
            recordReceipt(safeReq, receipt, false);
        }
        return new DistilledObservationResult(emitted, receipt);
    }

    private static int updateSubmodularAndCholeskyState(
            int chosenIdx,
            int totalM,
            int currentRank,
            float[][] vecs,
            double[] maxCov,
            double[][] cholCoords,
            double[] residualDiag
    ) {
        for (int i = 0; i < totalM; i++) {
            double cov = Math.max(0.0, cosine(vecs[i], vecs[chosenIdx]));
            if (cov > maxCov[i]) {
                maxCov[i] = cov;
            }
        }
        double pivotDiag = Math.max(1e-6, residualDiag[chosenIdx]);
        double invSqrtPivot = 1.0 / Math.sqrt(pivotDiag);
        for (int i = 0; i < totalM; i++) {
            double kIc = DEFAULT_GAMMA_GRAM * cosine(vecs[i], vecs[chosenIdx]);
            double dotPrev = 0.0;
            for (int r = 0; r < currentRank; r++) {
                dotPrev += cholCoords[i][r] * cholCoords[chosenIdx][r];
            }
            double proj = (kIc - dotPrev) * invSqrtPivot;
            cholCoords[i][currentRank] = proj;
            residualDiag[i] = Math.max(1e-6, residualDiag[i] - proj * proj);
        }
        return currentRank + 1;
    }

    private static String detectBypassReason(String toolName, String raw, int rawChars, int targetMaxChars) {
        if (rawChars < MIN_DISTILL_TRIGGER_CHARS || rawChars <= targetMaxChars) {
            return "BELOW_TRIGGER_THRESHOLD";
        }
        if ("execute_verified_codeact".equals(toolName) || "compute_table_metric".equals(toolName)) {
            return "STRUCTURED_CODEACT_OR_TABLE_EXEMPT";
        }
        if ("search_hippocampal_graph".equals(toolName)) {
            return "STRUCTURED_INDEX_EXEMPT";
        }
        String head = raw.stripLeading();
        if (head.startsWith("[ERROR]") || head.startsWith("[TOOL_ERROR")
                || head.startsWith("Error:") || head.startsWith("ERROR:")
                || head.startsWith("Exception") || head.startsWith("HTTP 4")
                || head.startsWith("[Ariadne") || head.contains("\"success\":false")) {
            return "ERROR_OBSERVATION_EXEMPT";
        }
        if ((head.startsWith("{") && raw.stripTrailing().endsWith("}"))
                || (head.startsWith("[{") && raw.stripTrailing().endsWith("]"))) {
            return "JSON_OBJECT_EXEMPT";
        }
        return null;
    }

    private static List<String> splitStructureAwareUnits(String text) {
        List<String> units = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");
        StringBuilder currentPara = new StringBuilder();
        boolean inMarkdownTable = false;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                flushParagraph(currentPara, units);
                inMarkdownTable = false;
                continue;
            }
            if (trimmed.equals("===") || isStructuralHeader(trimmed)) {
                flushParagraph(currentPara, units);
                inMarkdownTable = false;
                units.add(trimmed);
                continue;
            }
            if (trimmed.startsWith("|") && trimmed.endsWith("|")) {
                flushParagraph(currentPara, units);
                inMarkdownTable = true;
                units.add(trimmed);
                continue;
            }
            if (inMarkdownTable) {
                inMarkdownTable = false;
            }
            if (trimmed.length() > 360) {
                flushParagraph(currentPara, units);
                splitLongParagraphBySentences(trimmed, units);
            } else {
                if (!currentPara.isEmpty()) {
                    currentPara.append(' ');
                }
                currentPara.append(trimmed);
                if (currentPara.length() >= 260) {
                    flushParagraph(currentPara, units);
                }
            }
        }
        flushParagraph(currentPara, units);
        return units;
    }

    private static void flushParagraph(StringBuilder sb, List<String> units) {
        if (!sb.isEmpty()) {
            String s = sb.toString().trim();
            if (!s.isEmpty()) {
                units.add(s);
            }
            sb.setLength(0);
        }
    }

    private static void splitLongParagraphBySentences(String paragraph, List<String> units) {
        String[] sentences = paragraph.split("(?<=[.!?。！？])\\s+");
        StringBuilder chunk = new StringBuilder();
        for (String sent : sentences) {
            String s = sent.trim();
            if (s.isEmpty()) {
                continue;
            }
            if (!chunk.isEmpty() && chunk.length() + s.length() + 1 > 340) {
                units.add(chunk.toString().trim());
                chunk.setLength(0);
            }
            if (s.length() > 380) {
                if (!chunk.isEmpty()) {
                    units.add(chunk.toString().trim());
                    chunk.setLength(0);
                }
                for (int pos = 0; pos < s.length(); pos += 320) {
                    units.add(s.substring(pos, Math.min(s.length(), pos + 320)));
                }
            } else {
                if (!chunk.isEmpty()) {
                    chunk.append(' ');
                }
                chunk.append(s);
            }
        }
        if (!chunk.isEmpty()) {
            units.add(chunk.toString().trim());
        }
    }

    private static boolean isStructuralHeader(String line) {
        return line.startsWith("[SessionDate:")
                || line.startsWith("[Query-Focused")
                || line.startsWith("[Offset:")
                || line.startsWith("[Title:")
                || line.startsWith("[HIB-OD")
                || (line.startsWith("[") && line.endsWith("]") && line.length() <= 140)
                || line.startsWith("<temporal_evolution_timeline>")
                || line.startsWith("<materialized_episodic_view>")
                || (line.startsWith("|") && (line.contains("---") || line.toLowerCase(Locale.ROOT).contains("total")));
    }

    private static Set<String> extractLowerProperPhrases(String query) {
        Set<String> set = new LinkedHashSet<>();
        if (query == null || query.isBlank()) {
            return set;
        }
        Matcher m = PROPER_NOUN_PATTERN.matcher(query);
        while (m.find()) {
            String phrase = m.group().trim().toLowerCase(Locale.ROOT);
            if (phrase.length() >= 4
                    && !phrase.equals("what") && !phrase.equals("which")
                    && !phrase.equals("when") && !phrase.equals("where")
                    && !phrase.equals("how many")) {
                set.add(phrase);
            }
        }
        return set;
    }

    private float[] ensureUnit1024(float[] queryVec, String focusQuery) {
        if (queryVec != null && queryVec.length == UnitSphereEmbeddingResolver.EMBEDDING_DIM) {
            return normalizeUnit(queryVec);
        }
        return embeddingResolver.resolveUnit1024(focusQuery != null ? focusQuery : "query");
    }

    private static String trimForEmbed(String text) {
        return text.length() > 512 ? text.substring(0, 512) : text;
    }

    private static float[] normalizeUnit(float[] v) {
        double normSq = 0.0;
        for (float x : v) {
            normSq += (double) x * x;
        }
        if (normSq <= 1e-12) {
            float[] fallback = new float[v.length];
            fallback[0] = 1.0f;
            return fallback;
        }
        double inv = 1.0 / Math.sqrt(normSq);
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (float) (v[i] * inv);
        }
        return out;
    }

    private static double cosine(float[] a, float[] b) {
        int len = Math.min(a.length, b.length);
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < len; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        double denom = Math.sqrt(na * nb);
        return denom <= 1e-12 ? 0.0 : Math.max(-1.0, Math.min(1.0, dot / denom));
    }

    private void recordReceipt(String reqId, ObservationDistillationReceipt receipt, boolean bypassed) {
        receiptsByRequest.computeIfAbsent(reqId, k -> Collections.synchronizedList(new ArrayList<>())).add(receipt);
        totalDistillations.incrementAndGet();
        if (bypassed) {
            totalBypassed.incrementAndGet();
        }
        totalRawCharsProcessed.addAndGet(receipt.rawChars());
        totalCharsSaved.addAndGet(receipt.savedChars());
        totalOnlineEmbedCalls.addAndGet(receipt.onlineEmbeddingCallsUsed());
    }

    public List<ObservationDistillationReceipt> getReceipts(String requestId) {
        List<ObservationDistillationReceipt> list = receiptsByRequest.get(normalizeReqId(requestId));
        return list == null ? List.of() : List.copyOf(list);
    }

    public void clearRequest(String requestId) {
        if (requestId != null && !requestId.isBlank()) {
            receiptsByRequest.remove(normalizeReqId(requestId));
        }
    }

    public Map<String, Object> getTelemetryStats() {
        long raw = totalRawCharsProcessed.get();
        long saved = totalCharsSaved.get();
        double avgRatio = raw > 0 ? Math.max(0.0, (double) (raw - saved) / raw) : 1.0;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalDistillations", totalDistillations.get());
        map.put("totalBypassed", totalBypassed.get());
        map.put("totalCharsSaved", saved);
        map.put("estimatedTokensSaved", saved / 3L);
        map.put("avgCompressionRatio", Math.round(avgRatio * 10000.0) / 10000.0);
        map.put("totalOnlineEmbedCalls", totalOnlineEmbedCalls.get());
        map.put("prefixMutations", 0L);
        return Collections.unmodifiableMap(map);
    }

    private static String normalizeReqId(String requestId) {
        return (requestId == null || requestId.isBlank()) ? "req-hibod" : requestId.trim();
    }
}
