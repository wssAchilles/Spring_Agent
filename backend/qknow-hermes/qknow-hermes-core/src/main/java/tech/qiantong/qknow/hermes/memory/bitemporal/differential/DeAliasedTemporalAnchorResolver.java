package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NS-DDV 单次幂等去混叠相对时间解析锚定器（Phase 13.3，定理 13.3）。
 * <p>
 * 针对多会话对话中“正文中说 {@code three weeks ago} + 头部标注 {@code DeltaDaysFromRef: 21d}”诱发的
 * 二次叠加错误（把 3 周错算成 6 周），以及借鉴 Graphiti {@code normalize_future_temporal_bounds} 的将来计划防误标：
 * <ol>
 *     <li>严格以所属会话时间戳 {@code sessionEpochMs} 为唯一基准原点解析相对时间短语；</li>
 *     <li>对包含将来断言/截止日期词缀的句子仅标记防误标提示而不篡改为历史已发生事件；</li>
 *     <li>写入不可重入锚标 {@code DO_NOT_REAPPLY_OFFSET} 并保障严格幂等律 {@code A_time(A_time(x)) == A_time(x)}。</li>
 * </ol>
 * </p>
 */
public class DeAliasedTemporalAnchorResolver {

    public static final String IDEMPOTENCY_GUARD_TOKEN = "DO_NOT_REAPPLY_OFFSET";

    private static final Pattern RELATIVE_COUNT_AGO_PATTERN = Pattern.compile(
            "\\b(a|an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\\d+)\\s+(day|days|week|weeks|month|months|year|years)\\s+ago\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern RELATIVE_SIMPLE_PATTERN = Pattern.compile(
            "\\b(yesterday|last\\s+week|last\\s+month)\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern ASSISTANT_LINE_PREFIX = Pattern.compile("^\\s*assistant\\s*:", Pattern.CASE_INSENSITIVE);
    private static final Pattern USER_LINE_PREFIX = Pattern.compile("^\\s*user\\s*:", Pattern.CASE_INSENSITIVE);
    private static final Pattern FUTURE_PLAN_OR_DEADLINE_PATTERN = Pattern.compile(
            "\\b(will|going\\s+to|plan\\s+to|plans\\s+to|scheduled\\s+to|next\\s+week|next\\s+month|deadline|by\\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Map<String, Integer> WORD_TO_NUM = Map.ofEntries(
            Map.entry("a", 1), Map.entry("an", 1), Map.entry("one", 1),
            Map.entry("two", 2), Map.entry("three", 3), Map.entry("four", 4),
            Map.entry("five", 5), Map.entry("six", 6), Map.entry("seven", 7),
            Map.entry("eight", 8), Map.entry("nine", 9), Map.entry("ten", 10),
            Map.entry("eleven", 11), Map.entry("twelve", 12)
    );

    public record AnnotatedSessionResult(
            String annotatedContent,
            List<DeAliasedTemporalSpan> resolvedSpans,
            int doubleOffsetHazardsPrevented,
            boolean alreadyAnnotatedIdempotent
    ) {}

    private final AtomicLong totalSessionsAnnotated = new AtomicLong(0L);
    private final AtomicLong totalPhrasesDeAliased = new AtomicLong(0L);
    private final AtomicLong totalDoubleOffsetsPrevented = new AtomicLong(0L);
    private final AtomicLong totalIdempotentSkips = new AtomicLong(0L);

    /**
     * 对单条会话文本执行单次幂等去混叠绝对日期重写（严格以 {@code sessionEpochMs} 为原点）。
     */
    public AnnotatedSessionResult annotateSessionOnce(
            String sessionId,
            String rawContent,
            long sessionEpochMs,
            long referenceNowMs
    ) {
        String safeSession = sessionId != null ? sessionId : "session-0";
        String text = rawContent != null ? rawContent : "";
        if (text.isBlank()) {
            return new AnnotatedSessionResult(text, List.of(), 0, false);
        }
        // 严格幂等律：若已含不可重入标记，禁止再次计算或叠加任何偏移
        if (text.contains(IDEMPOTENCY_GUARD_TOKEN)) {
            totalIdempotentSkips.incrementAndGet();
            totalDoubleOffsetsPrevented.incrementAndGet();
            return new AnnotatedSessionResult(text, List.of(), 1, true);
        }

        LocalDate sessionDate = Instant.ofEpochMilli(sessionEpochMs).atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate refDate = Instant.ofEpochMilli(referenceNowMs > 0 ? referenceNowMs : sessionEpochMs)
                .atZone(ZoneOffset.UTC).toLocalDate();

        String[] lines = text.split("\\r?\\n", -1);
        List<DeAliasedTemporalSpan> spans = new ArrayList<>();
        StringBuilder out = new StringBuilder(text.length() + 256);
        int hazardPrevented = 0;

        boolean inAssistantBlock = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (ASSISTANT_LINE_PREFIX.matcher(line).find()) {
                inAssistantBlock = true;
            } else if (USER_LINE_PREFIX.matcher(line).find()) {
                inAssistantBlock = false;
            }
            boolean futureCtx = FUTURE_PLAN_OR_DEADLINE_PATTERN.matcher(line).find();
            DeAliasedTemporalSpan span = inAssistantBlock
                    ? null
                    : resolveLinePhrase(safeSession, line, sessionDate, refDate, sessionEpochMs, referenceNowMs, futureCtx);
            out.append(line);
            if (span != null) {
                spans.add(span);
                hazardPrevented++;
                if (span.futurePlanProtected()) {
                    out.append(" [FuturePlanBounded to SessionDate=").append(sessionDate)
                            .append("; ").append(IDEMPOTENCY_GUARD_TOKEN).append("]");
                } else {
                    out.append(" [ResolvedDate: ").append(span.resolvedIsoDate())
                            .append(" anchored to SessionDate ").append(sessionDate)
                            .append("; DeltaFromRefNow: ").append(span.deltaDaysFromRefNow()).append("d")
                            .append("; ").append(IDEMPOTENCY_GUARD_TOKEN).append("]");
                }
            }
            if (i + 1 < lines.length) {
                out.append('\n');
            }
        }

        if (!spans.isEmpty()) {
            totalSessionsAnnotated.incrementAndGet();
            totalPhrasesDeAliased.addAndGet(spans.size());
            totalDoubleOffsetsPrevented.addAndGet(hazardPrevented);
        }
        return new AnnotatedSessionResult(out.toString(), Collections.unmodifiableList(spans), hazardPrevented, false);
    }

    private static DeAliasedTemporalSpan resolveLinePhrase(
            String sessionId,
            String line,
            LocalDate sessionDate,
            LocalDate refDate,
            long sessionEpochMs,
            long referenceNowMs,
            boolean futureCtx
    ) {
        if (line == null || line.isBlank() || line.startsWith("[SessionDate:")) {
            return null;
        }
        Matcher m = RELATIVE_COUNT_AGO_PATTERN.matcher(line);
        if (m.find()) {
            int qty = parseQty(m.group(1));
            String unit = m.group(2).toLowerCase(Locale.ROOT);
            LocalDate absDate = subtractUnit(sessionDate, qty, unit);
            long absMs = absDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
            long deltaRef = ChronoUnit.DAYS.between(absDate, refDate);
            return new DeAliasedTemporalSpan(
                    sessionId, sessionEpochMs, referenceNowMs, m.group(0),
                    absMs, absDate.toString(), deltaRef, futureCtx, true
            );
        }
        Matcher ms = RELATIVE_SIMPLE_PATTERN.matcher(line);
        if (ms.find()) {
            String phrase = ms.group(1).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            if ("last month".equals(phrase)) {
                long sessionDeltaFromRef = ChronoUnit.DAYS.between(sessionDate, refDate);
                // 距参考日 30 天内口语常将 past month 表达为 "last month"，避免机械减 1 月钉死导致被误排除出 30 天窗口
                if (sessionDeltaFromRef >= 0 && sessionDeltaFromRef <= 30) {
                    return null;
                }
            }
            LocalDate absDate = switch (phrase) {
                case "yesterday" -> sessionDate.minusDays(1);
                case "last week" -> sessionDate.minusWeeks(1);
                case "last month" -> sessionDate.minusMonths(1);
                default -> sessionDate;
            };
            long absMs = absDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
            long deltaRef = ChronoUnit.DAYS.between(absDate, refDate);
            return new DeAliasedTemporalSpan(
                    sessionId, sessionEpochMs, referenceNowMs, ms.group(0),
                    absMs, absDate.toString(), deltaRef, futureCtx, true
            );
        }
        return null;
    }

    private static int parseQty(String token) {
        String lower = token.trim().toLowerCase(Locale.ROOT);
        Integer mapped = WORD_TO_NUM.get(lower);
        if (mapped != null) {
            return mapped;
        }
        try {
            return Math.max(1, Integer.parseInt(lower));
        } catch (NumberFormatException e) {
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

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalSessionsAnnotated", totalSessionsAnnotated.get());
        map.put("totalPhrasesDeAliased", totalPhrasesDeAliased.get());
        map.put("totalDoubleOffsetsPrevented", totalDoubleOffsetsPrevented.get());
        map.put("totalIdempotentSkips", totalIdempotentSkips.get());
        return Collections.unmodifiableMap(map);
    }
}
