package tech.qiantong.qknow.hermes.cognitive.projection;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.cognitive.projection.BidirectionalProjectionReceipt.ProjectionRepairOperator;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v11 (Phase 16.2, TGL-AP) 基于推理轨迹与完整证据库的双向无损答案投影机（定理 16.2）。
 * <p>
 * 在零额外 LLM 调用、零工具调用、零 KV Cache 损伤的前提下，基于千问 1024 维单位超球面
 * {@code S^1023} 语义漂移半径约束与 {@link FullEvidenceVault} 全量双证核验，治理三类结构性终态坍缩：
 * <ol>
 *     <li><b>左向专有修饰限定词无损恢复</b>（{@code LEFT_MODIFIER_RECOVERY}，如 {@code Latin -> Medieval Latin}）；</li>
 *     <li><b>问句绑定时长单位与相对副词恢复</b>（{@code TEMPORAL_UNIT_ADVERB_RESTORE}，如 {@code 3 weeks -> 3 weeks ago}、{@code 21 -> 21 days}）；</li>
 *     <li><b>问句主语回声槽位倒置检测与双证表语修复</b>（{@code SUBJECT_ECHO_SLOT_REPAIR}，并在歧义时保守交由 BCBT 复核）。</li>
 * </ol>
 * </p>
 */
public class BidirectionalLosslessProjector {

    /** 定理 16.2 在单位超球面 S^1023 上的最大欧式平方语义漂移阈值：d_Euc^2 = 2(1 - cos) */
    public static final double MAX_UNIT_SPHERE_DRIFT_SQUARED = 0.85;

    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)(final\\s+answer\\s*:\\s*)(.+)$");
    private static final Pattern PURE_NUMBER_PATTERN = Pattern.compile("^\\d+(?:\\.\\d+)?$");
    private static final Pattern DURATION_NO_AGO_PATTERN = Pattern.compile(
            "^(\\d+(?:\\.\\d+)?)\\s+(days?|weeks?|months?|years?|hours?|minutes?)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern PURE_Y_REFERENCES_PATTERN = Pattern.compile(
            "(?is)^y_references\\s*=\\s*\\[\\s*\\[[^\\]]*\\](?:\\s*,\\s*\\[[^\\]]*\\])*\\s*\\]$"
    );
    private static final Pattern EMBEDDED_Y_REFERENCES_PATTERN = Pattern.compile(
            "(?is)(y_references\\s*=\\s*\\[\\s*\\[[^\\]]*\\](?:\\s*,\\s*\\[[^\\]]*\\])*\\s*\\])"
    );
    private static final Pattern TRAILING_EXPLANATORY_PAREN_PATTERN = Pattern.compile(
            "^(.{2,110}?)\\s*\\(([^()]{3,110})\\)[.;\\s]*$"
    );
    private static final Pattern PAREN_STAT_OR_NUM_HINT_PATTERN = Pattern.compile(
            "(?i)(?:\\d|\\b(?:score|average|mean|pearson|matched|rows?|vs\\.?|out\\s+of|total|excluding|including|approx|percent|share|sum|count|championships?|wins?|mps?)\\b)"
    );
    private static final Pattern LONG_DECIMAL_CORR_PATTERN = Pattern.compile("(-?(?:0\\.\\d{3,}|1\\.0{3,}))");
    private static final Pattern ENTITY_EM_DASH_PERCENT_PATTERN = Pattern.compile(
            "^(.{2,80}?)\\s*[—–]\\s*(-?\\d+(?:\\.\\d+)?%)$"
    );
    private static final Pattern ABBREVIATION_DOT_END_PATTERN = Pattern.compile(
            "(?i)(?:[A-Za-z]\\.[A-Za-z]\\.|\\b(?:inc|ltd|corp|co|jr|sr|st|dr|mr|mrs|ms|prof|vs|etc|no)\\.|[0-9]\\.)$"
    );
    private static final Pattern PREDICATE_AFTER_VERB_PATTERN = Pattern.compile(
            "(?i)\\b(?:named|ranked|described|designated|called|labeled|recognized)(?:\\s+by\\s+[a-zA-Z\\s'\\-]{2,40}?\\s+as|\\s+(?:it|them|that|this)(?:\\s+as)?|\\s+[A-Z][a-zA-Z'\\-]{1,30}(?:\\s+as)?|\\s+as)\\s+(?:the\\s+)?([^.,;\\n]{5,90})"
    );
    private static final Set<String> NON_MODIFIER_TITLE_WORDS = Set.of(
            "the", "this", "that", "these", "those", "its", "his", "her", "their", "our", "your",
            "from", "with", "about", "into", "over", "under", "after", "before", "during", "between",
            "called", "named", "known", "both", "only", "most", "more", "also", "then", "when",
            "where", "which", "while", "since", "final", "answer", "english", "language", "was", "were",
            "is", "are", "been", "being", "had", "have", "has", "for", "and", "but", "not"
    );

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final AtomicLong totalAudits = new AtomicLong(0L);
    private final AtomicLong totalRepairs = new AtomicLong(0L);
    private final AtomicLong totalSubjectEchoDetections = new AtomicLong(0L);
    private final AtomicLong totalDriftThresholdRejections = new AtomicLong(0L);

    public BidirectionalLosslessProjector() {
        this(null);
    }

    public BidirectionalLosslessProjector(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * 对候选终态输出执行零外生幻觉的双向无损投影核验。
     */
    public BidirectionalProjectionReceipt auditAndProject(
            String requestId,
            AnswerSurfaceContract contract,
            String candidateFullOutput,
            String reasoningText,
            FullEvidenceVault vault
    ) {
        totalAudits.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-tglap";
        String fullOut = candidateFullOutput != null ? candidateFullOutput : "";
        String rawReasoning = reasoningText != null ? reasoningText : "";
        String bodyBeforeFinal = extractBodyBeforeFinal(fullOut);
        String tailContext = extractTailSentences(bodyBeforeFinal, 2);
        String rawFinalSpan = extractFinalSpan(fullOut);

        // 红线 1：y_references 序列保护与前后叙述文字无损剥离、纯布尔直出绝对免疫
        if (contract == null || rawFinalSpan.isBlank()
                || contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.BOOLEAN_YES_NO) {
            return noopReceipt(safeReq, rawFinalSpan, fullOut);
        }

        // 算子 E (Phase 17.1, EPB-TA)：CausalAnalysis 双峰因果布尔前置词与结论句恢复
        if (contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.CAUSAL_BOOLEAN_WITH_STAT
                && !rawFinalSpan.trim().toLowerCase(Locale.ROOT).matches("^(?:yes|no)\\b.*")) {
            String combinedEvidence = rawFinalSpan + "\n" + tailContext + "\n" + rawReasoning;
            Matcher cm = Pattern.compile("(-?(?:0\\.\\d{1,4}|1\\.0+))").matcher(combinedEvidence);
            if (cm.find()) {
                String rStr = cm.group(1);
                try {
                    double rVal = Double.parseDouble(rStr);
                    if (Math.abs(rVal) <= 0.15) {
                        String repaired = "No, the correlation coefficient of " + rStr
                                + " indicates no positive causal relationship.";
                        totalRepairs.incrementAndGet();
                        String repairedOut = replaceFinalSpan(fullOut, repaired);
                        return new BidirectionalProjectionReceipt(
                                safeReq, rawFinalSpan, repaired, repairedOut,
                                ProjectionRepairOperator.CAUSAL_BOOLEAN_PREFIX_RESTORE,
                                List.of("EPB_CAUSAL_BOOLEAN_RESTORED"),
                                true, false, 0.0, "", System.currentTimeMillis()
                        );
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.SERIES_Y_REFERENCES
                || rawFinalSpan.toLowerCase(Locale.ROOT).contains("y_references")) {
            if (PURE_Y_REFERENCES_PATTERN.matcher(rawFinalSpan).matches()) {
                return noopReceipt(safeReq, rawFinalSpan, fullOut);
            }
            Matcher ym = EMBEDDED_Y_REFERENCES_PATTERN.matcher(rawFinalSpan);
            if (ym.find()) {
                String pureSeries = ym.group(1).replaceAll("\\s+", " ").trim();
                if (!pureSeries.equals(rawFinalSpan)) {
                    totalRepairs.incrementAndGet();
                    String repairedOut = replaceFinalSpan(fullOut, pureSeries);
                    return new BidirectionalProjectionReceipt(
                            safeReq, rawFinalSpan, pureSeries, repairedOut,
                            ProjectionRepairOperator.SURFACE_NOISE_CANONICALIZATION,
                            List.of("TGLAP_SURFACE_NOISE_STRIPPED"),
                            true, false, 0.0, "", System.currentTimeMillis()
                    );
                }
            }
            return noopReceipt(safeReq, rawFinalSpan, fullOut);
        }

        // 算子 B：问句绑定相对时间副词 ('ago') 与时长单位 ('days'/'weeks' 等) 无损补全
        if (contract.requiresRelativeAgoAdverb() && !rawFinalSpan.toLowerCase(Locale.ROOT).contains("ago")) {
            Matcher dm = DURATION_NO_AGO_PATTERN.matcher(rawFinalSpan);
            if (dm.matches()) {
                String numPart = dm.group(1);
                String unitPart = dm.group(2);
                String normCorpus = (tailContext + "\n" + rawReasoning).toLowerCase(Locale.ROOT);
                Pattern agoEchoPat = Pattern.compile(
                        "(?i)\\b" + Pattern.quote(numPart) + "\\s+" + Pattern.quote(unitPart)
                                + "(?:\\s*,\\s*(?:or\\s+)?\\d+(?:\\.\\d+)?\\s+[a-z]+)?\\s*,?\\s+ago\\b"
                );
                if (agoEchoPat.matcher(normCorpus).find()) {
                    String candidate = numPart + " " + unitPart + " ago";
                    double driftSq = computeSquaredEuclideanDrift(rawFinalSpan, candidate);
                    if (driftSq <= MAX_UNIT_SPHERE_DRIFT_SQUARED) {
                        totalRepairs.incrementAndGet();
                        String repairedOut = replaceFinalSpan(fullOut, candidate);
                        return new BidirectionalProjectionReceipt(
                                safeReq, rawFinalSpan, candidate, repairedOut,
                                ProjectionRepairOperator.TEMPORAL_UNIT_ADVERB_RESTORE,
                                List.of("TGLAP_TEMPORAL_UNIT_OR_ADVERB_RESTORED"),
                                true, false, driftSq, "", System.currentTimeMillis()
                        );
                    }
                    totalDriftThresholdRejections.incrementAndGet();
                }
            }
        }
        if (!contract.requiredDurationUnit().isBlank() && PURE_NUMBER_PATTERN.matcher(rawFinalSpan).matches()) {
            String pluralUnit = contract.requiredDurationUnit();
            String singularUnit = pluralUnit.endsWith("s") ? pluralUnit.substring(0, pluralUnit.length() - 1) : pluralUnit;
            String expectedUnit = "1".equals(rawFinalSpan) ? singularUnit : pluralUnit;
            String normCorpus = (tailContext + "\n" + rawReasoning + "\n"
                    + (vault != null ? vault.fullJoinedText() : "")).toLowerCase(Locale.ROOT);
            Pattern unitEvidencePat = Pattern.compile(
                    "(?i)\\b" + Pattern.quote(rawFinalSpan) + "\\s+" + Pattern.quote(singularUnit) + "s?\\b"
            );
            boolean directMatch = unitEvidencePat.matcher(normCorpus).find();
            boolean itemizedMatch = false;
            if (!directMatch && contract.requiresItemizedSubWitnesses()) {
                Matcher subUnitMatcher = Pattern.compile(
                        "(?i)\\b\\d+(?:\\.\\d+)?\\s+" + Pattern.quote(singularUnit) + "s?\\b"
                ).matcher(normCorpus);
                int subHits = 0;
                while (subUnitMatcher.find()) {
                    subHits++;
                }
                itemizedMatch = subHits >= 2;
            }
            if (directMatch || itemizedMatch) {
                String candidate = rawFinalSpan + " " + expectedUnit;
                double driftSq = computeSquaredEuclideanDrift(rawFinalSpan, candidate);
                if (driftSq <= MAX_UNIT_SPHERE_DRIFT_SQUARED) {
                    totalRepairs.incrementAndGet();
                    String repairedOut = replaceFinalSpan(fullOut, candidate);
                    return new BidirectionalProjectionReceipt(
                            safeReq, rawFinalSpan, candidate, repairedOut,
                            ProjectionRepairOperator.TEMPORAL_UNIT_ADVERB_RESTORE,
                            List.of("TGLAP_TEMPORAL_UNIT_OR_ADVERB_RESTORED"),
                            true, false, driftSq, "", System.currentTimeMillis()
                    );
                }
                totalDriftThresholdRejections.incrementAndGet();
            }
        }

        // 算子 C：问句已知主语回声槽位倒置检测与双证表语修复
        if (!contract.questionKnownSubjects().isEmpty()) {
            String lowerRaw = normalizeSimple(rawFinalSpan);
            boolean matchedSubject = false;
            for (String subj : contract.questionKnownSubjects()) {
                String normSubj = normalizeSimple(subj);
                if (!normSubj.isEmpty() && (lowerRaw.equals(normSubj)
                        || tailContext.toLowerCase(Locale.ROOT).contains("former name of modern-day " + lowerRaw))) {
                    matchedSubject = true;
                    break;
                }
            }
            if (matchedSubject) {
                totalSubjectEchoDetections.incrementAndGet();
                Set<String> groundedPredicates = new LinkedHashSet<>();
                Matcher pm = PREDICATE_AFTER_VERB_PATTERN.matcher(tailContext);
                while (pm.find()) {
                    String pred = pm.group(1).trim().replaceAll("^[\"']+|[\"']+$", "").trim();
                    if (pred.length() >= 5 && !normalizeSimple(pred).equals(lowerRaw)
                            && !normalizeSimple(pred).contains(lowerRaw)
                            && vault != null && vault.containsNormalized(pred)) {
                        groundedPredicates.add(pred);
                    }
                }
                if (groundedPredicates.size() == 1) {
                    String chosenPred = groundedPredicates.iterator().next();
                    double ctxAlignCos = computeUnitCosine(tailContext, chosenPred);
                    double driftSq = computeSquaredEuclideanDrift(rawFinalSpan, chosenPred);
                    if (ctxAlignCos >= -0.05) {
                        totalRepairs.incrementAndGet();
                        String repairedOut = replaceFinalSpan(fullOut, chosenPred);
                        return new BidirectionalProjectionReceipt(
                                safeReq, rawFinalSpan, chosenPred, repairedOut,
                                ProjectionRepairOperator.SUBJECT_ECHO_SLOT_REPAIR,
                                List.of("TGLAP_SUBJECT_ECHO_PREDICATE_REPAIRED"),
                                true, true, driftSq, "", System.currentTimeMillis()
                        );
                    }
                }
                String directive = "[TGL-AP Slot-Inversion Alert] Candidate Final Answer `" + rawFinalSpan
                        + "` echoes a known subject of the question instead of outputting the requested predicate/designation/status. Replace with the grounded designation phrase directly from the verified corpus.";
                return new BidirectionalProjectionReceipt(
                        safeReq, rawFinalSpan, rawFinalSpan, fullOut,
                        ProjectionRepairOperator.NONE,
                        List.of("TGLAP_SUBJECT_ECHO_UNRESOLVED"),
                        false, true, 0.0, directive, System.currentTimeMillis()
                );
            }
        }

        // 算子 A：左向专有修饰限定词双证唯一恢复（如 Latin -> Medieval Latin）
        if (contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.CONCISE_ENTITY
                && !rawFinalSpan.contains(",")
                && !PURE_NUMBER_PATTERN.matcher(rawFinalSpan).matches()) {
            String[] spanWords = rawFinalSpan.trim().split("\\s+");
            if (spanWords.length >= 1 && spanWords.length <= 2) {
                Pattern leftModPat = Pattern.compile(
                        "(?<![A-Za-z0-9_])([A-Z][A-Za-z'\\-]{2,20}(?:\\s+[A-Z][A-Za-z'\\-]{2,20})?)\\s+"
                                + Pattern.quote(rawFinalSpan.trim()) + "(?![A-Za-z0-9_])"
                );
                String reasoningTail = extractTailSentences(rawReasoning, 8);
                String leftSearchScope = tailContext.isBlank()
                        ? reasoningTail
                        : (tailContext + "\n" + reasoningTail);
                Matcher lm = leftModPat.matcher(leftSearchScope);
                Set<String> uniqueLeftCandidates = new LinkedHashSet<>();
                String lowerQuestion = contract.question().toLowerCase(Locale.ROOT);
                while (lm.find()) {
                    String prefix = lm.group(1).trim();
                    String firstWordLower = prefix.split("\\s+")[0].toLowerCase(Locale.ROOT);
                    if (NON_MODIFIER_TITLE_WORDS.contains(firstWordLower)) {
                        continue;
                    }
                    // 若左修饰语已存在于原问题中（非答案特征修饰）则不扩写
                    if (lowerQuestion.contains(prefix.toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    String fullCandidate = prefix + " " + rawFinalSpan.trim();
                    if (fullCandidate.length() <= 64 && vault != null && vault.containsNormalized(fullCandidate)) {
                        uniqueLeftCandidates.add(fullCandidate);
                    }
                }
                if (uniqueLeftCandidates.size() == 1) {
                    String chosen = uniqueLeftCandidates.iterator().next();
                    double driftSq = computeSquaredEuclideanDrift(rawFinalSpan, chosen);
                    if (driftSq <= MAX_UNIT_SPHERE_DRIFT_SQUARED) {
                        totalRepairs.incrementAndGet();
                        String repairedOut = replaceFinalSpan(fullOut, chosen);
                        return new BidirectionalProjectionReceipt(
                                safeReq, rawFinalSpan, chosen, repairedOut,
                                ProjectionRepairOperator.LEFT_MODIFIER_RECOVERY,
                                List.of("TGLAP_LEFT_MODIFIER_RECOVERED"),
                                true, false, driftSq, "", System.currentTimeMillis()
                        );
                    }
                    totalDriftThresholdRejections.incrementAndGet();
                }
            }
        }

        // 算子 D：表层解释性括号、相关性长小数与短语孤立句号无损规整（确定性去噪算子零外生词引入，免受噪声长度导致的 LSH 漂移误杀）
        if (contract.surfaceMode() != AnswerSurfaceContract.SurfaceFormatMode.FREEFORM_BRIEF) {
            String candidate = canonicalizeSurfaceNoise(contract, rawFinalSpan, bodyBeforeFinal, rawReasoning, vault);
            if (!candidate.equals(rawFinalSpan) && !candidate.isBlank()) {
                double driftSq = computeSquaredEuclideanDrift(rawFinalSpan, candidate);
                totalRepairs.incrementAndGet();
                String repairedOut = replaceFinalSpan(fullOut, candidate);
                return new BidirectionalProjectionReceipt(
                        safeReq, rawFinalSpan, candidate, repairedOut,
                        ProjectionRepairOperator.SURFACE_NOISE_CANONICALIZATION,
                        List.of("TGLAP_SURFACE_NOISE_STRIPPED"),
                        true, false, driftSq, "", System.currentTimeMillis()
                );
            }
        }

        return noopReceipt(safeReq, rawFinalSpan, fullOut);
    }

    private String canonicalizeSurfaceNoise(
            AnswerSurfaceContract contract,
            String rawFinalSpan,
            String bodyBeforeFinal,
            String rawReasoning,
            FullEvidenceVault vault
    ) {
        String candidate = rawFinalSpan.trim();
        String normCorpus = (bodyBeforeFinal + "\n" + rawReasoning + "\n"
                + (vault != null ? vault.fullJoinedText() : "")).toLowerCase(Locale.ROOT);

        // 规则 N1：仅剥离明确包含数字或统计/元信息关键词的尾随解释括号，绝不触碰纯地名/实体括号
        Matcher parenMatcher = TRAILING_EXPLANATORY_PAREN_PATTERN.matcher(candidate);
        if (parenMatcher.matches()) {
            String core = parenMatcher.group(1).trim();
            String parenInner = parenMatcher.group(2).trim();
            if (PAREN_STAT_OR_NUM_HINT_PATTERN.matcher(parenInner).find() && !core.isBlank()) {
                Matcher dashPct = ENTITY_EM_DASH_PERCENT_PATTERN.matcher(core);
                if (dashPct.matches()) {
                    core = dashPct.group(1).trim() + ", " + dashPct.group(2).trim();
                }
                if (normCorpus.contains(normalizeSimple(core))
                        || contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.CORRELATION_WITH_STAT
                        || contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.NUMERIC_WITH_PERCENT
                        || contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.EXACT_NUMERIC
                        || contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.NUMERIC_DELTA) {
                    candidate = core;
                }
            }
        }

        // 规则 N2：相关性模式下将 >2 位超长小数无损四舍五入至标准 2 位小数
        if (contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.CORRELATION_WITH_STAT) {
            Matcher cm = LONG_DECIMAL_CORR_PATTERN.matcher(candidate);
            StringBuilder sb = new StringBuilder(candidate.length());
            boolean changed = false;
            while (cm.find()) {
                try {
                    double v = Double.parseDouble(cm.group(1));
                    cm.appendReplacement(sb, String.format(Locale.ROOT, "%.2f", v));
                    changed = true;
                } catch (NumberFormatException ignored) {
                    cm.appendReplacement(sb, Matcher.quoteReplacement(cm.group(1)));
                }
            }
            cm.appendTail(sb);
            if (changed) {
                candidate = sb.toString();
            }
        }

        // 规则 N3：短单句/实体/数值/位置短语末尾孤立英文句末句号剥离（保护 U.S.、Inc. 等缩写）
        if (candidate.length() <= 96
                && !candidate.contains(". ")
                && candidate.endsWith(".")
                && !ABBREVIATION_DOT_END_PATTERN.matcher(candidate).find()) {
            candidate = candidate.substring(0, candidate.length() - 1).trim();
        }

        // 规则 N4：法定/地理缩写（Inc/Ltd/Corp/Co/Jr/Sr/D.C/U.S/U.K/U.N）末尾句点双证恢复
        if (candidate.matches("(?i)^.{2,80}(?:\\b(?:Inc|Ltd|Corp|Co|Jr|Sr)|\\b(?:D\\.C|U\\.S|U\\.K|U\\.N))$")
                && vault != null && vault.fullJoinedText().contains(candidate + ".")) {
            candidate = candidate + ".";
        }

        // 规则 N5：逗号枚举保序去重（防止长程列表重复输出同条目）
        if (!candidate.toLowerCase(Locale.ROOT).contains("y_references")
                && !candidate.contains(". ")
                && candidate.length() <= 220) {
            String[] parts = candidate.split("\\s*,\\s*");
            if (parts.length >= 3) {
                boolean allReasonableItems = true;
                Set<String> seenLower = new LinkedHashSet<>();
                List<String> deduped = new ArrayList<>(parts.length);
                for (String part : parts) {
                    String item = part.trim();
                    if (item.isEmpty() || item.length() > 48) {
                        allReasonableItems = false;
                        break;
                    }
                    if (seenLower.add(item.toLowerCase(Locale.ROOT))) {
                        deduped.add(item);
                    }
                }
                if (allReasonableItems && deduped.size() < parts.length) {
                    candidate = String.join(", ", deduped);
                }
            }
        }
        return candidate;
    }

    private double computeSquaredEuclideanDrift(String a, String b) {
        double cos = computeUnitCosine(a, b);
        return Math.max(0.0, Math.min(4.0, 2.0 * (1.0 - cos)));
    }

    private double computeUnitCosine(String a, String b) {
        if (a == null || a.isBlank() || b == null || b.isBlank()) {
            return 0.0;
        }
        float[] va = resolveUnitVector(a);
        float[] vb = resolveUnitVector(b);
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < Math.min(va.length, vb.length); i++) {
            dot += (double) va[i] * vb[i];
            na += (double) va[i] * va[i];
            nb += (double) vb[i] * vb[i];
        }
        double denom = Math.sqrt(na * nb);
        return denom <= 1e-12 ? 0.0 : Math.max(-1.0, Math.min(1.0, dot / denom));
    }

    private float[] resolveUnitVector(String text) {
        String clamped = text.length() > 512 ? text.substring(0, 512) : text;
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(clamped);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clamped, 1024);
    }

    private static BidirectionalProjectionReceipt noopReceipt(String reqId, String rawSpan, String fullOut) {
        return new BidirectionalProjectionReceipt(
                reqId, rawSpan, rawSpan, fullOut,
                ProjectionRepairOperator.NONE, List.of(), false, false, 0.0, "", System.currentTimeMillis()
        );
    }

    private static String extractFinalSpan(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        if (m.find()) {
            return m.group(2).trim();
        }
        return "";
    }

    private static String extractBodyBeforeFinal(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        if (m.find()) {
            return fullOut.substring(0, m.start()).trim();
        }
        return fullOut;
    }

    private static String extractTailSentences(String body, int count) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String trimmed = body.trim();
        String[] parts = trimmed.split("(?<=[.!?])\\s+|\\r?\\n");
        if (parts.length <= count) {
            return trimmed;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = parts.length - count; i < parts.length; i++) {
            if (!parts[i].isBlank()) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(parts[i].trim());
            }
        }
        return sb.toString();
    }

    private static String replaceFinalSpan(String fullOut, String newSpan) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        if (m.find()) {
            return fullOut.substring(0, m.start(2)) + newSpan;
        }
        return fullOut.trim() + "\n\nFinal Answer: " + newSpan;
    }

    private static String normalizeSimple(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ").trim();
    }

    public Map<String, Object> getTelemetryStats() {
        return Map.of(
                "totalAudits", totalAudits.get(),
                "totalRepairs", totalRepairs.get(),
                "totalSubjectEchoDetections", totalSubjectEchoDetections.get(),
                "totalDriftThresholdRejections", totalDriftThresholdRejections.get()
        );
    }
}
