package tech.qiantong.qknow.hermes.cognitive.adjudication;

import tech.qiantong.qknow.hermes.cognitive.projection.AnswerSurfaceContract;
import tech.qiantong.qknow.hermes.cognitive.projection.FullEvidenceVault;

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
 * H-NSCDS v12 (Phase 17.3, CAS-PC) 子句触发短语锚定、隐式嵌套主语-表语槽位守卫与日期精度闭合引擎（定理 17.3）。
 * <p>
 * 解决三类多跳嵌套问句终极突破断层：
 * <ol>
 *     <li><b>子句精确触发短语与年代-角色联合锚定</b>：抽取多词限定短语（如 {@code republican ascendancy}）与年代-角色联合约束
 *         （如 {@code 1920's} + {@code president} + {@code election}），驱动 {@code H-PMSE} 与 {@code QIC-OGV} 配额保送支撑段；</li>
 *     <li><b>隐式嵌套主语-表语槽位守卫</b>：泛化覆盖无 {@code as} 的英语双宾语结构（如
 *         {@code What did Bloomberg name the country formerly known as ...?}），识别中间主语回声并双证提取真实表语称号；</li>
 *     <li><b>日期精度闭合与竞争年份触发</b>：检测精确日期问句退缩为孤立裸月份，唯一精确日期直接右向闭合，多竞争年份触发硬缺陷重标。</li>
 * </ol>
 * </p>
 */
public class ClauseAnchoredSlotAndPrecisionGuard {

    private static final Pattern DECADE_OR_YEAR_PATTERN = Pattern.compile("\\b((?:18|19|20)\\d{2})'?s?\\b");
    private static final Pattern NESTED_NAME_OBJECT_QUERY_PATTERN = Pattern.compile(
            "(?i)what\\s+(?:did|does|is|was)\\s+([A-Za-z][A-Za-z0-9'&\\-]{1,35}(?:\\s+[A-Z][A-Za-z0-9'&\\-]{1,20})?)\\s+"
                    + "(name|call|label|rank|designate|describe|recognize)\\s+(?:the\\s+)?([^?.!]{6,160}?)(?:\\s+as\\b|\\?|$)"
    );
    private static final Pattern PREDICATE_NO_OR_WITH_AS_PATTERN = Pattern.compile(
            "(?i)\\b(?:named|ranked|described|designated|called|labeled|recognized)\\s+"
                    + "(?:(?:by\\s+[a-zA-Z\\s'\\-]{2,40}?\\s+as|it\\s+(?:as\\s+)?|them\\s+(?:as\\s+)?|the\\s+country\\s+(?:as\\s+)?|[A-Z][A-Za-z'\\-]{1,35}\\s+(?:as\\s+)?|as\\s+))?"
                    + "(?-i:the\\s+)?([^.,;\\n]{5,90})"
    );
    private static final Pattern BARE_MONTH_PATTERN = Pattern.compile(
            "^(january|february|march|april|may|june|july|august|september|october|november|december)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern EXACT_MONTH_DATE_PATTERN = Pattern.compile(
            "(?i)\\b(january|february|march|april|may|june|july|august|september|october|november|december)\\s+(\\d{1,2}),\\s+((?:18|19|20)\\d{2})\\b"
    );
    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)(final\\s+answer\\s*:\\s*)(.+)$");

    private static final Set<String> CLAUSE_STOP_WORDS = Set.of(
            "what", "which", "where", "when", "who", "whom", "whose", "with", "from", "that", "this",
            "these", "those", "have", "been", "were", "does", "did", "was", "are", "the", "and",
            "for", "into", "about", "known", "called", "named", "most", "took", "their", "place",
            "birth", "began", "year", "years", "country", "region", "league", "member", "game"
    );
    private static final Set<String> ROLE_AND_DOMAIN_KEYWORDS = Set.of(
            "president", "election", "presidential", "party", "ascendancy", "republican", "democratic",
            "governor", "chancellor", "prime", "minister", "senator", "monarch", "king", "queen",
            "mvp", "all-star", "championship", "league", "series", "world", "award"
    );

    public record ClauseTriggerAnchorReport(
            String requestId,
            List<String> clauseTriggerPhrases,
            List<String> corpusLiteralMatchedTitles,
            boolean zeroLiteralPhraseMatchFallbackActive,
            List<String> eraRoleConstrainedTitles
    ) {
        public ClauseTriggerAnchorReport {
            requestId = requestId != null ? requestId : "";
            clauseTriggerPhrases = List.copyOf(Objects.requireNonNullElse(clauseTriggerPhrases, List.of()));
            corpusLiteralMatchedTitles = List.copyOf(Objects.requireNonNullElse(corpusLiteralMatchedTitles, List.of()));
            eraRoleConstrainedTitles = List.copyOf(Objects.requireNonNullElse(eraRoleConstrainedTitles, List.of()));
        }
    }

    public record NestedSlotPrecisionAuditReceipt(
            String requestId,
            boolean implicitSubjectEchoDetected,
            String resolvedIntermediateSubject,
            String groundedPredicateReplacement,
            boolean coarseMonthDetected,
            String exactDateClosureReplacement,
            List<String> competingFullDates,
            List<String> defectCodes,
            String diagnosticDirective
    ) {
        public NestedSlotPrecisionAuditReceipt {
            requestId = requestId != null ? requestId : "";
            resolvedIntermediateSubject = resolvedIntermediateSubject != null ? resolvedIntermediateSubject : "";
            groundedPredicateReplacement = groundedPredicateReplacement != null ? groundedPredicateReplacement : "";
            exactDateClosureReplacement = exactDateClosureReplacement != null ? exactDateClosureReplacement : "";
            competingFullDates = List.copyOf(Objects.requireNonNullElse(competingFullDates, List.of()));
            defectCodes = List.copyOf(Objects.requireNonNullElse(defectCodes, List.of()));
            diagnosticDirective = diagnosticDirective != null ? diagnosticDirective : "";
        }
    }

    private final AtomicLong totalAnchorCalls = new AtomicLong(0L);
    private final AtomicLong totalNestedSlotRepairs = new AtomicLong(0L);
    private final AtomicLong totalDateClosures = new AtomicLong(0L);

    /**
     * 抽取多跳问句限定性触发短语并按字面短语 + 年代-角色联合约束选出支撑段落标题。
     */
    public ClauseTriggerAnchorReport anchorClauseTriggers(
            String requestId,
            String question,
            List<String> titles,
            List<String> contents
    ) {
        totalAnchorCalls.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-cas";
        String safeQ = question != null ? question.trim() : "";
        List<String> tList = titles != null ? titles : List.of();
        List<String> cList = contents != null ? contents : List.of();
        int n = Math.min(tList.size(), cList.size());
        if (safeQ.isBlank() || n == 0) {
            return new ClauseTriggerAnchorReport(safeReq, List.of(), List.of(), false, List.of());
        }

        List<String> phrases = extractTriggerBigrams(safeQ);
        List<String> literalMatched = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String hay = (tList.get(i) + "\n" + cList.get(i)).toLowerCase(Locale.ROOT);
            for (String ph : phrases) {
                if (hay.contains(ph)) {
                    literalMatched.add(tList.get(i));
                    break;
                }
            }
        }

        // 年代-角色联合约束打分（当多词短语在跨段表述中被拆散或 0 命中时依然能召回如 1924 US presidential election 等短精确段落）
        Set<String> decadePrefixes = new LinkedHashSet<>();
        Matcher dm = DECADE_OR_YEAR_PATTERN.matcher(safeQ);
        while (dm.find()) {
            String yr = dm.group(1);
            if (safeQ.substring(dm.start(), Math.min(safeQ.length(), dm.end() + 2)).toLowerCase(Locale.ROOT).contains("s")) {
                decadePrefixes.add(yr.substring(0, 3));
            } else {
                decadePrefixes.add(yr);
            }
        }
        Set<String> roleTerms = new LinkedHashSet<>();
        Set<String> otherTerms = new LinkedHashSet<>();
        for (String tok : normalizeWords(safeQ).split(" ")) {
            if (tok.length() < 3 || CLAUSE_STOP_WORDS.contains(tok)) {
                continue;
            }
            if (ROLE_AND_DOMAIN_KEYWORDS.contains(tok)) {
                roleTerms.add(tok);
            } else if (tok.length() >= 4) {
                otherTerms.add(tok);
            }
        }

        record ScoredDoc(String title, double score) {}
        List<ScoredDoc> scoredDocs = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            String title = tList.get(i);
            String body = cList.get(i);
            String hay = (title + " " + body).toLowerCase(Locale.ROOT);
            double score = 0.0;
            for (String ph : phrases) {
                if (hay.contains(ph)) {
                    score += 4.0;
                }
            }
            for (String dp : decadePrefixes) {
                if (Pattern.compile("\\b" + Pattern.quote(dp) + "\\d?\\b").matcher(hay).find()) {
                    score += 3.0;
                }
            }
            int rHits = 0;
            for (String rt : roleTerms) {
                if (hay.contains(rt)) {
                    rHits++;
                }
            }
            score += rHits * 1.5;
            if (rHits >= 2 && !decadePrefixes.isEmpty()) {
                score += 2.0;
            }
            for (String ot : otherTerms) {
                if (hay.contains(ot)) {
                    score += 0.6;
                }
            }
            // 短精确段（如 200-400 chars 的核心节点页）若与实体/年代高度重合给予适度紧凑奖赏
            if (score >= 3.0 && body.length() <= 450) {
                score += 1.0;
            }
            if (score > 0.0) {
                scoredDocs.add(new ScoredDoc(title, score));
            }
        }
        scoredDocs.sort((a, b) -> Double.compare(b.score(), a.score()));
        List<String> constrained = new ArrayList<>();
        Set<String> addedTitles = new LinkedHashSet<>();
        int coreLimit = Math.min(2, scoredDocs.size());
        for (int i = 0; i < coreLimit; i++) {
            String t = scoredDocs.get(i).title();
            constrained.add(t);
            addedTitles.add(t);
        }

        // 2-hop 实体桥接扩展：从 Top-2 核心段正文抽取专有名词短语，召回含该桥接实体的二跳支撑段（上限补足至 4 篇）
        if (coreLimit > 0 && constrained.size() < 4) {
            Set<String> bridgePhrases = new LinkedHashSet<>();
            Set<String> genericBridgeSkip = Set.of(
                    "united states", "presidential election", "republican party", "democratic party",
                    "major league", "world series", "new york", "all-star game"
            );
            Pattern properBridgePat = Pattern.compile("\\b([A-Z][a-z]{2,18}\\s+[A-Z][a-z]{2,18}(?:\\s+[A-Z][a-z]{2,18})?)\\b");
            for (int i = 0; i < coreLimit; i++) {
                String coreTitle = scoredDocs.get(i).title();
                for (int d = 0; d < n; d++) {
                    if (coreTitle.equals(tList.get(d))) {
                        Matcher pm = properBridgePat.matcher(cList.get(d));
                        while (pm.find()) {
                            String cand = pm.group(1).trim();
                            if (!genericBridgeSkip.contains(cand.toLowerCase(Locale.ROOT))) {
                                bridgePhrases.add(cand.toLowerCase(Locale.ROOT));
                            }
                        }
                        break;
                    }
                }
            }
            if (!bridgePhrases.isEmpty()) {
                record BridgeHit(String title, int hits) {}
                List<BridgeHit> bridgeHits = new ArrayList<>();
                for (int d = 0; d < n; d++) {
                    String t = tList.get(d);
                    if (addedTitles.contains(t)) {
                        continue;
                    }
                    String hay = (t + " " + cList.get(d)).toLowerCase(Locale.ROOT);
                    int hits = 0;
                    for (String bp : bridgePhrases) {
                        if (hay.contains(bp)) {
                            hits++;
                        }
                    }
                    if (hits > 0) {
                        bridgeHits.add(new BridgeHit(t, hits));
                    }
                }
                bridgeHits.sort((a, b) -> Integer.compare(b.hits(), a.hits()));
                for (BridgeHit bh : bridgeHits) {
                    if (constrained.size() >= 4) {
                        break;
                    }
                    constrained.add(bh.title());
                    addedTitles.add(bh.title());
                }
            }
        }
        for (int i = 0; i < scoredDocs.size() && constrained.size() < 4; i++) {
            String t = scoredDocs.get(i).title();
            if (addedTitles.add(t)) {
                constrained.add(t);
            }
        }

        boolean zeroFallback = phrases.isEmpty() || literalMatched.isEmpty();
        return new ClauseTriggerAnchorReport(
                safeReq, phrases, literalMatched, zeroFallback, constrained
        );
    }

    /**
     * 审验隐式嵌套主语回声（无 as 双宾语）及精确日期问句的裸月份退缩。
     */
    public NestedSlotPrecisionAuditReceipt auditNestedSlotAndDatePrecision(
            String requestId,
            AnswerSurfaceContract contract,
            String candidateFullOutput,
            String reasoningText,
            FullEvidenceVault vault
    ) {
        String safeReq = requestId != null ? requestId : "req-cas-audit";
        if (contract == null || candidateFullOutput == null || candidateFullOutput.isBlank()) {
            return emptyAudit(safeReq);
        }
        String rawFinalSpan = extractFinalSpan(candidateFullOutput);
        if (rawFinalSpan.isBlank()) {
            return emptyAudit(safeReq);
        }
        String bodyBeforeFinal = extractBodyBeforeFinal(candidateFullOutput);
        String normFinal = normalizeWords(rawFinalSpan);
        List<String> defectCodes = new ArrayList<>();
        List<String> directives = new ArrayList<>();

        // 1. 隐式嵌套主语-表语槽位守卫（覆盖无 as 的 "What did <Agent> name <NestedNP>?"）
        boolean implicitEcho = false;
        String resolvedMidSubj = "";
        String groundedPred = "";
        Matcher nqm = NESTED_NAME_OBJECT_QUERY_PATTERN.matcher(contract.question());
        if (nqm.find() && !normFinal.isBlank() && rawFinalSpan.split("\\s+").length <= 4) {
            String agent = nqm.group(1).trim();
            String combinedTrace = bodyBeforeFinal + "\n" + (reasoningText != null ? reasoningText : "");
            String lowerTrace = combinedTrace.toLowerCase(Locale.ROOT);
            boolean traceMentionsAgentDesignating = lowerTrace.contains(agent.toLowerCase(Locale.ROOT) + " named")
                    || lowerTrace.contains(agent.toLowerCase(Locale.ROOT) + " ranked")
                    || lowerTrace.contains(agent.toLowerCase(Locale.ROOT) + " called")
                    || lowerTrace.contains("former name of modern-day " + normFinal)
                    || lowerTrace.contains("modern-day country is " + normFinal);
            if (traceMentionsAgentDesignating) {
                implicitEcho = true;
                resolvedMidSubj = rawFinalSpan;
                Set<String> candidates = new LinkedHashSet<>();
                Matcher pm = PREDICATE_NO_OR_WITH_AS_PATTERN.matcher(combinedTrace);
                while (pm.find()) {
                    String pred = pm.group(1).trim().replaceAll("^[\"']+|[\"']+$", "").trim();
                    String normPred = normalizeWords(pred);
                    if (pred.length() >= 5
                            && !normPred.equals(normFinal)
                            && !normPred.contains(normFinal)
                            && vault != null && vault.containsNormalized(pred)) {
                        candidates.add(pred);
                    }
                }
                if (candidates.size() == 1) {
                    groundedPred = candidates.iterator().next();
                    defectCodes.add("TGLAP_NESTED_SUBJECT_ECHO_REPAIRED");
                    totalNestedSlotRepairs.incrementAndGet();
                } else {
                    defectCodes.add("ESCF_NESTED_SUBJECT_ECHO_SLOT");
                    directives.add("[CAS-PC Nested Slot Echo] Candidate `" + rawFinalSpan
                            + "` is the intermediate nested subject entity rather than the predicative designation asked by `"
                            + agent + "`. Extract the exact designation phrase verbatim.");
                }
            }
        }

        // 2. 日期精度闭合：When is/was/will / What date 问句仅产出孤立裸月份名
        boolean coarseMonth = false;
        String exactDateReplacement = "";
        List<String> competingDates = List.of();
        if (contract.requiresExactCalendarDate() && BARE_MONTH_PATTERN.matcher(rawFinalSpan.trim()).matches()) {
            coarseMonth = true;
            String targetMonth = rawFinalSpan.trim().toLowerCase(Locale.ROOT);
            String fullCorpus = bodyBeforeFinal + "\n"
                    + (reasoningText != null ? reasoningText : "") + "\n"
                    + (vault != null ? vault.fullJoinedText() : "");
            Set<String> foundDates = new LinkedHashSet<>();
            Matcher edm = EXACT_MONTH_DATE_PATTERN.matcher(fullCorpus);
            while (edm.find()) {
                if (edm.group(1).toLowerCase(Locale.ROOT).equals(targetMonth)) {
                    String canonDate = capitalizeMonth(edm.group(1)) + " " + edm.group(2) + ", " + edm.group(3);
                    foundDates.add(canonDate);
                }
            }
            if (foundDates.size() == 1) {
                exactDateReplacement = foundDates.iterator().next();
                defectCodes.add("TGLAP_DATE_PRECISION_CLOSED");
                totalDateClosures.incrementAndGet();
            } else {
                competingDates = new ArrayList<>(foundDates);
                defectCodes.add("ESCF_DATE_PRECISION_UNDER_SPECIFIED");
                List<String> contextWindows = new ArrayList<>();
                String lowerCorpus = fullCorpus.toLowerCase(Locale.ROOT);
                for (String cd : competingDates) {
                    int idx = lowerCorpus.indexOf(cd.toLowerCase(Locale.ROOT));
                    if (idx >= 0) {
                        int s = Math.max(0, idx - 90);
                        int e = Math.min(fullCorpus.length(), idx + cd.length() + 90);
                        String snippet = fullCorpus.substring(s, e).replaceAll("\\s+", " ").trim();
                        contextWindows.add(cd + " => [" + snippet + "]");
                    }
                }
                directives.add("[CAS-PC Date Precision Hard Violation] Question requires a specific calendar date rather than bare month `"
                        + rawFinalSpan + "`. Competing candidate dates in corpus: "
                        + (competingDates.isEmpty() ? "(unread)" : competingDates)
                        + (contextWindows.isEmpty() ? "" : " | Candidate event contexts: " + String.join("; ", contextWindows))
                        + ". For present-tense 'When is ...' questions with multiple annual editions in the corpus, select the most recent edition's exact full date (`Month DD, YYYY`) unless an earlier year is explicitly requested; NEVER output a bare month name alone.");
            }
        }

        return new NestedSlotPrecisionAuditReceipt(
                safeReq,
                implicitEcho,
                resolvedMidSubj,
                groundedPred,
                coarseMonth,
                exactDateReplacement,
                competingDates,
                defectCodes,
                String.join(" | ", directives)
        );
    }

    /**
     * 确定性替换候选输出中的 {@code Final Answer:} 表层片段并保留推理正文前置内容。
     */
    public static String replaceFinalAnswerSpan(String fullOutput, String replacementSpan) {
        if (fullOutput == null || fullOutput.isBlank() || replacementSpan == null || replacementSpan.isBlank()) {
            return fullOutput != null ? fullOutput : "";
        }
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOutput);
        if (m.find()) {
            return fullOutput.substring(0, m.start(2)) + replacementSpan.trim();
        }
        return "Final Answer: " + replacementSpan.trim();
    }

    private static List<String> extractTriggerBigrams(String question) {
        String[] words = normalizeWords(question).split(" ");
        List<String> content = new ArrayList<>();
        for (String w : words) {
            if (w.length() >= 4 && !CLAUSE_STOP_WORDS.contains(w) && !w.matches("\\d{4}")) {
                content.add(w);
            }
        }
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i + 1 < words.length; i++) {
            if (words[i].length() >= 4 && words[i + 1].length() >= 4
                    && !CLAUSE_STOP_WORDS.contains(words[i]) && !CLAUSE_STOP_WORDS.contains(words[i + 1])) {
                out.add(words[i] + " " + words[i + 1]);
            }
        }
        return new ArrayList<>(out);
    }

    private static NestedSlotPrecisionAuditReceipt emptyAudit(String safeReq) {
        return new NestedSlotPrecisionAuditReceipt(safeReq, false, "", "", false, "", List.of(), List.of(), "");
    }

    private static String extractFinalSpan(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        return m.find() ? m.group(2).trim() : "";
    }

    private static String extractBodyBeforeFinal(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        return m.find() ? fullOut.substring(0, m.start()).trim() : fullOut;
    }

    private static String capitalizeMonth(String m) {
        if (m == null || m.isEmpty()) return "";
        String low = m.toLowerCase(Locale.ROOT);
        return Character.toUpperCase(low.charAt(0)) + low.substring(1);
    }

    private static String normalizeWords(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ").trim();
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalAnchorCalls", totalAnchorCalls.get());
        stats.put("totalNestedSlotRepairs", totalNestedSlotRepairs.get());
        stats.put("totalDateClosures", totalDateClosures.get());
        return Collections.unmodifiableMap(stats);
    }
}
