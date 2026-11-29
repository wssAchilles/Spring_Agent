package tech.qiantong.qknow.hermes.cognitive.projection;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;

import java.util.ArrayList;
import java.util.Collections;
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
 * H-NSCDS v13 (Phase 18.2, QCA-PG) 问句条件表层无损差集投影与后置幂等守卫（定理 18.2）。
 * <p>
 * 面向多跳与问答收口阶段解决四类表层失配，同时支持主通道与 BCBT 采纳后置幂等重投影：
 * <ol>
 *     <li><b>Q1 问句容器前缀差集（QCED）</b>：剥离已被问句显式锚定的容器前缀（如 {@code <Award/Container> for <SubSpan>} $\to$ {@code <SubSpan>}）；</li>
 *     <li><b>Q2 多段法定缩写末句点双证恢复</b>：统一守护 {@code D.C.} / {@code U.S.} / {@code U.K.} / {@code Inc.} / {@code Ltd.} 等尾部句点；</li>
 *     <li><b>Q3 跨段地理正式全称保守唯一闭合</b>：地理问句在全量证据库存在唯一 {@code <City>, <Country>} 双证全称且超球面漂移受控时执行闭合；</li>
 *     <li><b>Q4 精确日期多竞争年份事件窗口消歧</b>：针对裸月份，按问句核心事件词同窗（±180 chars）共现或现时态最新届原则完成双证日历闭合。</li>
 * </ol>
 * </p>
 */
public class QuestionConditionedProjectionGuard {

    public static final double MAX_UNIT_SPHERE_DRIFT_SQUARED = 0.85;

    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)(final\\s+answer\\s*:\\s*)(.+)$");
    private static final Pattern CONTAINER_SLOT_QUERY_PATTERN = Pattern.compile(
            "(?i)\\b(?:in\\s+what|which|what)\\s+(?:category|categories|division|section|branch|class|tier|award|prize|honou?r|discipline)\\b"
    );
    private static final Pattern CONTAINER_SPAN_PATTERN = Pattern.compile(
            "^([A-Z][^,.;:]{3,65}?)\\s+(?:for|of|in)\\s+([A-Z][^,.;:]{2,70})$"
    );
    private static final Pattern MISSING_ABBR_DOT_PATTERN = Pattern.compile(
            "(?i)^(.{1,80}?(?:\\b(?:Inc|Ltd|Corp|Co|Jr|Sr)|\\b(?:D\\.C|U\\.S|U\\.K|U\\.N)))$"
    );
    private static final Pattern GEO_LOCATION_QUERY_PATTERN = Pattern.compile(
            "(?i)\\b(?:where\\s+(?:was|were|is|are|did)|what\\s+(?:city|place|location|town)|which\\s+city|located\\s+in|held\\s+in|hosted)\\b"
    );
    private static final Pattern BARE_MONTH_PATTERN = Pattern.compile(
            "^(january|february|march|april|may|june|july|august|september|october|november|december)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern EXACT_MONTH_DATE_PATTERN = Pattern.compile(
            "(?i)\\b(january|february|march|april|may|june|july|august|september|october|november|december)\\s+(\\d{1,2}),\\s+((?:18|19|20)\\d{2})\\b"
    );
    private static final Set<String> EVENT_STOP_WORDS = Set.of(
            "when", "what", "which", "where", "whose", "whom", "that", "this", "these", "those",
            "with", "from", "into", "about", "most", "played", "proceed", "member", "league",
            "year", "years", "date", "month", "time", "held", "occurred", "took", "place"
    );

    public record QuestionConditionedProjectionReceipt(
            String requestId,
            String rawFinalSpan,
            String projectedFinalSpan,
            String repairedFullOutput,
            String appliedOperator,
            List<String> defectCodes,
            boolean dualGroundedInVault,
            double unitSphereDriftSquared,
            boolean postBcbtPass,
            long auditedAtMs
    ) {
        public QuestionConditionedProjectionReceipt {
            requestId = requestId != null ? requestId : "";
            rawFinalSpan = rawFinalSpan != null ? rawFinalSpan : "";
            projectedFinalSpan = projectedFinalSpan != null ? projectedFinalSpan : rawFinalSpan;
            repairedFullOutput = repairedFullOutput != null ? repairedFullOutput : "";
            appliedOperator = appliedOperator != null ? appliedOperator : "NONE";
            defectCodes = List.copyOf(Objects.requireNonNullElse(defectCodes, List.of()));
        }

        public boolean repaired() {
            return !"NONE".equals(appliedOperator) && !projectedFinalSpan.equals(rawFinalSpan);
        }
    }

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final AtomicLong totalProjections = new AtomicLong(0L);
    private final AtomicLong totalContainerSubtractions = new AtomicLong(0L);
    private final AtomicLong totalAbbrDotRestores = new AtomicLong(0L);
    private final AtomicLong totalFullFormClosures = new AtomicLong(0L);
    private final AtomicLong totalEventDateDisambiguations = new AtomicLong(0L);

    public QuestionConditionedProjectionGuard() {
        this(null);
    }

    public QuestionConditionedProjectionGuard(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * 执行问句条件无损差集投影（满足幂等律 \Pi(\Pi(y)) == \Pi(y)，可用于主通道与 BCBT 后置重投影）。
     */
    public QuestionConditionedProjectionReceipt projectQuestionConditioned(
            String requestId,
            AnswerSurfaceContract contract,
            String candidateFullOutput,
            String reasoningText,
            FullEvidenceVault vault,
            boolean postBcbtPass
    ) {
        totalProjections.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-qcapg";
        String fullOut = candidateFullOutput != null ? candidateFullOutput : "";
        String rawFinalSpan = extractFinalSpan(fullOut);

        if (contract == null || rawFinalSpan.isBlank()
                || contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.BOOLEAN_YES_NO
                || contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.SERIES_Y_REFERENCES
                || rawFinalSpan.toLowerCase(Locale.ROOT).contains("y_references")) {
            return noop(safeReq, rawFinalSpan, fullOut, postBcbtPass);
        }

        String qLower = contract.question().toLowerCase(Locale.ROOT);
        String bodyBefore = extractBodyBeforeFinal(fullOut);
        String combinedVaultText = vault != null ? vault.fullJoinedText() : "";

        // 算子 Q1：问句容器前缀差集（QCED）
        if (contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.CONCISE_ENTITY
                && CONTAINER_SLOT_QUERY_PATTERN.matcher(qLower).find()) {
            Matcher cm = CONTAINER_SPAN_PATTERN.matcher(rawFinalSpan.trim());
            if (cm.matches()) {
                String containerPrefix = cm.group(1).trim();
                String subSpan = cm.group(2).trim();
                if (sharesAtLeastTwoContentWords(containerPrefix, contract.question())
                        && vault != null && vault.containsNormalized(subSpan)) {
                    double driftSq = computeSquaredEuclideanDrift(rawFinalSpan, subSpan);
                    if (driftSq <= MAX_UNIT_SPHERE_DRIFT_SQUARED) {
                        totalContainerSubtractions.incrementAndGet();
                        String repairedOut = replaceFinalSpan(fullOut, subSpan);
                        return new QuestionConditionedProjectionReceipt(
                                safeReq, rawFinalSpan, subSpan, repairedOut,
                                "CONTAINER_PREFIX_SUBTRACTION",
                                List.of("QCAPG_CONTAINER_PREFIX_SUBTRACTED"),
                                true, driftSq, postBcbtPass, System.currentTimeMillis()
                        );
                    }
                }
            }
        }

        // 算子 Q2：多段法定/地理缩写末尾句点双证恢复（D.C. / U.S. / Inc. 等）
        if (!rawFinalSpan.endsWith(".")
                && MISSING_ABBR_DOT_PATTERN.matcher(rawFinalSpan.trim()).matches()
                && !combinedVaultText.isBlank()) {
            String candidateWithDot = rawFinalSpan.trim() + ".";
            if (containsCaseInsensitiveLiteral(combinedVaultText, candidateWithDot)) {
                totalAbbrDotRestores.incrementAndGet();
                String repairedOut = replaceFinalSpan(fullOut, candidateWithDot);
                return new QuestionConditionedProjectionReceipt(
                        safeReq, rawFinalSpan, candidateWithDot, repairedOut,
                        "ABBR_DOT_RESTORE",
                        List.of("QCAPG_ABBR_DOT_RESTORED"),
                        true, 0.0, postBcbtPass, System.currentTimeMillis()
                );
            }
        }

        // 算子 Q3：跨段地理/正式全称保守唯一闭合（<City> -> <City>, <Country/State>）
        if (contract.surfaceMode() == AnswerSurfaceContract.SurfaceFormatMode.CONCISE_ENTITY
                && !rawFinalSpan.contains(",")
                && GEO_LOCATION_QUERY_PATTERN.matcher(qLower).find()) {
            String[] words = rawFinalSpan.trim().split("\\s+");
            if (words.length >= 1 && words.length <= 2) {
                Pattern geoQualPat = Pattern.compile(
                        "(?<![A-Za-z0-9_])(" + Pattern.quote(rawFinalSpan.trim())
                                + ",\\s+[A-Z][A-Za-z'\\-]{2,24}(?:\\s+[A-Z][A-Za-z'\\-]{2,18})?)(?![A-Za-z0-9_])"
                );
                String searchScope = bodyBefore + "\n" + (reasoningText != null ? reasoningText : "") + "\n" + combinedVaultText;
                Matcher gm = geoQualPat.matcher(searchScope);
                Set<String> uniqueGeoForms = new LinkedHashSet<>();
                while (gm.find()) {
                    String fullGeo = gm.group(1).trim();
                    String suffix = fullGeo.substring(rawFinalSpan.trim().length() + 1).trim().toLowerCase(Locale.ROOT);
                    if (!qLower.contains(suffix) && vault != null && vault.containsNormalized(fullGeo)) {
                        uniqueGeoForms.add(fullGeo);
                    }
                }
                if (uniqueGeoForms.size() == 1) {
                    String chosenGeo = uniqueGeoForms.iterator().next();
                    double driftSq = computeSquaredEuclideanDrift(rawFinalSpan, chosenGeo);
                    if (driftSq <= MAX_UNIT_SPHERE_DRIFT_SQUARED) {
                        totalFullFormClosures.incrementAndGet();
                        String repairedOut = replaceFinalSpan(fullOut, chosenGeo);
                        return new QuestionConditionedProjectionReceipt(
                                safeReq, rawFinalSpan, chosenGeo, repairedOut,
                                "FULL_FORM_CLOSURE",
                                List.of("QCAPG_CANONICAL_FULL_FORM_CLOSED"),
                                true, driftSq, postBcbtPass, System.currentTimeMillis()
                        );
                    }
                }
            }
        }

        // 算子 Q4：精确日期多竞争年份事件共现窗口消歧与现时态最新届闭合
        if (contract.requiresExactCalendarDate() && BARE_MONTH_PATTERN.matcher(rawFinalSpan.trim()).matches()) {
            String targetMonth = rawFinalSpan.trim().toLowerCase(Locale.ROOT);
            String corpus = !combinedVaultText.isBlank()
                    ? combinedVaultText
                    : (bodyBefore + "\n" + (reasoningText != null ? reasoningText : ""));
            List<DateCandidate> candidates = collectDateCandidates(corpus, targetMonth, extractEventKeywords(contract.question()));
            String chosenDate = selectBestEventDate(candidates, qLower);
            if (!chosenDate.isBlank()) {
                double driftSq = computeSquaredEuclideanDrift(rawFinalSpan, chosenDate);
                totalEventDateDisambiguations.incrementAndGet();
                String repairedOut = replaceFinalSpan(fullOut, chosenDate);
                return new QuestionConditionedProjectionReceipt(
                        safeReq, rawFinalSpan, chosenDate, repairedOut,
                        "EVENT_WINDOW_DATE_DISAMBIGUATION",
                        List.of("QCAPG_EVENT_DATE_DISAMBIGUATED"),
                        true, driftSq, postBcbtPass, System.currentTimeMillis()
                );
            }
        }

        return noop(safeReq, rawFinalSpan, fullOut, postBcbtPass);
    }

    private record DateCandidate(String canonicalDate, int year, int eventCooccurrenceScore) {}

    private static List<DateCandidate> collectDateCandidates(
            String corpus,
            String targetMonthLower,
            Set<String> eventKeywords
    ) {
        if (corpus == null || corpus.isBlank()) {
            return List.of();
        }
        String corpusLower = corpus.toLowerCase(Locale.ROOT);
        Matcher m = EXACT_MONTH_DATE_PATTERN.matcher(corpus);
        Map<String, DateCandidate> bestByDate = new LinkedHashMap<>();
        while (m.find()) {
            if (!m.group(1).toLowerCase(Locale.ROOT).equals(targetMonthLower)) {
                continue;
            }
            String canon = capitalize(m.group(1)) + " " + m.group(2) + ", " + m.group(3);
            int year = Integer.parseInt(m.group(3));
            int ws = Math.max(0, m.start() - 180);
            int we = Math.min(corpusLower.length(), m.end() + 180);
            String window = corpusLower.substring(ws, we);
            int cooc = 0;
            for (String kw : eventKeywords) {
                if (window.contains(kw)) {
                    cooc++;
                }
            }
            DateCandidate prev = bestByDate.get(canon);
            if (prev == null || cooc > prev.eventCooccurrenceScore()) {
                bestByDate.put(canon, new DateCandidate(canon, year, cooc));
            }
        }
        return new ArrayList<>(bestByDate.values());
    }

    private static String selectBestEventDate(List<DateCandidate> candidates, String qLower) {
        if (candidates.isEmpty()) {
            return "";
        }
        if (candidates.size() == 1) {
            return candidates.get(0).canonicalDate();
        }
        int maxCooc = candidates.stream().mapToInt(DateCandidate::eventCooccurrenceScore).max().orElse(0);
        List<DateCandidate> topCooc = candidates.stream()
                .filter(c -> c.eventCooccurrenceScore() == maxCooc)
                .toList();
        if (topCooc.size() == 1 && maxCooc >= 1) {
            return topCooc.get(0).canonicalDate();
        }
        // 一般现在时 ("when is ...") 对连续多届周期事件选取最新届次年份
        if (qLower.contains("when is ") && !topCooc.isEmpty()) {
            DateCandidate latest = topCooc.get(0);
            for (DateCandidate c : topCooc) {
                if (c.year() > latest.year()) {
                    latest = c;
                }
            }
            return latest.canonicalDate();
        }
        return "";
    }

    private static Set<String> extractEventKeywords(String question) {
        Set<String> kws = new LinkedHashSet<>();
        for (String tok : question.toLowerCase(Locale.ROOT).split("[^a-z0-9\\-]+")) {
            if (tok.length() >= 4 && !EVENT_STOP_WORDS.contains(tok)) {
                kws.add(tok);
            }
        }
        return kws;
    }

    private static boolean sharesAtLeastTwoContentWords(String prefix, String question) {
        String qLower = question.toLowerCase(Locale.ROOT);
        int hits = 0;
        for (String tok : prefix.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (tok.length() >= 4 && qLower.contains(tok)) {
                hits++;
            }
        }
        return hits >= 2;
    }

    private static boolean containsCaseInsensitiveLiteral(String corpus, String literal) {
        return corpus.toLowerCase(Locale.ROOT).contains(literal.toLowerCase(Locale.ROOT));
    }

    private double computeSquaredEuclideanDrift(String a, String b) {
        float[] va = resolveUnit(a);
        float[] vb = resolveUnit(b);
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < Math.min(va.length, vb.length); i++) {
            dot += (double) va[i] * vb[i];
            na += (double) va[i] * va[i];
            nb += (double) vb[i] * vb[i];
        }
        double denom = Math.sqrt(na * nb);
        double cos = denom <= 1e-12 ? 0.0 : Math.max(-1.0, Math.min(1.0, dot / denom));
        return Math.max(0.0, Math.min(4.0, 2.0 * (1.0 - cos)));
    }

    private float[] resolveUnit(String text) {
        String clamped = text.length() > 512 ? text.substring(0, 512) : text;
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(clamped);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clamped, 1024);
    }

    private static QuestionConditionedProjectionReceipt noop(
            String reqId, String rawSpan, String fullOut, boolean postBcbt
    ) {
        return new QuestionConditionedProjectionReceipt(
                reqId, rawSpan, rawSpan, fullOut, "NONE", List.of(),
                true, 0.0, postBcbt, System.currentTimeMillis()
        );
    }

    private static String extractFinalSpan(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        return m.find() ? m.group(2).trim() : "";
    }

    private static String extractBodyBeforeFinal(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        return m.find() ? fullOut.substring(0, m.start()).trim() : fullOut.trim();
    }

    private static String replaceFinalSpan(String fullOut, String replacement) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        if (m.find()) {
            return fullOut.substring(0, m.start(2)) + replacement.trim();
        }
        return "Final Answer: " + replacement.trim();
    }

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.ROOT);
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalProjections", totalProjections.get());
        stats.put("totalContainerSubtractions", totalContainerSubtractions.get());
        stats.put("totalAbbrDotRestores", totalAbbrDotRestores.get());
        stats.put("totalFullFormClosures", totalFullFormClosures.get());
        stats.put("totalEventDateDisambiguations", totalEventDateDisambiguations.get());
        return Collections.unmodifiableMap(stats);
    }
}
