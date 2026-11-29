package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import tech.qiantong.qknow.hermes.memory.hybrid.Bm25HypersphericalHybridIndex;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
 * H-NSCDS v10 (Phase 15.3, SP-DCA) 发言者溯源隔离与确定性公历算术引擎。
 * <p>
 * 针对 Phase 14b 揭示的长会话“先盲切滑窗、后去混叠锚定”引发的角色归属雪崩，本引擎确立：
 * <ol>
 *     <li><b>先全会话解析锚定，后多窗口聚焦抽取</b>：以 {@code java.time.LocalDate} 与 {@code ChronoUnit.DAYS}
 *         统一精准计算会话与参考日期整数日差并自动校验星期（消除毫秒整除 ±1 天误差及提示词中的星期错位）；</li>
 *     <li><b>用户权威溯源隔离（UAPF）</b>：严格仅对 {@link SpeakerRole#USER} 轮次执行同行全量相对时间消解，
 *         彻底禁止对 {@link SpeakerRole#ASSISTANT} 的建议/示例词（如助手误述的 {@code three weeks ago}）施加任何日期偏移；</li>
 *     <li><b>滑窗角色延续守卫</b>：对截断至轮次中段的每个窗口反查 {@link SpeakerUtteranceTurn} 偏移区间，
 *         强制注入 {@code [SpeakerContinued: USER|ASSISTANT]}，从根源阻断角色混肴与二阶双重偏移漂移。</li>
 * </ol>
 * </p>
 */
public class SpeakerProvenanceCalendarEngine {

    /** 紧凑型助手时间隔离标（压缩约 60% 未缓存注入字符，避免挤占长会话窗口） */
    public static final String ASSISTANT_TIME_IGNORE_TAG = "[ASSISTANT_TIME_IGNORE]";

    private static final Pattern FLEX_ISO_DATE_PATTERN = Pattern.compile("(19\\d{2}|20\\d{2})[-/](\\d{1,2})[-/](\\d{1,2})");
    private static final Pattern USER_LINE_PREFIX = Pattern.compile("^\\s*user\\s*:", Pattern.CASE_INSENSITIVE);
    private static final Pattern ASSISTANT_LINE_PREFIX = Pattern.compile("^\\s*assistant\\s*:", Pattern.CASE_INSENSITIVE);
    private static final Pattern META_LINE_PREFIX = Pattern.compile("^\\s*\\[(?:SessionDate|Date|SpeakerContinued):", Pattern.CASE_INSENSITIVE);

    private static final Pattern RELATIVE_TIME_MULTI_PATTERN = Pattern.compile(
            "(?i)\\b(?:"
                    + "(a\\s+couple\\s+of|a\\s+few|a|an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\\d+)\\s+(days?|weeks?|months?|years?)\\s+ago"
                    + "|(yesterday|last\\s+week|last\\s+month|this\\s+past\\s+weekend)"
                    + "|last\\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday)"
                    + "|(?:on\\s+)?(january|february|march|april|may|june|july|august|september|october|november|december)\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s*((?:19|20)\\d{2}))?"
                    + ")\\b"
    );
    private static final Pattern FUTURE_PLAN_PATTERN = Pattern.compile(
            "(?i)\\b(will|going\\s+to|plan\\s+to|plans\\s+to|scheduled\\s+to|next\\s+week|next\\s+month|deadline)\\b"
    );
    private static final Pattern ASSISTANT_TIME_MENTION_PATTERN = Pattern.compile(
            "(?i)\\b(?:ago|yesterday|last\\s+week|last\\s+month|last\\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))\\b"
    );
    private static final Pattern NUMERIC_ANCHOR_PATTERN = Pattern.compile(
            "(?:\\$\\d+(?:[.,]\\d+)?|\\b\\d+(?:\\.\\d+)?\\s*(?:gb|mb|tb|kb|%|kg|lb|hours?|days?|weeks?|months?|years?)\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Map<String, Integer> WORD_TO_NUM = Map.ofEntries(
            Map.entry("a", 1), Map.entry("an", 1), Map.entry("one", 1),
            Map.entry("two", 2), Map.entry("a couple of", 2),
            Map.entry("three", 3), Map.entry("four", 4), Map.entry("five", 5),
            Map.entry("six", 6), Map.entry("seven", 7), Map.entry("eight", 8),
            Map.entry("nine", 9), Map.entry("ten", 10), Map.entry("eleven", 11),
            Map.entry("twelve", 12)
    );

    private final DeAliasedTemporalAnchorResolver baseAnchorResolver;

    private final AtomicLong totalSessionsParsed = new AtomicLong(0L);
    private final AtomicLong userTurnsAnchored = new AtomicLong(0L);
    private final AtomicLong assistantTurnsIsolated = new AtomicLong(0L);
    private final AtomicLong calendarExpressionsResolved = new AtomicLong(0L);
    private final AtomicLong speakerContinuationsInjected = new AtomicLong(0L);
    private final AtomicLong idempotentSkips = new AtomicLong(0L);

    public SpeakerProvenanceCalendarEngine() {
        this(null);
    }

    public SpeakerProvenanceCalendarEngine(DeAliasedTemporalAnchorResolver baseAnchorResolver) {
        this.baseAnchorResolver = baseAnchorResolver != null
                ? baseAnchorResolver
                : new DeAliasedTemporalAnchorResolver();
    }

    /**
     * 先解析全会话话语角色并仅对 USER 轮次执行幂等公历锚定，同时严格隔离 ASSISTANT 轮次时间词。
     */
    public ProvenanceAnnotatedSession annotateFullSessionOnce(
            String sessionId,
            String rawFullContent,
            String sessionDateStr,
            long sessionEpochMs,
            long referenceNowMs
    ) {
        String safeSession = sessionId != null ? sessionId : "session-sp-dca";
        String raw = rawFullContent != null ? rawFullContent : "";
        LocalDate sessionDate = parseIsoLocalDate(sessionDateStr, sessionEpochMs);
        LocalDate refDate = Instant.ofEpochMilli(referenceNowMs > 0 ? referenceNowMs : sessionEpochMs)
                .atZone(ZoneOffset.UTC).toLocalDate();
        long exactSessionDays = ChronoUnit.DAYS.between(sessionDate, refDate);
        String sessionDow = sessionDate.getDayOfWeek().name();

        if (raw.isBlank()) {
            return new ProvenanceAnnotatedSession(
                    safeSession, sessionDate.toString(), sessionDow, exactSessionDays,
                    raw, List.of(), List.of(), false
            );
        }

        // 严格幂等律：若已存在不可重入锚标或角色隔离标记，原样返回并不累加双重偏移
        if (raw.contains(DeAliasedTemporalAnchorResolver.IDEMPOTENCY_GUARD_TOKEN)
                || raw.contains(ASSISTANT_TIME_IGNORE_TAG)
                || raw.contains("[ASSISTANT_NON_AUTHORITATIVE_TIME_MENTION]")) {
            idempotentSkips.incrementAndGet();
            List<SpeakerUtteranceTurn> parsedTurns = parseTurnStructureOnly(raw);
            return new ProvenanceAnnotatedSession(
                    safeSession, sessionDate.toString(), sessionDow, exactSessionDays,
                    raw, parsedTurns, List.of(), true
            );
        }

        String[] lines = raw.split("\\r?\\n", -1);
        boolean hasExplicitSpeaker = false;
        for (String line : lines) {
            if (USER_LINE_PREFIX.matcher(line).find() || ASSISTANT_LINE_PREFIX.matcher(line).find()) {
                hasExplicitSpeaker = true;
                break;
            }
        }

        // 按原始轮次边界归并构建 SpeakerUtteranceTurn
        List<SpeakerRole> lineRoles = new ArrayList<>(lines.length);
        SpeakerRole currentRole = hasExplicitSpeaker ? SpeakerRole.SYSTEM_META : SpeakerRole.USER;
        for (String line : lines) {
            if (USER_LINE_PREFIX.matcher(line).find()) {
                currentRole = SpeakerRole.USER;
            } else if (ASSISTANT_LINE_PREFIX.matcher(line).find()) {
                currentRole = SpeakerRole.ASSISTANT;
            } else if (META_LINE_PREFIX.matcher(line).find() && currentRole == SpeakerRole.SYSTEM_META) {
                currentRole = SpeakerRole.SYSTEM_META;
            }
            lineRoles.add(currentRole);
        }

        StringBuilder fullOut = new StringBuilder(raw.length() + 512);
        List<SpeakerUtteranceTurn> turns = new ArrayList<>();
        List<CalendarArithmeticReceipt> allReceipts = new ArrayList<>();

        int turnIdx = 0;
        int i = 0;
        while (i < lines.length) {
            SpeakerRole role = lineRoles.get(i);
            int startLine = i;
            while (i + 1 < lines.length && lineRoles.get(i + 1) == role) {
                // 若下一行显式开启同类/新发言前缀，切分为独立 turn
                if (USER_LINE_PREFIX.matcher(lines[i + 1]).find()
                        || ASSISTANT_LINE_PREFIX.matcher(lines[i + 1]).find()) {
                    break;
                }
                i++;
            }
            int endLine = i;

            StringBuilder turnRawSb = new StringBuilder();
            StringBuilder turnAnnSb = new StringBuilder();
            boolean assistantWarnedInTurn = false;
            boolean userAnchoredInTurn = false;

            for (int li = startLine; li <= endLine; li++) {
                String line = lines[li];
                turnRawSb.append(line);
                if (li < endLine) {
                    turnRawSb.append('\n');
                }

                if (role == SpeakerRole.USER) {
                    String annotatedLine = annotateUserLineAllMatches(
                            safeSession, line, sessionDate, sessionDow, refDate, allReceipts
                    );
                    if (!annotatedLine.equals(line)) {
                        userAnchoredInTurn = true;
                    }
                    turnAnnSb.append(annotatedLine);
                } else if (role == SpeakerRole.ASSISTANT) {
                    turnAnnSb.append(line);
                    if (!assistantWarnedInTurn && ASSISTANT_TIME_MENTION_PATTERN.matcher(line).find()) {
                        turnAnnSb.append(' ').append(ASSISTANT_TIME_IGNORE_TAG);
                        assistantWarnedInTurn = true;
                    }
                } else {
                    turnAnnSb.append(line);
                }

                if (li < endLine) {
                    turnAnnSb.append('\n');
                }
            }

            if (role == SpeakerRole.USER && userAnchoredInTurn) {
                userTurnsAnchored.incrementAndGet();
            } else if (role == SpeakerRole.ASSISTANT) {
                assistantTurnsIsolated.incrementAndGet();
            }

            String turnAnnText = turnAnnSb.toString();
            int startOff = fullOut.length();
            fullOut.append(turnAnnText);
            int endOff = fullOut.length();
            turns.add(new SpeakerUtteranceTurn(
                    turnIdx++, role, startOff, endOff, turnRawSb.toString(), turnAnnText
            ));

            if (endLine + 1 < lines.length) {
                fullOut.append('\n');
            }
            i++;
        }

        totalSessionsParsed.incrementAndGet();
        calendarExpressionsResolved.addAndGet(allReceipts.size());
        return new ProvenanceAnnotatedSession(
                safeSession,
                sessionDate.toString(),
                sessionDow,
                exactSessionDays,
                fullOut.toString(),
                Collections.unmodifiableList(turns),
                Collections.unmodifiableList(allReceipts),
                false
        );
    }

    /**
     * 在已锚定的全会话文本上执行查询聚焦多窗口抽取，并为中段切入窗口强制补回 [SpeakerContinued: ...] 标头。
     */
    public String extractSpeakerPreservingWindows(
            ProvenanceAnnotatedSession session,
            String focusQuery,
            int maxTotalChars,
            int windowChars,
            int maxWindows,
            boolean forceHead
    ) {
        if (session == null || session.fullAnnotatedContent() == null || session.fullAnnotatedContent().isEmpty()) {
            return "";
        }
        String content = session.fullAnnotatedContent();
        int safeMaxTotal = Math.max(600, maxTotalChars);
        if (content.length() <= safeMaxTotal) {
            return content;
        }
        int safeWindow = Math.max(300, Math.min(safeMaxTotal, windowChars));
        int safeMaxWindows = Math.max(1, maxWindows);
        int step = Math.max(200, safeWindow / 2);
        int len = content.length();

        List<int[]> spans = new ArrayList<>();
        for (int pos = 0; pos < len; pos += step) {
            int end = Math.min(len, pos + safeWindow);
            spans.add(new int[]{pos, end});
            if (end >= len) {
                break;
            }
        }
        if (!spans.isEmpty() && spans.get(spans.size() - 1)[1] < len) {
            spans.add(new int[]{Math.max(0, len - safeWindow), len});
        }

        List<String> queryTokens = Bm25HypersphericalHybridIndex.tokenize(focusQuery);
        Set<String> uniqueQueryTerms = new LinkedHashSet<>(queryTokens);
        Map<String, Integer> windowDf = new HashMap<>();
        List<String> windowTexts = new ArrayList<>(spans.size());
        for (int[] sp : spans) {
            String wText = content.substring(sp[0], sp[1]);
            windowTexts.add(wText);
            if (!uniqueQueryTerms.isEmpty()) {
                Set<String> wTokens = new LinkedHashSet<>(Bm25HypersphericalHybridIndex.tokenize(wText));
                for (String qt : uniqueQueryTerms) {
                    if (wTokens.contains(qt)) {
                        windowDf.merge(qt, 1, Integer::sum);
                    }
                }
            }
        }

        int numSpans = spans.size();
        String lowerQuery = focusQuery != null ? focusQuery.toLowerCase(Locale.ROOT).trim() : "";
        record ScoredWin(int start, int end, String text, double score) {}
        List<ScoredWin> scored = new ArrayList<>(numSpans);

        for (int i = 0; i < numSpans; i++) {
            int[] sp = spans.get(i);
            String wText = windowTexts.get(i);
            String lowerWin = wText.toLowerCase(Locale.ROOT);
            Set<String> wTokens = new LinkedHashSet<>(Bm25HypersphericalHybridIndex.tokenize(wText));

            double score = 0.0;
            int matched = 0;
            for (String qt : uniqueQueryTerms) {
                if (wTokens.contains(qt) || lowerWin.contains(qt)) {
                    int df = windowDf.getOrDefault(qt, 1);
                    double idf = Math.log(1.0 + (numSpans - df + 0.5) / (df + 0.5));
                    boolean hasDigit = qt.chars().anyMatch(Character::isDigit);
                    score += (1.0 + idf) * (hasDigit ? 2.2 : 1.0);
                    matched++;
                }
            }
            if (uniqueQueryTerms.size() >= 2 && matched >= 2) {
                score += matched * 0.65;
            }
            if (lowerQuery.length() >= 4 && lowerWin.contains(lowerQuery)) {
                score += 4.0;
            }
            Matcher numM = NUMERIC_ANCHOR_PATTERN.matcher(wText);
            int numHits = 0;
            while (numM.find() && numHits < 5) {
                score += 0.45;
                numHits++;
            }
            if (wText.contains("ResolvedDate:")) {
                score += 0.75;
            }
            scored.add(new ScoredWin(sp[0], sp[1], wText, score));
        }

        List<ScoredWin> chosen = new ArrayList<>();
        if (forceHead && !scored.isEmpty()) {
            chosen.add(scored.get(0));
        }
        List<ScoredWin> byScore = new ArrayList<>(scored);
        byScore.sort(Comparator.comparingDouble(ScoredWin::score).reversed());
        for (ScoredWin cand : byScore) {
            if (chosen.size() >= safeMaxWindows) {
                break;
            }
            boolean overlaps = false;
            for (ScoredWin sel : chosen) {
                if (Math.max(cand.start(), sel.start()) < Math.min(cand.end(), sel.end())) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) {
                chosen.add(cand);
            }
        }
        chosen.sort(Comparator.comparingInt(ScoredWin::start));

        StringBuilder out = new StringBuilder(safeMaxTotal + 128);
        for (int i = 0; i < chosen.size(); i++) {
            ScoredWin win = chosen.get(i);
            String chunk = win.text().trim();
            if (i > 0) {
                out.append("\n... [window_gap] ...\n");
            }
            // 核心角色延续守卫：只要切片切在已有轮次中部，强制声明说话者身份
            if (win.start() > 0 && !startsWithSpeakerOrMeta(chunk)) {
                SpeakerRole roleAtStart = resolveRoleAtOffset(session.turns(), win.start());
                if (roleAtStart == SpeakerRole.ASSISTANT) {
                    chunk = "[SpeakerContinued: ASSISTANT]\n" + chunk;
                    speakerContinuationsInjected.incrementAndGet();
                } else if (roleAtStart == SpeakerRole.USER) {
                    chunk = "[SpeakerContinued: USER]\n" + chunk;
                    speakerContinuationsInjected.incrementAndGet();
                }
            }
            int remaining = safeMaxTotal - out.length();
            if (remaining <= 0) {
                break;
            }
            if (chunk.length() > remaining) {
                out.append(chunk, 0, remaining);
                break;
            }
            out.append(chunk);
        }
        return out.toString();
    }

    /**
     * 计算精确公历两日期差（可用于构造确定性比较或周数核验）。
     */
    public CalendarArithmeticReceipt computeExactCalendarInterval(
            String sessionId,
            LocalDate eventDate,
            LocalDate sessionDate,
            LocalDate refDate,
            String rawExpr,
            boolean futureProtected
    ) {
        long exactDays = ChronoUnit.DAYS.between(eventDate, refDate);
        return new CalendarArithmeticReceipt(
                sessionId,
                rawExpr,
                sessionDate.toString(),
                sessionDate.getDayOfWeek().name(),
                eventDate.toString(),
                eventDate.getDayOfWeek().name(),
                exactDays,
                exactDays >= 0 && exactDays <= 7,
                exactDays >= 0 && exactDays <= 30,
                futureProtected
        );
    }

    /**
     * 汇总跨会话已核验的用户权威日历台账，注入 Prompt 供直接核对天/周差。
     */
    public String renderCalendarLedgerBlock(
            List<ProvenanceAnnotatedSession> sessions,
            LocalDate refDate,
            int maxEntries
    ) {
        if (sessions == null || sessions.isEmpty()) {
            return "";
        }
        List<CalendarArithmeticReceipt> rows = new ArrayList<>();
        for (ProvenanceAnnotatedSession s : sessions) {
            if (s != null && s.resolvedDates() != null) {
                for (CalendarArithmeticReceipt r : s.resolvedDates()) {
                    if (!r.futurePlanProtected()) {
                        rows.add(r);
                    }
                }
            }
        }
        if (rows.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<calendar_arithmetic_ledger ref_date=\"")
                .append(refDate != null ? refDate : "").append("\">\n");
        int limit = Math.min(Math.max(1, Math.min(4, maxEntries)), rows.size());
        for (int i = 0; i < limit; i++) {
            CalendarArithmeticReceipt r = rows.get(i);
            long weeks = Math.max(0L, r.exactDaysFromRef() / 7L);
            sb.append("- [").append(r.sessionId())
                    .append(" ").append(r.sessionIsoDate()).append("] \"")
                    .append(r.rawExpression()).append("\" -> ")
                    .append(r.resolvedIsoDate()).append(" (").append(r.resolvedDayOfWeek()).append(") | ")
                    .append(r.exactDaysFromRef()).append("d");
            if (r.exactDaysFromRef() >= 7 && r.exactDaysFromRef() % 7 == 0) {
                sb.append(" (").append(weeks).append(" weeks)");
            }
            sb.append('\n');
        }
        sb.append("</calendar_arithmetic_ledger>");
        return sb.toString();
    }

    public static LocalDate parseIsoLocalDate(String dateStr, long fallbackEpochMs) {
        if (dateStr != null && !dateStr.isBlank()) {
            Matcher m = FLEX_ISO_DATE_PATTERN.matcher(dateStr);
            if (m.find()) {
                try {
                    int y = Integer.parseInt(m.group(1));
                    int mo = Integer.parseInt(m.group(2));
                    int d = Integer.parseInt(m.group(3));
                    return LocalDate.of(y, mo, d);
                } catch (Exception ignored) {
                }
            }
        }
        return Instant.ofEpochMilli(fallbackEpochMs > 0 ? fallbackEpochMs : System.currentTimeMillis())
                .atZone(ZoneOffset.UTC).toLocalDate();
    }

    private static String annotateUserLineAllMatches(
            String sessionId,
            String line,
            LocalDate sessionDate,
            String sessionDow,
            LocalDate refDate,
            List<CalendarArithmeticReceipt> sink
    ) {
        if (line == null || line.isBlank() || META_LINE_PREFIX.matcher(line).find()) {
            return line != null ? line : "";
        }
        boolean futureCtx = FUTURE_PLAN_PATTERN.matcher(line).find();
        Matcher m = RELATIVE_TIME_MULTI_PATTERN.matcher(line);
        List<String> annotations = new ArrayList<>();
        while (m.find()) {
            String rawExpr = m.group(0);
            if (m.group(1) != null && m.group(2) != null) {
                String qtyTok = m.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
                if ("a few".equals(qtyTok)) {
                    annotations.add("[AmbiguousRelativeTime=\"" + rawExpr + "\" anchored to "
                            + sessionDate + " (" + sessionDow + "); "
                            + DeAliasedTemporalAnchorResolver.IDEMPOTENCY_GUARD_TOKEN + "]");
                    continue;
                }
                int qty = parseQuantity(qtyTok);
                LocalDate abs = subtractUnit(sessionDate, qty, m.group(2).toLowerCase(Locale.ROOT));
                recordAndFormat(sessionId, rawExpr, abs, sessionDate, sessionDow, refDate, futureCtx, sink, annotations);
            } else if (m.group(3) != null) {
                String phrase = m.group(3).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
                if ("last month".equals(phrase)) {
                    long sessionDelta = ChronoUnit.DAYS.between(sessionDate, refDate);
                    if (sessionDelta >= 0 && sessionDelta <= 30) {
                        continue;
                    }
                }
                LocalDate abs = switch (phrase) {
                    case "yesterday" -> sessionDate.minusDays(1);
                    case "last week" -> sessionDate.minusWeeks(1);
                    case "last month" -> sessionDate.minusMonths(1);
                    case "this past weekend" -> sessionDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
                    default -> sessionDate;
                };
                recordAndFormat(sessionId, rawExpr, abs, sessionDate, sessionDow, refDate, futureCtx, sink, annotations);
            } else if (m.group(4) != null) {
                DayOfWeek targetDow = DayOfWeek.valueOf(m.group(4).toUpperCase(Locale.ROOT));
                LocalDate abs = sessionDate.with(TemporalAdjusters.previous(targetDow));
                recordAndFormat(sessionId, rawExpr, abs, sessionDate, sessionDow, refDate, futureCtx, sink, annotations);
            } else if (m.group(5) != null && m.group(6) != null) {
                try {
                    Month month = Month.valueOf(m.group(5).toUpperCase(Locale.ROOT));
                    int day = Integer.parseInt(m.group(6));
                    int year = m.group(7) != null ? Integer.parseInt(m.group(7)) : sessionDate.getYear();
                    LocalDate abs = LocalDate.of(year, month, day);
                    if (m.group(7) == null && abs.isAfter(sessionDate) && !futureCtx) {
                        abs = LocalDate.of(year - 1, month, day);
                    }
                    recordAndFormat(sessionId, rawExpr, abs, sessionDate, sessionDow, refDate, futureCtx, sink, annotations);
                } catch (Exception ignored) {
                }
            }
        }
        if (annotations.isEmpty()) {
            return line;
        }
        return line + " " + String.join(" ", annotations);
    }

    private static void recordAndFormat(
            String sessionId,
            String rawExpr,
            LocalDate absDate,
            LocalDate sessionDate,
            String sessionDow,
            LocalDate refDate,
            boolean futureCtx,
            List<CalendarArithmeticReceipt> sink,
            List<String> annotations
    ) {
        long deltaRef = ChronoUnit.DAYS.between(absDate, refDate);
        String absDow = absDate.getDayOfWeek().name();
        CalendarArithmeticReceipt rec = new CalendarArithmeticReceipt(
                sessionId,
                rawExpr,
                sessionDate.toString(),
                sessionDow,
                absDate.toString(),
                absDow,
                deltaRef,
                deltaRef >= 0 && deltaRef <= 7,
                deltaRef >= 0 && deltaRef <= 30,
                futureCtx
        );
        sink.add(rec);
        if (futureCtx) {
            annotations.add("[FuturePlanBounded: " + sessionDate + " (" + sessionDow + "); "
                    + DeAliasedTemporalAnchorResolver.IDEMPOTENCY_GUARD_TOKEN + "]");
        } else {
            annotations.add("[ResolvedDate: " + absDate + " (" + absDow + "); DeltaFromRef: "
                    + deltaRef + "d; "
                    + DeAliasedTemporalAnchorResolver.IDEMPOTENCY_GUARD_TOKEN + "]");
        }
    }

    private static List<SpeakerUtteranceTurn> parseTurnStructureOnly(String text) {
        String[] lines = text.split("\\r?\\n", -1);
        List<SpeakerUtteranceTurn> turns = new ArrayList<>();
        int offset = 0;
        int idx = 0;
        SpeakerRole role = SpeakerRole.SYSTEM_META;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (USER_LINE_PREFIX.matcher(l).find()) {
                role = SpeakerRole.USER;
            } else if (ASSISTANT_LINE_PREFIX.matcher(l).find()) {
                role = SpeakerRole.ASSISTANT;
            }
            int end = offset + l.length();
            turns.add(new SpeakerUtteranceTurn(idx++, role, offset, end, l, l));
            offset = end + 1;
        }
        return Collections.unmodifiableList(turns);
    }

    private static boolean startsWithSpeakerOrMeta(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return USER_LINE_PREFIX.matcher(text).find()
                || ASSISTANT_LINE_PREFIX.matcher(text).find()
                || META_LINE_PREFIX.matcher(text).find();
    }

    private static SpeakerRole resolveRoleAtOffset(List<SpeakerUtteranceTurn> turns, int offset) {
        if (turns == null || turns.isEmpty()) {
            return SpeakerRole.SYSTEM_META;
        }
        for (SpeakerUtteranceTurn t : turns) {
            if (offset >= t.startOffset() && offset <= t.endOffset()) {
                return t.role();
            }
        }
        SpeakerUtteranceTurn lastBefore = turns.get(0);
        for (SpeakerUtteranceTurn t : turns) {
            if (t.startOffset() <= offset) {
                lastBefore = t;
            } else {
                break;
            }
        }
        return lastBefore.role();
    }

    private static int parseQuantity(String token) {
        Integer mapped = WORD_TO_NUM.get(token);
        if (mapped != null) {
            return mapped;
        }
        try {
            return Math.max(1, Integer.parseInt(token));
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private static LocalDate subtractUnit(LocalDate base, int qty, String unit) {
        if (unit.startsWith("day")) {
            return base.minusDays(qty);
        }
        if (unit.startsWith("week")) {
            return base.minusWeeks(qty);
        }
        if (unit.startsWith("month")) {
            return base.minusMonths(qty);
        }
        if (unit.startsWith("year")) {
            return base.minusYears(qty);
        }
        return base;
    }

    public DeAliasedTemporalAnchorResolver getBaseAnchorResolver() {
        return baseAnchorResolver;
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalSessionsParsed", totalSessionsParsed.get());
        stats.put("userTurnsAnchored", userTurnsAnchored.get());
        stats.put("assistantTurnsIsolated", assistantTurnsIsolated.get());
        stats.put("calendarExpressionsResolved", calendarExpressionsResolved.get());
        stats.put("speakerContinuationsInjected", speakerContinuationsInjected.get());
        stats.put("idempotentSkips", idempotentSkips.get());
        return Collections.unmodifiableMap(stats);
    }
}
