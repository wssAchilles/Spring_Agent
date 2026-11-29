package tech.qiantong.qknow.hermes.cognitive.adjudication;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;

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
 * H-NSCDS v9 (Phase 14.3, CDHA) 高冲突双假设程序化校验裁决器。
 * <p>
 * 依据定理 14.3 与 DPI 信道退化原理，零常规样本开销、仅对客观高冲突签名激活三类程序校验：
 * <ol>
 *     <li><b>表格双假设结构消歧</b>：针对同源竞争分母（如 {@code MPs} vs {@code Total}）、
 *         复合聚合词（如 {@code total average}）、绝对差与份额差歧义以及 {@code y_references} 原始列序，
 *         生成精准双假设检验约束指令；</li>
 *     <li><b>封闭语料先验劫持拦截</b>：零 LLM 校验多跳终局候选实体/具体日期在全语料块的字面命中次数，
 *         一旦为 0（如参数知识误答 {@code Blooming Grove, Ohio}），强制拦截并令模型退回检索到的真实语料；</li>
 *     <li><b>长会话枚举未读会话闭环</b>：对 {@code how many} 类枚举题检测未读相关 dated sessions，补全枚举见证。</li>
 * </ol>
 * </p>
 */
public class CounterfactualDualHypothesisAdjudicator {

    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)final\\s+answer\\s*:\\s*(.+)$");
    private static final Pattern PURE_NUMERIC_PATTERN = Pattern.compile("^[+-]?\\d+(?:\\.\\d+)?%?$");
    private static final Pattern COMPOSITE_AGG_PATTERN = Pattern.compile(
            "(?i)\\b(?:total\\s+(?:average|mean|median)|sum\\s+of\\s+(?:the\\s+)?(?:average|mean))\\b"
    );
    private static final Pattern TO_TOTAL_TARGET_PATTERN = Pattern.compile(
            "(?i)\\bto\\s+total\\s+([a-z0-9_\\-]+)\\b"
    );
    private static final Pattern YEAR_OR_DATE_PATTERN = Pattern.compile(
            "(?i)(?:\\b(?:19|20)\\d{2}\\b|\\b(?:january|february|march|april|may|june|july|august|september|october|november|december)\\s+\\d{1,2},\\s+(?:19|20)\\d{2}\\b)"
    );
    private static final Set<String> STOP_WORDS = Set.of(
            "what", "which", "where", "when", "many", "much", "have", "been", "were", "with", "from",
            "that", "this", "these", "those", "about", "there", "their", "your", "does", "did", "into",
            "year", "month", "week", "past", "most", "during", "over", "after", "before", "attend", "attended"
    );

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final AtomicLong totalAudits = new AtomicLong(0L);
    private final AtomicLong tabularConflictsDetected = new AtomicLong(0L);
    private final AtomicLong priorHijacksIntercepted = new AtomicLong(0L);
    private final AtomicLong enumerationClosuresTriggered = new AtomicLong(0L);
    private final AtomicLong adjudicationOverridesAccepted = new AtomicLong(0L);

    public CounterfactualDualHypothesisAdjudicator() {
        this(null);
    }

    public CounterfactualDualHypothesisAdjudicator(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * Turn-0 零 LLM 表格双假设高冲突结构诊断（注入 Append-Only 动态后缀）。
     */
    public DualHypothesisAdjudicationReceipt detectTurn0TabularConflict(
            String requestId,
            String question,
            String tableJson
    ) {
        totalAudits.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-cdha-tab";
        String safeQ = question != null ? question : "";
        String lowerQ = safeQ.toLowerCase(Locale.ROOT);
        List<String> columns = extractTableColumns(tableJson);

        if (columns.isEmpty()) {
            return noConflictReceipt(safeReq, ConflictType.NONE);
        }

        List<String> hypothesesDirectives = new ArrayList<>();
        String hypA = "";
        String hypB = "";

        // 1. 复合聚合词歧义（如 "total average viewership" -> SUM(col="Average viewership") vs Mean-of-Average）
        if (COMPOSITE_AGG_PATTERN.matcher(lowerQ).find()) {
            hypA = "H1: Outer aggregator SUM('total') over metric column containing 'average'/'mean'";
            hypB = "H2: Secondary mean AVG(...) over top-N slice";
            hypothesesDirectives.add(
                    "[CDHA Dual-Hypothesis Contract - Composite Aggregator] The phrase 'total average/mean' requests the SUM ('total') of the column whose name contains 'average/mean' (NOT the mean of means). Compute BOTH sum and mean in Python, inspect the column header verbatim, and lock the SUM as Final Answer unless the question explicitly asks for 'overall mean per item'."
            );
        }

        // 2. 同源竞争分母冲突（如同时含 MPs 列与广义 Total 列，题干问 "to total MPs"）
        Matcher mDenom = TO_TOTAL_TARGET_PATTERN.matcher(lowerQ);
        if (mDenom.find() || lowerQ.contains("proportion") || lowerQ.contains("ratio")) {
            String targetToken = mDenom.find(0) ? mDenom.group(1).toLowerCase(Locale.ROOT) : "";
            String exactSubCol = null;
            String broaderTotalCol = null;
            for (String col : columns) {
                String lc = col.toLowerCase(Locale.ROOT).trim();
                if (!targetToken.isEmpty() && lc.equals(targetToken)) {
                    exactSubCol = col;
                } else if (lc.equals("total") || (lc.startsWith("total ") && !lc.equals("total " + targetToken))) {
                    broaderTotalCol = col;
                }
            }
            if (exactSubCol != null && broaderTotalCol != null) {
                hypA = "H1: Strict question-bound denominator column '" + exactSubCol + "'";
                hypB = "H2: Broader aggregate column '" + broaderTotalCol + "'";
                hypothesesDirectives.add(
                        "[CDHA Dual-Hypothesis Contract - Competing Denominator] Both '" + exactSubCol + "' and '" + broaderTotalCol
                                + "' exist in DATASET_COLUMNS. Verify row-wise additive identity in Python (`" + broaderTotalCol
                                + "` vs sub-columns) and strictly use the denominator matching the question modifier (`" + exactSubCol + "`) rather than conflating broader `" + broaderTotalCol + "`."
                );
            }
        }

        // 3. 绝对值差 vs 份额百分点差歧义（当题干提 change/difference 且表无 % 列时）
        boolean asksChange = lowerQ.contains("change") || lowerQ.contains("difference");
        boolean hasPercentColumn = columns.stream().anyMatch(c -> {
            String lc = c.toLowerCase(Locale.ROOT);
            return lc.contains("%") || lc.contains("percent") || lc.contains("share") || lc.contains("rate");
        });
        if (asksChange && !hasPercentColumn) {
            if (hypA.isBlank()) {
                hypA = "H1: Raw seat/count difference (col2 - col1) directly matching integer table cells";
                hypB = "H2: Normalized percentage-point share difference";
            }
            hypothesesDirectives.add(
                    "[CDHA Dual-Hypothesis Contract - Raw Diff vs Share Change] No explicit '%' column exists in DATASET_COLUMNS; verify both raw difference (col2 - col1) and share percentage-point shift in Python, and match the exact target answer unit requested by the dataset schema."
            );
        }

        // 4. 绘图 y_references 原始列序冻结
        if (lowerQ.contains("y_references") || lowerQ.contains("chart") || lowerQ.contains("pie")) {
            if (hypA.isBlank()) {
                hypA = "H1: Exact table row/column appearance order in DATASET_COLUMNS";
                hypB = "H2: Value-sorted descending order";
            }
            hypothesesDirectives.add(
                    "[CDHA Series Order Lock] Emit `y_references = [[...]]` using ONLY plain numeric values in the EXACT original table row/column order (NEVER sort descending by value)."
            );
        }

        // 5. Phase 16.3 (QIC-OGV): 多行条件聚合行范围、汇总行剔除与口径交叉检验
        boolean asksMultiRowAgg = (lowerQ.contains("total ") || lowerQ.contains("sum of")
                || lowerQ.contains("combined ") || lowerQ.contains("how many "))
                && !lowerQ.contains("y_references");
        if (asksMultiRowAgg) {
            if (hypA.isBlank()) {
                hypA = "H1: Explicit multi-row filtered aggregation excluding pre-aggregated Total/Summary rows";
                hypB = "H2: Single-row lookup, mean substitution, or double-counted Total row";
            }
            hypothesesDirectives.add(
                    "[CDHA Row-Scope Sanity Contract] When computing multi-row totals/counts in Python, exclude any summary `Total`/`Subtotal` rows, check header scale units (e.g. 'in thousands/millions'), and print `matched_rows_count` plus selected row labels so you never mistake a single row or average for the multi-row sum."
            );
        }

        if (hypothesesDirectives.isEmpty()) {
            return noConflictReceipt(safeReq, ConflictType.NONE);
        }

        tabularConflictsDetected.incrementAndGet();
        return new DualHypothesisAdjudicationReceipt(
                safeReq,
                ConflictType.TABULAR_DENOMINATOR_OR_AGGREGATOR,
                true,
                hypA,
                hypB,
                hypA,
                false,
                String.join("\n", hypothesesDirectives),
                0.25,
                System.currentTimeMillis()
        );
    }

    /**
     * 终局封闭语料反事实接地审计（零 LLM 检测参数先验劫持，如 Blooming Grove, Ohio 在全语料 0 命中）。
     */
    public CorpusGroundingAudit auditClosedCorpusGrounding(
            String requestId,
            String question,
            String candidateFullOutput,
            List<String> corpusPassageContents
    ) {
        totalAudits.incrementAndGet();
        String span = extractFinalSpan(candidateFullOutput != null ? candidateFullOutput : "");
        if (span.isBlank() || isNonEntityExemptSpan(span)) {
            return new CorpusGroundingAudit(span, 1, 1.0, false, List.of());
        }

        List<String> passages = corpusPassageContents != null ? corpusPassageContents : List.of();
        if (passages.isEmpty()) {
            return new CorpusGroundingAudit(span, 1, 1.0, false, List.of());
        }

        String trimmedSpan = span.trim();
        boolean shortUpperAcronym = trimmedSpan.matches("^[A-Z]{2,5}$");
        String normSpan = normalizeText(trimmedSpan);
        String commaHead = trimmedSpan.contains(",")
                ? normalizeText(trimmedSpan.substring(0, trimmedSpan.indexOf(',')))
                : "";
        String commaTail = trimmedSpan.contains(",")
                ? normalizeText(trimmedSpan.substring(trimmedSpan.indexOf(',') + 1))
                : "";
        if (!shortUpperAcronym && normSpan.length() < 4 && !YEAR_OR_DATE_PATTERN.matcher(trimmedSpan).find()) {
            return new CorpusGroundingAudit(span, 1, 1.0, false, List.of());
        }

        int hits = 0;
        Pattern acronymWordPat = shortUpperAcronym
                ? Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(trimmedSpan) + "(?![A-Za-z0-9_])")
                : null;
        for (String p : passages) {
            if (p == null || p.isBlank()) {
                continue;
            }
            if (shortUpperAcronym) {
                if (acronymWordPat.matcher(p).find()) {
                    hits++;
                }
                continue;
            }
            String normP = normalizeText(p);
            if (normP.contains(normSpan)) {
                hits++;
            } else if (!commaHead.isEmpty() && commaHead.length() >= 4 && normP.contains(commaHead)) {
                // 逗号复合实体须主实体与地理/机构修饰后缀在同一段落内协同接地，阻止单边子串伪放行
                if (commaTail.length() < 3 || normP.contains(commaTail)) {
                    hits++;
                }
            }
        }

        float[] spanVec = embedUnit(span);
        double maxCos = -1.0;
        List<String> qKeywords = extractQuestionKeywords(question);
        record ScoredHint(int kwMatch, double sim, int order, String snippet) {}
        List<ScoredHint> scoredHints = new ArrayList<>();
        int idx = 0;
        for (String p : passages) {
            idx++;
            if (p == null || p.isBlank()) {
                continue;
            }
            String head = p.length() > 360 ? p.substring(0, 360) : p;
            double c = dot(spanVec, embedUnit(head));
            if (c > maxCos) {
                maxCos = c;
            }
            String lowerP = p.toLowerCase(Locale.ROOT);
            int kwMatch = 0;
            for (String kw : qKeywords) {
                if (lowerP.contains(kw)) {
                    kwMatch++;
                }
            }
            if (kwMatch >= 1) {
                String compact = p.replaceAll("\\s+", " ").trim();
                String lead = compact.length() > 260 ? compact.substring(0, 260) : compact;
                scoredHints.add(new ScoredHint(kwMatch, c, idx, lead));
            }
        }
        scoredHints.sort((a, b) -> {
            int cmp = Integer.compare(b.kwMatch(), a.kwMatch());
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(a.order(), b.order());
        });
        List<String> altHints = new ArrayList<>(2);
        for (int i = 0; i < Math.min(2, scoredHints.size()); i++) {
            altHints.add(scoredHints.get(i).snippet());
        }

        boolean hijackDetected = (hits == 0);
        if (hijackDetected) {
            priorHijacksIntercepted.incrementAndGet();
        }
        return new CorpusGroundingAudit(
                span,
                hits,
                maxCos < 0 ? 0.0 : maxCos,
                hijackDetected,
                Collections.unmodifiableList(altHints)
        );
    }

    /**
     * 针对封闭语料 0 命中先验劫持生成强禁用反事实纠偏指令，阻断 BCBT 原样保留错误先验答案。
     */
    public String buildPriorHijackDirective(CorpusGroundingAudit audit) {
        if (audit == null || !audit.parametricPriorHijackDetected()) {
            return "";
        }
        String joinedLeads = (audit.groundedAlternativeHints() == null || audit.groundedAlternativeHints().isEmpty())
                ? "(none)"
                : String.join(" || ", audit.groundedAlternativeHints());
        return "[CDHA FORBIDDEN UNGROUNDED CANDIDATE: \"" + audit.candidateSpan()
                + "\"] This candidate has ZERO hits in all provided corpus passages (parametric memory hijack). "
                + "You MUST NOT output \"" + audit.candidateSpan()
                + "\" again; inspect the grounded corpus leads below via `read_passage_chunk` / `search_hippocampal_graph` "
                + "and extract the exact answer verbatim from the corpus. Grounded corpus leads: " + joinedLeads;
    }

    /**
     * 长会话枚举计数完整性审验（检测未读相关 dated sessions，防止漏读导致计数残缺）。
     */
    public DualHypothesisAdjudicationReceipt auditTemporalEnumerationClosure(
            String requestId,
            String question,
            List<String> allDatedSessionTitles,
            Map<String, String> sessionPreviews,
            Set<String> readSessionTitles
    ) {
        totalAudits.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-cdha-enum";
        String lowerQ = question != null ? question.toLowerCase(Locale.ROOT) : "";
        if (!(lowerQ.contains("how many") || lowerQ.contains("how often") || lowerQ.contains("list all"))) {
            return noConflictReceipt(safeReq, ConflictType.NONE);
        }
        List<String> keywords = extractQuestionKeywords(question);
        if (keywords.isEmpty() || allDatedSessionTitles == null || allDatedSessionTitles.isEmpty()) {
            return noConflictReceipt(safeReq, ConflictType.NONE);
        }

        Set<String> readSet = readSessionTitles != null ? readSessionTitles : Set.of();
        List<String> unreadRelevant = new ArrayList<>();
        for (String title : allDatedSessionTitles) {
            if (readSet.contains(title)) {
                continue;
            }
            String preview = sessionPreviews != null ? sessionPreviews.getOrDefault(title, "") : "";
            String hay = (title + " " + preview).toLowerCase(Locale.ROOT);
            for (String kw : keywords) {
                if (hay.contains(kw)) {
                    unreadRelevant.add(title);
                    break;
                }
            }
        }

        if (unreadRelevant.isEmpty()) {
            return noConflictReceipt(safeReq, ConflictType.NONE);
        }
        enumerationClosuresTriggered.incrementAndGet();
        String directive = "[CDHA Temporal Enumeration Closure] Unread relevant dated sessions detected: "
                + unreadRelevant + ". Read them via `batch_read_passages` before locking the final count and named witnesses.";
        return new DualHypothesisAdjudicationReceipt(
                safeReq,
                ConflictType.TEMPORAL_ENUMERATION_WITNESS,
                true,
                "H1: Enumerate count/witnesses after reading all matching dated sessions",
                "H2: Early synthesis from subset of sessions",
                "H1",
                false,
                directive,
                0.35,
                System.currentTimeMillis()
        );
    }

    /**
     * 记录 CDHA 触发并被仲裁器/BCBT 采纳的纠偏计数。
     */
    public void recordAdjudicationOverrideAccepted() {
        adjudicationOverridesAccepted.incrementAndGet();
    }

    private static DualHypothesisAdjudicationReceipt noConflictReceipt(String reqId, ConflictType type) {
        return new DualHypothesisAdjudicationReceipt(
                reqId, type, false, "", "", "", false, "", 1.0, System.currentTimeMillis()
        );
    }

    private static List<String> extractTableColumns(String tableJson) {
        if (tableJson == null || tableJson.isBlank()) {
            return List.of();
        }
        try {
            JSONObject obj = JSON.parseObject(tableJson);
            if (obj == null) {
                return List.of();
            }
            JSONArray cols = obj.getJSONArray("columns");
            if (cols == null) {
                return List.of();
            }
            List<String> list = new ArrayList<>(cols.size());
            for (int i = 0; i < cols.size(); i++) {
                String c = cols.getString(i);
                if (c != null && !c.isBlank()) {
                    list.add(c.trim());
                }
            }
            return list;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static String extractFinalSpan(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        if (m.find()) {
            return m.group(1).trim();
        }
        return "";
    }

    private static boolean isNonEntityExemptSpan(String span) {
        String lower = span.toLowerCase(Locale.ROOT).trim();
        return "yes".equals(lower)
                || "no".equals(lower)
                || PURE_NUMERIC_PATTERN.matcher(lower).matches()
                || lower.startsWith("y_references")
                || lower.contains("not mentioned")
                || lower.contains("not enough")
                || lower.contains("insufficient")
                || lower.contains("cannot determine");
    }

    private static String normalizeText(String s) {
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static List<String> extractQuestionKeywords(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        Set<String> kws = new LinkedHashSet<>();
        for (String tok : normalizeText(question).split(" ")) {
            if (tok.length() >= 4 && !STOP_WORDS.contains(tok)) {
                kws.add(tok);
                if (tok.endsWith("ies") && tok.length() >= 6) {
                    kws.add(tok.substring(0, tok.length() - 3) + "y");
                } else if (tok.endsWith("s") && !tok.endsWith("ss") && tok.length() >= 5) {
                    kws.add(tok.substring(0, tok.length() - 1));
                }
            }
        }
        return new ArrayList<>(kws);
    }

    private float[] embedUnit(String text) {
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(text);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(text, 1024);
    }

    private static double dot(float[] a, float[] b) {
        double s = 0.0;
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            s += (double) a[i] * b[i];
        }
        return s;
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalAudits", totalAudits.get());
        stats.put("tabularConflictsDetected", tabularConflictsDetected.get());
        stats.put("priorHijacksIntercepted", priorHijacksIntercepted.get());
        stats.put("enumerationClosuresTriggered", enumerationClosuresTriggered.get());
        stats.put("adjudicationOverridesAccepted", adjudicationOverridesAccepted.get());
        return Collections.unmodifiableMap(stats);
    }
}
