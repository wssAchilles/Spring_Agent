package tech.qiantong.qknow.hermes.cognitive.composition;

import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v9 (Phase 14.2, SMCA) 安全策略改进型单调组合仲裁器。
 * <p>
 * 依据定理 14.3（SPI-CRC 单调非退化组合定理），以 {@code H-NSCDS v6 (G22)} 为安全参考锚点策略 \pi_0：
 * <ol>
 *     <li>算力地板保护：非 {@code DIRECT_FACTUAL} 簇禁止关键步降至 {@code NONE}（消除 {@code C2} 欠思考误锚定）；</li>
 *     <li>观察信息保真保护：仅当在线千问嵌入预算 &gt; 0 且 \cos &ge; 0.92 时放行蒸馏，否则原子回退无损原文（消除 {@code C4}）；</li>
 *     <li>表层无害单调守卫：严禁重排 {@code y_references} 列序、严禁括号误删目标城市、严禁无客观缺陷扩写实体（消除 {@code C6}）；</li>
 *     <li>Conformal Risk Control + SPIBB 支撑校准：离线或批量输出有限样本副损伤控制阈值 \hat{\lambda}。</li>
 * </ol>
 * </p>
 */
public class SafeMonotonicCompositionArbiter {

    public static final double MIN_OBSERVATION_FIDELITY_COSINE = 0.92;

    private static final Pattern NUMBER_TOKEN_PATTERN = Pattern.compile("-?\\d+(?:\\.\\d+)?");
    private static final Pattern Y_REFERENCES_SLICE_PATTERN = Pattern.compile("(?is)y_references\\s*=\\s*\\[.*\\]");
    private static final Pattern TRAILING_PAREN_EXTRACT = Pattern.compile("^.{2,90}?\\s*\\(([^()]{2,60})\\)\\s*$");

    private final AtomicLong totalArbitrations = new AtomicLong(0L);
    private final AtomicLong acceptedInterventions = new AtomicLong(0L);
    private final AtomicLong revertedToV6AnchorCount = new AtomicLong(0L);
    private final AtomicLong effortFloorProtections = new AtomicLong(0L);
    private final AtomicLong lossyDistillBlocks = new AtomicLong(0L);
    private final AtomicLong harmfulProjectionBlocks = new AtomicLong(0L);
    private final AtomicReference<Double> lastCalibratedLambda = new AtomicReference<>(1.0);

    /**
     * 算力地板单调仲裁：阻断非直答簇被 M-DSG 强制降入 NONE。
     */
    public CompositionArbitrationReceipt arbitrateEffortFloor(
            String requestId,
            int stepIndex,
            DeepSeekReasoningEffort proposedEffort,
            DeepSeekReasoningEffort v6AnchorFloor,
            ModuleActivationMask mask
    ) {
        totalArbitrations.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-smca";
        DeepSeekReasoningEffort anchor = v6AnchorFloor != null ? v6AnchorFloor : DeepSeekReasoningEffort.LOW;
        DeepSeekReasoningEffort proposed = proposedEffort != null ? proposedEffort : anchor;
        boolean allowNone = mask != null && mask.allowTurn0NoneEffort();

        if (!allowNone && proposed == DeepSeekReasoningEffort.NONE) {
            revertedToV6AnchorCount.incrementAndGet();
            effortFloorProtections.incrementAndGet();
            return new CompositionArbitrationReceipt(
                    safeReq, stepIndex, InterventionKind.EFFORT_DOWNGRADE_TO_NONE,
                    false, true, anchor.name(), "SMCA_EFFORT_FLOOR_REVERTED_TO_LOW",
                    1.0, System.currentTimeMillis()
            );
        }
        acceptedInterventions.incrementAndGet();
        return new CompositionArbitrationReceipt(
                safeReq, stepIndex, InterventionKind.EFFORT_DOWNGRADE_TO_NONE,
                true, false, proposed.name(), "SMCA_EFFORT_ACCEPTED",
                1.0, System.currentTimeMillis()
        );
    }

    /**
     * 观察写边界保真仲裁：禁止 0 在线嵌入预算下的盲目 LSH 有损蒸馏（消除 LongMemEval C4 副损伤）。
     */
    public CompositionArbitrationReceipt arbitrateObservationDistillation(
            String requestId,
            int stepIndex,
            String rawObservation,
            String distilledObservation,
            int onlineEmbedBudgetUsed,
            double fidelityCosine,
            ModuleActivationMask mask
    ) {
        totalArbitrations.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-smca";
        String raw = rawObservation != null ? rawObservation : "";
        String distilled = distilledObservation != null ? distilledObservation : raw;
        boolean maskEnabled = mask != null && mask.hibOdLossyDistillEnabled();

        if (!maskEnabled || onlineEmbedBudgetUsed <= 0 || fidelityCosine < MIN_OBSERVATION_FIDELITY_COSINE) {
            revertedToV6AnchorCount.incrementAndGet();
            lossyDistillBlocks.incrementAndGet();
            String code = !maskEnabled
                    ? "SMCA_DISTILL_MASK_DISABLED_REVERT_RAW"
                    : (onlineEmbedBudgetUsed <= 0
                            ? "SMCA_ZERO_EMBED_BUDGET_LSH_BLOCKED"
                            : "SMCA_LOW_FIDELITY_DISTILL_BLOCKED");
            return new CompositionArbitrationReceipt(
                    safeReq, stepIndex, InterventionKind.OBSERVATION_LOSSY_DISTILL,
                    false, true, raw, code, fidelityCosine, System.currentTimeMillis()
            );
        }
        acceptedInterventions.incrementAndGet();
        return new CompositionArbitrationReceipt(
                safeReq, stepIndex, InterventionKind.OBSERVATION_LOSSY_DISTILL,
                true, false, distilled, "SMCA_HIGH_FIDELITY_DISTILL_ACCEPTED",
                fidelityCosine, System.currentTimeMillis()
        );
    }

    /**
     * 终局表层投影无害单调守卫：拦截会破坏列序、误删括号核心实体或无故扩写实体的重写提案。
     */
    public CompositionArbitrationReceipt arbitrateSurfaceProjection(
            String requestId,
            String question,
            String rawSpan,
            String proposedSpan,
            List<String> defectCodes,
            boolean dualGrounded
    ) {
        totalArbitrations.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-smca";
        String raw = rawSpan != null ? rawSpan.trim() : "";
        String proposed = proposedSpan != null ? proposedSpan.trim() : raw;
        List<String> codes = defectCodes != null ? defectCodes : List.of();

        if (raw.equals(proposed) || proposed.isBlank()) {
            acceptedInterventions.incrementAndGet();
            return new CompositionArbitrationReceipt(
                    safeReq, 0, InterventionKind.SURFACE_SPAN_REWRITE,
                    false, false, raw, "SMCA_NOOP_SURFACE",
                    1.0, System.currentTimeMillis()
            );
        }

        // 护栏 1：严禁更改 y_references 数值序列顺序或嵌套结构（允许无损剥离数组外的叙述文字）
        if (raw.toLowerCase(Locale.ROOT).contains("y_references")
                || proposed.toLowerCase(Locale.ROOT).contains("y_references")) {
            Matcher rawSeriesMatcher = Y_REFERENCES_SLICE_PATTERN.matcher(raw);
            Matcher propSeriesMatcher = Y_REFERENCES_SLICE_PATTERN.matcher(proposed);
            String rawCompareScope = rawSeriesMatcher.find() ? rawSeriesMatcher.group() : raw;
            String propCompareScope = propSeriesMatcher.find() ? propSeriesMatcher.group() : proposed;
            List<String> numsRaw = extractNumbers(rawCompareScope);
            List<String> numsProp = extractNumbers(propCompareScope);
            if (!numsRaw.equals(numsProp)) {
                revertedToV6AnchorCount.incrementAndGet();
                harmfulProjectionBlocks.incrementAndGet();
                return new CompositionArbitrationReceipt(
                        safeReq, 0, InterventionKind.SURFACE_SPAN_REWRITE,
                        false, true, raw, "SMCA_SERIES_REORDER_BLOCKED",
                        0.0, System.currentTimeMillis()
                );
            }
        }

        // 护栏 2：严禁括号剥离丢失潜在目标实体（如 "Paradise, Nevada (Las Vegas)" 误砍括号）
        if (codes.contains("FASAP_TRAILING_PARENTHETICAL_STRIPPED")) {
            Matcher pm = TRAILING_PAREN_EXTRACT.matcher(raw);
            if (pm.matches()) {
                String parenInner = pm.group(1).trim();
                boolean looksLikeCapitalizedEntity = Character.isUpperCase(parenInner.charAt(0));
                String lowerQ = question != null ? question.toLowerCase(Locale.ROOT) : "";
                if (looksLikeCapitalizedEntity || lowerQ.contains("where") || lowerQ.contains("city") || lowerQ.contains("location")) {
                    revertedToV6AnchorCount.incrementAndGet();
                    harmfulProjectionBlocks.incrementAndGet();
                    return new CompositionArbitrationReceipt(
                            safeReq, 0, InterventionKind.SURFACE_SPAN_REWRITE,
                            false, true, raw, "SMCA_HARMFUL_PAREN_STRIP_BLOCKED",
                            0.5, System.currentTimeMillis()
                    );
                }
            }
        }

        // 护栏 3：白名单单调改进（表格唯一全称、双证组织全称、纯门牌后缀剥离、相关性标签补全 + Phase 16 TGL-AP 双证修复）
        boolean safeWhitelistRepair = codes.contains("FASAP_TABLE_ENTITY_TRUNCATED_REPAIRED")
                || (codes.contains("FASAP_ENTITY_TRUNCATED_REPAIRED") && dualGrounded)
                || (codes.contains("FASAP_REDUNDANT_LOCATION_SUFFIX_STRIPPED") && dualGrounded)
                || codes.contains("FASAP_CORRELATION_LABEL_COMPLETED")
                || codes.contains("FASAP_CORRELATION_VALUE_APPENDED")
                || (codes.contains("TGLAP_LEFT_MODIFIER_RECOVERED") && dualGrounded)
                || (codes.contains("TGLAP_TEMPORAL_UNIT_OR_ADVERB_RESTORED") && dualGrounded)
                || (codes.contains("TGLAP_SUBJECT_ECHO_PREDICATE_REPAIRED") && dualGrounded)
                || (codes.contains("TGLAP_SURFACE_NOISE_STRIPPED") && dualGrounded)
                || (codes.contains("EPB_CAUSAL_BOOLEAN_RESTORED") && dualGrounded)
                || (codes.contains("PREMISE_CONTRASTIVE_REFUSAL_EXPANDED") && dualGrounded)
                || (codes.contains("TGLAP_NESTED_SUBJECT_ECHO_REPAIRED") && dualGrounded)
                || (codes.contains("TGLAP_DATE_PRECISION_CLOSED") && dualGrounded)
                || (codes.contains("QCAPG_CONTAINER_PREFIX_SUBTRACTED") && dualGrounded)
                || (codes.contains("QCAPG_ABBR_DOT_RESTORED") && dualGrounded)
                || (codes.contains("QCAPG_CANONICAL_FULL_FORM_CLOSED") && dualGrounded)
                || (codes.contains("QCAPG_EVENT_DATE_DISAMBIGUATED") && dualGrounded)
                || (codes.contains("CEGTA_ENUMERATION_WITNESS_COMPLETED") && dualGrounded)
                || (codes.contains("CWESA_CLOSED_WORLD_ENTITY_PROJECTED") && dualGrounded)
                || (codes.contains("RMCEG_REALIS_STATE_RECOVERED") && dualGrounded)
                || (codes.contains("SUFVA_SCHEMA_UNIT_CONSISTENCY_ALIGNED") && dualGrounded)
                || (codes.contains("TOCEG_ORDINAL_CHAIN_ALIGNED") && dualGrounded)
                || (codes.contains("TOCEG_COREF_WITNESS_CONSOLIDATED") && dualGrounded);

        if (!safeWhitelistRepair) {
            revertedToV6AnchorCount.incrementAndGet();
            harmfulProjectionBlocks.incrementAndGet();
            return new CompositionArbitrationReceipt(
                    safeReq, 0, InterventionKind.SURFACE_SPAN_REWRITE,
                    false, true, raw, "SMCA_UNGROUNDED_REWRITE_REVERTED",
                    0.5, System.currentTimeMillis()
            );
        }

        acceptedInterventions.incrementAndGet();
        return new CompositionArbitrationReceipt(
                safeReq, 0, InterventionKind.SURFACE_SPAN_REWRITE,
                true, false, proposed, "SMCA_SURFACE_IMPROVEMENT_ACCEPTED",
                1.0, System.currentTimeMillis()
        );
    }

    /**
     * 定理 14.3：执行 SPI-CRC 无分布有限样本校准，计算 \hat{\lambda} 与 SPIBB 置信半径 \epsilon_spi。
     */
    public SpiCrcCalibrationSnapshot calibrateSpiCrcThreshold(
            List<Double> riskScores,
            List<Double> baselineUtilities,
            List<Double> candidateUtilities,
            double riskBudgetAlpha,
            double confidenceDelta,
            int minSupportN,
            int numClusters,
            int numOperators
    ) {
        int n = Math.min(riskScores.size(), Math.min(baselineUtilities.size(), candidateUtilities.size()));
        double alpha = Math.max(0.0, Math.min(1.0, riskBudgetAlpha));
        double delta = Math.max(1e-6, Math.min(0.99, confidenceDelta));
        int safeSupport = Math.max(1, minSupportN);

        double spibbRadius = Math.sqrt(
                (2.0 / safeSupport) * Math.log((2.0 * Math.max(1, numClusters) * Math.max(1, numOperators)) / delta)
        );
        if (n <= 0) {
            lastCalibratedLambda.set(1.0);
            return new SpiCrcCalibrationSnapshot(0, alpha, delta, safeSupport, 1.0, 0.0, spibbRadius);
        }

        TreeSet<Double> grid = new TreeSet<>();
        grid.add(0.0);
        grid.add(1.0);
        for (int i = 0; i < n; i++) {
            grid.add(Math.max(0.0, Math.min(1.0, riskScores.get(i))));
        }

        double bestLambda = 1.0 + 1e-6;
        double chosenRisk = 0.0;
        for (double lam : grid) {
            double sumLoss = 0.0;
            for (int i = 0; i < n; i++) {
                double s = Math.max(0.0, Math.min(1.0, riskScores.get(i)));
                if (s >= lam) {
                    double collateralLoss = Math.max(0.0, Math.min(1.0, baselineUtilities.get(i) - candidateUtilities.get(i)));
                    sumLoss += collateralLoss;
                }
            }
            double empRisk = sumLoss / n;
            double conformalBound = ((double) n / (n + 1)) * empRisk + (1.0 / (n + 1));
            if (conformalBound <= alpha) {
                bestLambda = lam;
                chosenRisk = empRisk;
                break;
            }
        }
        lastCalibratedLambda.set(bestLambda);
        return new SpiCrcCalibrationSnapshot(
                n, alpha, delta, safeSupport, bestLambda, chosenRisk, spibbRadius
        );
    }

    private static List<String> extractNumbers(String text) {
        List<String> nums = new ArrayList<>();
        Matcher m = NUMBER_TOKEN_PATTERN.matcher(text);
        while (m.find()) {
            nums.add(m.group());
        }
        return nums;
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalArbitrations", totalArbitrations.get());
        stats.put("acceptedInterventions", acceptedInterventions.get());
        stats.put("revertedToV6AnchorCount", revertedToV6AnchorCount.get());
        stats.put("effortFloorProtections", effortFloorProtections.get());
        stats.put("lossyDistillBlocks", lossyDistillBlocks.get());
        stats.put("harmfulProjectionBlocks", harmfulProjectionBlocks.get());
        stats.put("lastCalibratedLambda", lastCalibratedLambda.get());
        return Collections.unmodifiableMap(stats);
    }
}
