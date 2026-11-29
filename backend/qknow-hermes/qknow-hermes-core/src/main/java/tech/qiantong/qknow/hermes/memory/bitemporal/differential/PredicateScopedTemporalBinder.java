package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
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
 * H-NSCDS v12 (Phase 17.2, PST-CR) 事件谓词作用域时序绑定与无关事件隔离器（定理 17.2）。
 * <p>
 * 解决既有 {@link SpeakerProvenanceCalendarEngine} 渲染裸日历台账时剥离事件谓词作用域、
 * 引发同会话无关事件时间（如 {@code birthday dinner a month ago}）串线污染目标事件
 * （如 {@code Summer Nights festival}），以及漏检 {@code just got back} 零偏移即时事件的结构性缺陷。
 * </p>
 */
public class PredicateScopedTemporalBinder {

    public static final double DEFAULT_SCOPE_COSINE_THRESHOLD = 0.36;

    private static final Pattern SENTENCE_SPLIT_PATTERN = Pattern.compile("(?<=[.!?])\\s+|\\r?\\n");
    private static final Pattern RELATIVE_TIME_EXPR_PATTERN = Pattern.compile(
            "(?i)\\b(?:"
                    + "(a\\s+couple\\s+of|a|an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\\d+)\\s+(days?|weeks?|months?|years?)\\s+ago"
                    + "|(yesterday|last\\s+week|last\\s+month|this\\s+past\\s+weekend)"
                    + "|last\\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday)"
                    + "|(?:on\\s+)?(january|february|march|april|may|june|july|august|september|october|november|december)\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s*((?:19|20)\\d{2}))?"
                    + ")\\b"
    );
    private static final Pattern IMMEDIATE_SESSION_EVENT_PATTERN = Pattern.compile(
            "(?i)\\b(just\\s+got\\s+back|just\\s+returned|just\\s+went|just\\s+attended|just\\s+finished|earlier\\s+today|today\\s+i\\s+(?:went|visited|attended))\\b"
    );
    private static final Pattern QUOTED_PHRASE_PATTERN = Pattern.compile("['\"]([^'\"]{3,60})['\"]");
    private static final Pattern FUTURE_PLAN_PATTERN = Pattern.compile(
            "(?i)\\b(will|going\\s+to|plan\\s+to|plans\\s+to|scheduled\\s+to|next\\s+week|next\\s+month|deadline)\\b"
    );

    private static final Set<String> GENERIC_QUERY_STOP_WORDS = Set.of(
            "what", "when", "where", "which", "who", "how", "many", "much", "long", "ago",
            "did", "does", "do", "was", "were", "have", "had", "has", "been", "with", "from",
            "that", "this", "these", "those", "the", "and", "for", "attend", "attended", "visit",
            "visited", "went", "go", "day", "days", "week", "weeks", "month", "months", "year",
            "years", "between", "passed", "during", "total", "before", "after", "time", "times"
    );

    private static final Map<String, Integer> WORD_TO_NUM = Map.ofEntries(
            Map.entry("a", 1), Map.entry("an", 1), Map.entry("one", 1),
            Map.entry("two", 2), Map.entry("a couple of", 2),
            Map.entry("three", 3), Map.entry("four", 4), Map.entry("five", 5),
            Map.entry("six", 6), Map.entry("seven", 7), Map.entry("eight", 8),
            Map.entry("nine", 9), Map.entry("ten", 10), Map.entry("eleven", 11),
            Map.entry("twelve", 12)
    );

    public record ScopedTemporalEventEntry(
            String sessionId,
            String sessionIsoDate,
            String rawTimeExpression,
            String resolvedIsoDate,
            long exactDaysFromRef,
            String localEventPredicateSpan,
            boolean immediateSessionEvent,
            double questionScopeCosine,
            boolean matchesQuestionScope
    ) {
        public ScopedTemporalEventEntry {
            sessionId = sessionId != null ? sessionId : "";
            sessionIsoDate = sessionIsoDate != null ? sessionIsoDate : "";
            rawTimeExpression = rawTimeExpression != null ? rawTimeExpression : "";
            resolvedIsoDate = resolvedIsoDate != null ? resolvedIsoDate : "";
            localEventPredicateSpan = localEventPredicateSpan != null ? localEventPredicateSpan : "";
        }
    }

    public record ScopedCalendarLedgerReceipt(
            String requestId,
            List<ScopedTemporalEventEntry> matchedEntries,
            List<ScopedTemporalEventEntry> unrelatedIsolatedEntries,
            String renderedScopedLedgerBlock,
            int immediateEventsAnchored,
            int unrelatedEventsQuarantined
    ) {
        public ScopedCalendarLedgerReceipt {
            requestId = requestId != null ? requestId : "";
            matchedEntries = List.copyOf(Objects.requireNonNullElse(matchedEntries, List.of()));
            unrelatedIsolatedEntries = List.copyOf(Objects.requireNonNullElse(unrelatedIsolatedEntries, List.of()));
            renderedScopedLedgerBlock = renderedScopedLedgerBlock != null ? renderedScopedLedgerBlock : "";
        }
    }

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final AtomicLong totalBindCalls = new AtomicLong(0L);
    private final AtomicLong totalImmediateAnchored = new AtomicLong(0L);
    private final AtomicLong totalUnrelatedQuarantined = new AtomicLong(0L);

    public PredicateScopedTemporalBinder() {
        this(null);
    }

    public PredicateScopedTemporalBinder(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * 对已解析说话人角色的会话执行句级事件谓词作用域绑定，并渲染只含高相关作用域事件的隔离台账。
     */
    public ScopedCalendarLedgerReceipt bindAndRenderScopedLedger(
            String requestId,
            String question,
            float[] queryUnit1024,
            List<ProvenanceAnnotatedSession> sessions,
            LocalDate refDate,
            int maxEntries
    ) {
        totalBindCalls.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-pst";
        String safeQ = question != null ? question.trim() : "";
        if (sessions == null || sessions.isEmpty()) {
            return new ScopedCalendarLedgerReceipt(safeReq, List.of(), List.of(), "", 0, 0);
        }
        LocalDate safeRef = refDate != null ? refDate : LocalDate.now();
        float[] qVec = (queryUnit1024 != null && queryUnit1024.length > 0)
                ? queryUnit1024
                : embedUnit(safeQ);

        Set<String> distinctiveTerms = extractDistinctiveQuestionTerms(safeQ);
        List<String> quotedTargets = extractQuotedPhrasesLower(safeQ);

        List<ScopedTemporalEventEntry> matched = new ArrayList<>();
        List<ScopedTemporalEventEntry> unrelated = new ArrayList<>();
        int immediateCount = 0;

        for (ProvenanceAnnotatedSession session : sessions) {
            if (session == null || session.turns() == null) {
                continue;
            }
            LocalDate sessionDate = SpeakerProvenanceCalendarEngine.parseIsoLocalDate(session.sessionIsoDate(), 0L);
            for (SpeakerUtteranceTurn turn : session.turns()) {
                if (turn.role() != SpeakerRole.USER) {
                    continue;
                }
                String rawTurn = turn.rawText() != null ? turn.rawText() : "";
                String[] clauses = SENTENCE_SPLIT_PATTERN.split(rawTurn);
                for (String rawClause : clauses) {
                    String clause = rawClause == null ? "" : rawClause.trim();
                    if (clause.length() < 8 || FUTURE_PLAN_PATTERN.matcher(clause).find()) {
                        continue;
                    }
                    String compactSpan = clampClause(clause, 108);

                    // 1. 零偏移即时完成态事件（如 "I just got back from ... 'Summer Nights' festival"）
                    Matcher im = IMMEDIATE_SESSION_EVENT_PATTERN.matcher(clause);
                    if (im.find()) {
                        long exactDays = ChronoUnit.DAYS.between(sessionDate, safeRef);
                        double cos = computeCosine(qVec, embedUnit(compactSpan));
                        boolean scopeMatch = isScopeMatch(compactSpan, distinctiveTerms, quotedTargets, cos);
                        ScopedTemporalEventEntry entry = new ScopedTemporalEventEntry(
                                session.sessionId(),
                                sessionDate.toString(),
                                im.group(1),
                                sessionDate.toString(),
                                exactDays,
                                compactSpan,
                                true,
                                cos,
                                scopeMatch
                        );
                        if (scopeMatch) {
                            matched.add(entry);
                            immediateCount++;
                            totalImmediateAnchored.incrementAndGet();
                        } else {
                            unrelated.add(entry);
                        }
                    }

                    // 2. 句内相对/绝对时间词仅绑定至当前子句的事件短语
                    Matcher rm = RELATIVE_TIME_EXPR_PATTERN.matcher(clause);
                    while (rm.find()) {
                        String rawExpr = rm.group(0);
                        LocalDate absDate = resolveExpressionDate(rm, sessionDate, safeRef);
                        if (absDate == null) {
                            continue;
                        }
                        long exactDays = ChronoUnit.DAYS.between(absDate, safeRef);
                        double cos = computeCosine(qVec, embedUnit(compactSpan));
                        boolean scopeMatch = isScopeMatch(compactSpan, distinctiveTerms, quotedTargets, cos);
                        ScopedTemporalEventEntry entry = new ScopedTemporalEventEntry(
                                session.sessionId(),
                                sessionDate.toString(),
                                rawExpr,
                                absDate.toString(),
                                exactDays,
                                compactSpan,
                                false,
                                cos,
                                scopeMatch
                        );
                        if (scopeMatch) {
                            matched.add(entry);
                        } else {
                            unrelated.add(entry);
                        }
                    }
                }
            }
        }

        totalUnrelatedQuarantined.addAndGet(unrelated.size());
        if (matched.isEmpty() && unrelated.isEmpty()) {
            return new ScopedCalendarLedgerReceipt(safeReq, List.of(), List.of(), "", immediateCount, 0);
        }

        // 若完全没有匹配问句作用域的条目，则宁可不注入模糊无作用域裸台账，由全文阅读器依据原句核对
        if (matched.isEmpty()) {
            return new ScopedCalendarLedgerReceipt(safeReq, List.of(), unrelated, "", immediateCount, unrelated.size());
        }

        StringBuilder sb = new StringBuilder("<calendar_arithmetic_ledger ref_date=\"")
                .append(safeRef).append("\" scope_isolated=\"true\">\n");
        int limit = Math.min(Math.max(1, maxEntries), matched.size());
        for (int i = 0; i < limit; i++) {
            ScopedTemporalEventEntry e = matched.get(i);
            sb.append("- [").append(e.sessionId())
                    .append(" ").append(e.sessionIsoDate()).append("] ")
                    .append("[EventScope: \"").append(e.localEventPredicateSpan()).append("\"] \"")
                    .append(e.rawTimeExpression()).append("\" -> ")
                    .append(e.resolvedIsoDate()).append(" | ")
                    .append(e.exactDaysFromRef()).append("d");
            if (e.exactDaysFromRef() >= 7 && e.exactDaysFromRef() % 7 == 0) {
                sb.append(" (").append(e.exactDaysFromRef() / 7L).append(" weeks)");
            }
            sb.append('\n');
        }
        if (!unrelated.isEmpty()) {
            sb.append("Note: ").append(unrelated.size())
                    .append(" unrelated same-session time expression(s) were isolated under [UNRELATED_EVENT_DO_NOT_BIND]; NEVER bind another event's date to the queried event.\n");
        }
        sb.append("</calendar_arithmetic_ledger>");
        return new ScopedCalendarLedgerReceipt(
                safeReq, matched, unrelated, sb.toString(), immediateCount, unrelated.size()
        );
    }

    private static boolean isScopeMatch(
            String clauseSpan,
            Set<String> distinctiveTerms,
            List<String> quotedTargets,
            double cosine
    ) {
        String lowerSpan = clauseSpan.toLowerCase(Locale.ROOT);
        for (String qp : quotedTargets) {
            if (lowerSpan.contains(qp)) {
                return true;
            }
        }
        int lexHits = 0;
        for (String term : distinctiveTerms) {
            if (Pattern.compile("(?<![a-z0-9])" + Pattern.quote(term) + "(?![a-z0-9])").matcher(lowerSpan).find()) {
                lexHits++;
            }
        }
        if (distinctiveTerms.size() >= 2) {
            return lexHits >= 2 || (lexHits >= 1 && cosine >= DEFAULT_SCOPE_COSINE_THRESHOLD);
        }
        return lexHits >= 1 || cosine >= 0.48;
    }

    private static LocalDate resolveExpressionDate(Matcher m, LocalDate sessionDate, LocalDate refDate) {
        if (m.group(1) != null && m.group(2) != null) {
            String qtyTok = m.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
            int qty = parseQty(qtyTok);
            String unit = m.group(2).toLowerCase(Locale.ROOT);
            if (unit.startsWith("day")) return sessionDate.minusDays(qty);
            if (unit.startsWith("week")) return sessionDate.minusWeeks(qty);
            if (unit.startsWith("month")) return sessionDate.minusMonths(qty);
            if (unit.startsWith("year")) return sessionDate.minusYears(qty);
            return null;
        }
        if (m.group(3) != null) {
            String phrase = m.group(3).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            if ("last month".equals(phrase)) {
                long sessionDelta = ChronoUnit.DAYS.between(sessionDate, refDate);
                if (sessionDelta >= 0 && sessionDelta <= 30) {
                    return null;
                }
            }
            return switch (phrase) {
                case "yesterday" -> sessionDate.minusDays(1);
                case "last week" -> sessionDate.minusWeeks(1);
                case "last month" -> sessionDate.minusMonths(1);
                case "this past weekend" -> sessionDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
                default -> sessionDate;
            };
        }
        if (m.group(4) != null) {
            DayOfWeek targetDow = DayOfWeek.valueOf(m.group(4).toUpperCase(Locale.ROOT));
            return sessionDate.with(TemporalAdjusters.previous(targetDow));
        }
        if (m.group(5) != null && m.group(6) != null) {
            try {
                Month month = Month.valueOf(m.group(5).toUpperCase(Locale.ROOT));
                int day = Integer.parseInt(m.group(6));
                int year = m.group(7) != null ? Integer.parseInt(m.group(7)) : sessionDate.getYear();
                LocalDate abs = LocalDate.of(year, month, day);
                if (m.group(7) == null && abs.isAfter(sessionDate)) {
                    abs = LocalDate.of(year - 1, month, day);
                }
                return abs;
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static int parseQty(String tok) {
        if (WORD_TO_NUM.containsKey(tok)) {
            return WORD_TO_NUM.get(tok);
        }
        try {
            return Integer.parseInt(tok);
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private static Set<String> extractDistinctiveQuestionTerms(String question) {
        Set<String> terms = new LinkedHashSet<>();
        for (String tok : question.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (tok.length() >= 4 && !GENERIC_QUERY_STOP_WORDS.contains(tok)) {
                terms.add(tok);
            }
        }
        return terms;
    }

    private static List<String> extractQuotedPhrasesLower(String question) {
        List<String> out = new ArrayList<>();
        Matcher m = QUOTED_PHRASE_PATTERN.matcher(question);
        while (m.find()) {
            out.add(m.group(1).toLowerCase(Locale.ROOT).trim());
        }
        return out;
    }

    private static String clampClause(String s, int maxChars) {
        String compact = s.replaceAll("\\s+", " ").trim();
        return compact.length() > maxChars ? compact.substring(0, maxChars).trim() : compact;
    }

    private float[] embedUnit(String text) {
        String clamped = text != null && text.length() > 384 ? text.substring(0, 384) : (text != null ? text : "");
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(clamped);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clamped, 1024);
    }

    private static double computeCosine(float[] a, float[] b) {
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
        stats.put("totalBindCalls", totalBindCalls.get());
        stats.put("totalImmediateAnchored", totalImmediateAnchored.get());
        stats.put("totalUnrelatedQuarantined", totalUnrelatedQuarantined.get());
        return Collections.unmodifiableMap(stats);
    }
}
