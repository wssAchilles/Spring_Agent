package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.Year;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v15 (Phase 20, BTR-EA) 双时态历法精度格与跨会话强锚定时间坍缩解析器（定理 20.1）。
 * <p>
 * 作为全系统唯一确定性历法解析事实源，彻底收束此前分散于
 * {@link SpeakerProvenanceCalendarEngine}、{@link PredicateScopedTemporalBinder} 与
 * {@link RealisModalityTemporalGraphEngine} 的重复时间正则：
 * <ol>
 *     <li>严格区分事件客观发生区间 {@code [rangeStart, rangeEnd]} 与发言时刻 {@code sessionDate}；</li>
 *     <li>建立 5 级确定性精度偏序格 {@link TemporalAnchorPrecision}，支持完整年月日、缩写/全称月日、倒序日月、
 *         纯月份、相对星期与周末（{@code last Sunday / last weekend}）以及多语素相对偏移；</li>
 *     <li>对无年份月日表达式保留 {@code (pastCandidate, futureCandidate)} 双候选解（含闰年 2 月 29 日边界），
 *         供跨会话事件共指聚类触发 {@link #collapseStrongestAnchor} 向高置信强锚点唯一坍缩（定理 20.1）。</li>
 * </ol>
 * </p>
 */
public final class BiTemporalCalendarAnchorResolver {

    private BiTemporalCalendarAnchorResolver() {
    }

    /**
     * 5 级时间锚点确定性精度偏序格。
     */
    public enum TemporalAnchorPrecision {
        EXPLICIT_YMD(5),
        EXPLICIT_SAME_DAY(4),
        EXPLICIT_MD_INFERRED(3),
        RELATIVE_EXACT(3),
        COARSE_WEEKEND_OR_MONTH(2),
        SESSION_FALLBACK(1);

        private final int rank;

        TemporalAnchorPrecision(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }
    }

    /**
     * 不可变时间锚定区间记录（支持发生区间交集与无年份双候选坍缩）。
     */
    public record AnchoredTemporalSpan(
            LocalDate anchorDate,
            LocalDate rangeStart,
            LocalDate rangeEnd,
            TemporalAnchorPrecision precision,
            boolean yearInferred,
            LocalDate pastCandidate,
            LocalDate futureCandidate,
            Integer explicitMonth,
            Integer explicitDay,
            String rawExpression
    ) {
        public AnchoredTemporalSpan {
            anchorDate = Objects.requireNonNullElse(anchorDate, LocalDate.of(1970, 1, 1));
            rangeStart = Objects.requireNonNullElse(rangeStart, anchorDate);
            rangeEnd = Objects.requireNonNullElse(rangeEnd, anchorDate);
            if (rangeEnd.isBefore(rangeStart)) {
                rangeEnd = rangeStart;
            }
            precision = Objects.requireNonNullElse(precision, TemporalAnchorPrecision.SESSION_FALLBACK);
            rawExpression = rawExpression != null ? rawExpression : "";
        }

        public long widthDays() {
            return ChronoUnit.DAYS.between(rangeStart, rangeEnd);
        }

        public boolean overlaps(AnchoredTemporalSpan other) {
            if (other == null) {
                return false;
            }
            return !this.rangeEnd.isBefore(other.rangeStart) && !other.rangeEnd.isBefore(this.rangeStart);
        }

        public long distanceDays(AnchoredTemporalSpan other) {
            if (other == null || overlaps(other)) {
                return 0L;
            }
            if (this.rangeEnd.isBefore(other.rangeStart)) {
                return ChronoUnit.DAYS.between(this.rangeEnd, other.rangeStart);
            }
            return ChronoUnit.DAYS.between(other.rangeEnd, this.rangeStart);
        }
    }

    /**
     * 跨会话时间坍缩结果凭单。
     */
    public record CollapsedAnchorResult(
            AnchoredTemporalSpan collapsedSpan,
            boolean collapsedFromWeaker
    ) {
    }

    private static final String MONTH_REGEX =
            "(January|Jan\\.?|February|Feb\\.?|March|Mar\\.?|April|Apr\\.?|May|June|Jun\\.?|July|Jul\\.?|August|Aug\\.?|September|Sep\\.?|Sept\\.?|October|Oct\\.?|November|Nov\\.?|December|Dec\\.?)";

    private static final Pattern ISO_YMD_PATTERN = Pattern.compile(
            "\\b(20\\d{2}|19\\d{2})[-/](0?[1-9]|1[0-2])[-/](0?[1-9]|[12]\\d|3[01])\\b"
    );
    private static final Pattern MONTH_DAY_YEAR_PATTERN = Pattern.compile(
            "(?i)(?:\\bon\\s+)?" + MONTH_REGEX + "\\s+(\\d{1,2})(?:st|nd|rd|th)?\\s*,?\\s*(20\\d{2}|19\\d{2})\\b"
    );
    private static final Pattern DAY_MONTH_YEAR_PATTERN = Pattern.compile(
            "(?i)(?:\\bon\\s+)?(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?" + MONTH_REGEX + "\\s*,?\\s*(20\\d{2}|19\\d{2})\\b"
    );
    private static final Pattern SAME_DAY_PATTERN = Pattern.compile(
            "(?i)\\b(earlier\\s+today|this\\s+morning|this\\s+afternoon|this\\s+evening|right\\s+now|today|tonight)\\b"
    );
    private static final Pattern JUST_GOT_BACK_PATTERN = Pattern.compile(
            "(?i)\\bjust\\s+got\\s+back\\b"
    );
    private static final Pattern MONTH_DAY_NO_YEAR_PATTERN = Pattern.compile(
            "(?i)(?:\\bon\\s+)?" + MONTH_REGEX + "\\s+(\\d{1,2})(?:st|nd|rd|th)?\\b(?!\\s*,?\\s*\\d{4})"
    );
    private static final Pattern DAY_MONTH_NO_YEAR_PATTERN = Pattern.compile(
            "(?i)(?:\\bon\\s+)?(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?" + MONTH_REGEX + "\\b(?!\\s*,?\\s*\\d{4})"
    );
    private static final Pattern DAY_BEFORE_YESTERDAY_PATTERN = Pattern.compile(
            "(?i)\\bthe\\s+day\\s+before\\s+yesterday\\b"
    );
    private static final Pattern YESTERDAY_PATTERN = Pattern.compile(
            "(?i)\\b(yesterday|yesterady)\\b"
    );
    private static final Pattern LAST_WEEKDAY_PATTERN = Pattern.compile(
            "(?i)\\b(?:this\\s+past|last)\\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b"
    );
    private static final Pattern RELATIVE_COUNT_AGO_PATTERN = Pattern.compile(
            "(?i)\\b(a\\s+couple\\s+of|a|an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\\d+)\\s+(day|days|week|weeks|month|months|year|years)\\s+ago\\b"
    );
    private static final Pattern LAST_WEEK_PATTERN = Pattern.compile(
            "(?i)\\blast\\s+week\\b"
    );
    private static final Pattern LAST_WEEKEND_PATTERN = Pattern.compile(
            "(?i)\\b(?:this\\s+past|last)\\s+weekend\\b"
    );
    private static final Pattern MONTH_YEAR_COARSE_PATTERN = Pattern.compile(
            "(?i)\\b(?:(?:in|during|back\\s+in)\\s+" + MONTH_REGEX + "(?:\\s*,?\\s*(20\\d{2}|19\\d{2}))?|last\\s+" + MONTH_REGEX + ")\\b"
    );
    private static final Pattern LAST_MONTH_COARSE_PATTERN = Pattern.compile(
            "(?i)\\blast\\s+month\\b"
    );
    private static final Pattern PROSPECTIVE_CONTEXT_HINT = Pattern.compile(
            "(?i)\\b(?:next|upcoming|will|scheduled|booked\\s+for|flight\\s+on|flying\\s+on|wedding\\s+on|appointment\\s+on|plan(?:s|ning)?|spring\\s+break|i(?:'m|\\s+am)\\s+flying)\\b"
    );

    private static final Map<String, Integer> WORD_TO_NUM = Map.ofEntries(
            Map.entry("a", 1), Map.entry("an", 1), Map.entry("one", 1),
            Map.entry("two", 2), Map.entry("a couple of", 2), Map.entry("three", 3),
            Map.entry("four", 4), Map.entry("five", 5), Map.entry("six", 6),
            Map.entry("seven", 7), Map.entry("eight", 8), Map.entry("nine", 9),
            Map.entry("ten", 10), Map.entry("eleven", 11), Map.entry("twelve", 12)
    );

    private static final Map<String, Month> MONTH_BY_NAME = Map.ofEntries(
            Map.entry("january", Month.JANUARY), Map.entry("jan", Month.JANUARY),
            Map.entry("february", Month.FEBRUARY), Map.entry("feb", Month.FEBRUARY),
            Map.entry("march", Month.MARCH), Map.entry("mar", Month.MARCH),
            Map.entry("april", Month.APRIL), Map.entry("apr", Month.APRIL),
            Map.entry("may", Month.MAY),
            Map.entry("june", Month.JUNE), Map.entry("jun", Month.JUNE),
            Map.entry("july", Month.JULY), Map.entry("jul", Month.JULY),
            Map.entry("august", Month.AUGUST), Map.entry("aug", Month.AUGUST),
            Map.entry("september", Month.SEPTEMBER), Map.entry("sep", Month.SEPTEMBER), Map.entry("sept", Month.SEPTEMBER),
            Map.entry("october", Month.OCTOBER), Map.entry("oct", Month.OCTOBER),
            Map.entry("november", Month.NOVEMBER), Map.entry("nov", Month.NOVEMBER),
            Map.entry("december", Month.DECEMBER), Map.entry("dec", Month.DECEMBER)
    );

    private static final Map<String, DayOfWeek> DOW_BY_NAME = Map.of(
            "monday", DayOfWeek.MONDAY,
            "tuesday", DayOfWeek.TUESDAY,
            "wednesday", DayOfWeek.WEDNESDAY,
            "thursday", DayOfWeek.THURSDAY,
            "friday", DayOfWeek.FRIDAY,
            "saturday", DayOfWeek.SATURDAY,
            "sunday", DayOfWeek.SUNDAY
    );

    /**
     * 在单条子句上解析全部确定性时间线索，并依据 5 级精度格返回最精确的 {@link AnchoredTemporalSpan}。
     */
    public static AnchoredTemporalSpan resolveClauseAnchors(
            String clause,
            LocalDate sessionDate,
            LocalDate refDate,
            boolean futureHint
    ) {
        LocalDate safeSession = sessionDate != null ? sessionDate : (refDate != null ? refDate : LocalDate.now());
        if (clause == null || clause.isBlank()) {
            return fallbackSpan(safeSession, "");
        }

        List<AnchoredTemporalSpan> candidates = new ArrayList<>();

        // 1. EXPLICIT_YMD (rank 5)
        Matcher isoM = ISO_YMD_PATTERN.matcher(clause);
        while (isoM.find()) {
            LocalDate d = safeLocalDate(Integer.parseInt(isoM.group(1)),
                    Integer.parseInt(isoM.group(2)), Integer.parseInt(isoM.group(3)));
            if (d != null) {
                candidates.add(exactSpan(d, TemporalAnchorPrecision.EXPLICIT_YMD, false, null, null,
                        d.getMonthValue(), d.getDayOfMonth(), isoM.group(0)));
            }
        }
        Matcher mdyM = MONTH_DAY_YEAR_PATTERN.matcher(clause);
        while (mdyM.find()) {
            Month month = parseMonth(mdyM.group(1));
            int day = Integer.parseInt(mdyM.group(2));
            int year = Integer.parseInt(mdyM.group(3));
            LocalDate d = month != null ? safeLocalDate(year, month.getValue(), day) : null;
            if (d != null) {
                candidates.add(exactSpan(d, TemporalAnchorPrecision.EXPLICIT_YMD, false, null, null,
                        d.getMonthValue(), d.getDayOfMonth(), mdyM.group(0)));
            }
        }
        Matcher dmyM = DAY_MONTH_YEAR_PATTERN.matcher(clause);
        while (dmyM.find()) {
            int day = Integer.parseInt(dmyM.group(1));
            Month month = parseMonth(dmyM.group(2));
            int year = Integer.parseInt(dmyM.group(3));
            LocalDate d = month != null ? safeLocalDate(year, month.getValue(), day) : null;
            if (d != null) {
                candidates.add(exactSpan(d, TemporalAnchorPrecision.EXPLICIT_YMD, false, null, null,
                        d.getMonthValue(), d.getDayOfMonth(), dmyM.group(0)));
            }
        }

        // 2. EXPLICIT_SAME_DAY (rank 4)
        Matcher sameDayM = SAME_DAY_PATTERN.matcher(clause);
        if (sameDayM.find()) {
            candidates.add(exactSpan(safeSession, TemporalAnchorPrecision.EXPLICIT_SAME_DAY, false,
                    null, null, safeSession.getMonthValue(), safeSession.getDayOfMonth(), sameDayM.group(0)));
        }

        // 3. EXPLICIT_MD_INFERRED (rank 3, 保留 pastCandidate 与 futureCandidate 双候选解)
        boolean clauseProspective = futureHint || PROSPECTIVE_CONTEXT_HINT.matcher(clause).find();
        Matcher mdNoYear = MONTH_DAY_NO_YEAR_PATTERN.matcher(clause);
        while (mdNoYear.find()) {
            Month month = parseMonth(mdNoYear.group(1));
            int day = Integer.parseInt(mdNoYear.group(2));
            AnchoredTemporalSpan mdSpan = buildNoYearMonthDaySpan(safeSession, month, day, clauseProspective, mdNoYear.group(0));
            if (mdSpan != null) {
                candidates.add(mdSpan);
            }
        }
        Matcher dmNoYear = DAY_MONTH_NO_YEAR_PATTERN.matcher(clause);
        while (dmNoYear.find()) {
            int day = Integer.parseInt(dmNoYear.group(1));
            Month month = parseMonth(dmNoYear.group(2));
            AnchoredTemporalSpan dmSpan = buildNoYearMonthDaySpan(safeSession, month, day, clauseProspective, dmNoYear.group(0));
            if (dmSpan != null) {
                candidates.add(dmSpan);
            }
        }

        // 4. RELATIVE_EXACT (rank 3)
        Matcher dbyM = DAY_BEFORE_YESTERDAY_PATTERN.matcher(clause);
        if (dbyM.find()) {
            LocalDate d = safeSession.minusDays(2);
            candidates.add(exactSpan(d, TemporalAnchorPrecision.RELATIVE_EXACT, false, null, null,
                    d.getMonthValue(), d.getDayOfMonth(), dbyM.group(0)));
        }
        Matcher yestM = YESTERDAY_PATTERN.matcher(clause);
        if (yestM.find()) {
            LocalDate d = safeSession.minusDays(1);
            candidates.add(exactSpan(d, TemporalAnchorPrecision.RELATIVE_EXACT, false, null, null,
                    d.getMonthValue(), d.getDayOfMonth(), yestM.group(0)));
        }
        Matcher dowM = LAST_WEEKDAY_PATTERN.matcher(clause);
        while (dowM.find()) {
            DayOfWeek targetDow = DOW_BY_NAME.get(dowM.group(1).toLowerCase(Locale.ROOT));
            if (targetDow != null) {
                LocalDate d = safeSession.with(TemporalAdjusters.previous(targetDow));
                candidates.add(exactSpan(d, TemporalAnchorPrecision.RELATIVE_EXACT, false, null, null,
                        d.getMonthValue(), d.getDayOfMonth(), dowM.group(0)));
            }
        }
        Matcher agoM = RELATIVE_COUNT_AGO_PATTERN.matcher(clause);
        while (agoM.find()) {
            int qty = parseQuantity(agoM.group(1));
            String unit = agoM.group(2).toLowerCase(Locale.ROOT);
            LocalDate d = subtractUnit(safeSession, qty, unit);
            candidates.add(exactSpan(d, TemporalAnchorPrecision.RELATIVE_EXACT, false, null, null,
                    d.getMonthValue(), d.getDayOfMonth(), agoM.group(0)));
        }
        Matcher lwM = LAST_WEEK_PATTERN.matcher(clause);
        if (lwM.find()) {
            LocalDate d = safeSession.minusWeeks(1);
            candidates.add(exactSpan(d, TemporalAnchorPrecision.RELATIVE_EXACT, false, null, null,
                    d.getMonthValue(), d.getDayOfMonth(), lwM.group(0)));
        }

        // 5. COARSE_WEEKEND_OR_MONTH (rank 2)
        Matcher wkndM = LAST_WEEKEND_PATTERN.matcher(clause);
        if (wkndM.find()) {
            LocalDate prevSunday = safeSession.getDayOfWeek() == DayOfWeek.SUNDAY
                    ? safeSession.minusWeeks(1)
                    : safeSession.with(TemporalAdjusters.previous(DayOfWeek.SUNDAY));
            LocalDate prevSaturday = prevSunday.minusDays(1);
            candidates.add(new AnchoredTemporalSpan(
                    prevSaturday, prevSaturday, prevSunday,
                    TemporalAnchorPrecision.COARSE_WEEKEND_OR_MONTH,
                    false, prevSaturday, null,
                    prevSaturday.getMonthValue(), prevSaturday.getDayOfMonth(), wkndM.group(0)
            ));
        }
        Matcher myM = MONTH_YEAR_COARSE_PATTERN.matcher(clause);
        while (myM.find()) {
            String rawMatched = myM.group(0) != null ? myM.group(0).toLowerCase(Locale.ROOT) : "";
            boolean explicitRetrospective = rawMatched.startsWith("back in") || rawMatched.startsWith("last ");
            String mToken = myM.group(1) != null ? myM.group(1) : myM.group(3);
            String yToken = myM.group(2);
            Month month = parseMonth(mToken);
            if (month != null) {
                boolean inferred = (yToken == null || yToken.isBlank());
                int year;
                if (!inferred) {
                    year = Integer.parseInt(yToken);
                } else if (!explicitRetrospective && clauseProspective && month.getValue() < safeSession.getMonthValue()) {
                    // 前瞻计划语境中出现的未来跨年月份（如 2022-11 说 "trip ... in March"），向次年推演而非倒退为去年
                    year = safeSession.getYear() + 1;
                } else {
                    YearMonth ymThis = YearMonth.of(safeSession.getYear(), month);
                    year = ymThis.atEndOfMonth().isAfter(safeSession) && month.getValue() > safeSession.getMonthValue()
                            ? safeSession.getYear() - 1
                            : safeSession.getYear();
                }
                YearMonth ym = YearMonth.of(year, month);
                LocalDate first = ym.atDay(1);
                LocalDate last = ym.atEndOfMonth();
                candidates.add(new AnchoredTemporalSpan(
                        first, first, last,
                        TemporalAnchorPrecision.COARSE_WEEKEND_OR_MONTH,
                        inferred, first, inferred ? first.plusYears(1) : null,
                        month.getValue(), null, myM.group(0)
                ));
            }
        }
        Matcher lmM = LAST_MONTH_COARSE_PATTERN.matcher(clause);
        if (lmM.find()) {
            YearMonth ym = YearMonth.from(safeSession.minusMonths(1));
            LocalDate first = ym.atDay(1);
            LocalDate last = ym.atEndOfMonth();
            candidates.add(new AnchoredTemporalSpan(
                    first, first, last,
                    TemporalAnchorPrecision.COARSE_WEEKEND_OR_MONTH,
                    false, first, null,
                    ym.getMonthValue(), null, lmM.group(0)
            ));
        }

        if (candidates.isEmpty()) {
            Matcher jgb = JUST_GOT_BACK_PATTERN.matcher(clause);
            if (jgb.find()) {
                return exactSpan(safeSession, TemporalAnchorPrecision.EXPLICIT_SAME_DAY, false,
                        null, null, safeSession.getMonthValue(), safeSession.getDayOfMonth(), jgb.group(0));
            }
            return fallbackSpan(safeSession, "");
        }

        // 在全部候选中按精度等级降序、区间宽度升序（更窄更确凿）、非推算年份优先择优
        candidates.sort(Comparator
                .comparingInt((AnchoredTemporalSpan s) -> s.precision().rank()).reversed()
                .thenComparing((AnchoredTemporalSpan s) -> s.yearInferred())
                .thenComparingLong(AnchoredTemporalSpan::widthDays));
        return candidates.get(0);
    }

    /**
     * 跨会话强锚定时间坍缩算子（定理 20.1）：
     * (1) 将无年份推算月日的 {@code (pastCandidate, futureCandidate)} 向同等价类中高置信强锚点唯一坍缩；
     * (2) 按精度格排序取强锚点，并对一致子集求非空区间交集以单调收窄不确定度。
     */
    public static CollapsedAnchorResult collapseStrongestAnchor(
            List<AnchoredTemporalSpan> spans,
            List<LocalDate> sessionDates
    ) {
        if (spans == null || spans.isEmpty()) {
            return new CollapsedAnchorResult(fallbackSpan(LocalDate.now(), ""), false);
        }
        if (spans.size() == 1) {
            return new CollapsedAnchorResult(spans.get(0), false);
        }

        // 先识别高置信强锚点（EXPLICIT_YMD / EXPLICIT_SAME_DAY / 非推算精确点）
        List<AnchoredTemporalSpan> strongAnchors = new ArrayList<>();
        for (AnchoredTemporalSpan span : spans) {
            if (span.precision().rank() >= TemporalAnchorPrecision.EXPLICIT_SAME_DAY.rank()
                    || (!span.yearInferred() && span.widthDays() == 0 && span.precision() != TemporalAnchorPrecision.SESSION_FALLBACK)) {
                strongAnchors.add(span);
            }
        }

        // 检查无年份推算日期（如 "on February 10th"）是否被同等价类的强锚（如 "today" at 2023-02-10）精确捕获
        List<AnchoredTemporalSpan> normalizedSpans = new ArrayList<>(spans.size());
        boolean collapsed = false;
        for (AnchoredTemporalSpan span : spans) {
            AnchoredTemporalSpan resolved = span;
            if (span.yearInferred() && !strongAnchors.isEmpty()) {
                for (AnchoredTemporalSpan strong : strongAnchors) {
                    if (matchesCandidateWithinTolerance(span, strong.anchorDate(), 2L)) {
                        resolved = strong;
                        collapsed = true;
                        break;
                    }
                }
            }
            normalizedSpans.add(resolved);
        }

        // 选取全组最高精度主锚（rank DESC -> 非推算年优先 -> 区间宽度 ASC -> 日期 ASC）
        List<Integer> order = new ArrayList<>(normalizedSpans.size());
        for (int i = 0; i < normalizedSpans.size(); i++) {
            order.add(i);
        }
        order.sort((ia, ib) -> {
            AnchoredTemporalSpan a = normalizedSpans.get(ia);
            AnchoredTemporalSpan b = normalizedSpans.get(ib);
            int cmp = Integer.compare(b.precision().rank(), a.precision().rank());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Boolean.compare(a.yearInferred(), b.yearInferred());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Long.compare(a.widthDays(), b.widthDays());
            if (cmp != 0) {
                return cmp;
            }
            LocalDate sa = (sessionDates != null && ia < sessionDates.size()) ? sessionDates.get(ia) : a.anchorDate();
            LocalDate sb = (sessionDates != null && ib < sessionDates.size()) ? sessionDates.get(ib) : b.anchorDate();
            return sa.compareTo(sb);
        });

        AnchoredTemporalSpan best = normalizedSpans.get(order.get(0));
        // 若存在比主锚精度更低但在同组内的非回退节点，标记发生了弱锚向强锚的坍缩
        for (AnchoredTemporalSpan original : spans) {
            if (original.precision().rank() < best.precision().rank()
                    || (original.yearInferred() && !best.yearInferred())
                    || !original.anchorDate().equals(best.anchorDate())) {
                collapsed = true;
                break;
            }
        }

        // 定理 20.1 区间交集单调收缩：在所有非 SESSION_FALLBACK 一致提及上求交集
        LocalDate interStart = best.rangeStart();
        LocalDate interEnd = best.rangeEnd();
        boolean narrowed = false;
        for (AnchoredTemporalSpan span : normalizedSpans) {
            if (span.precision() == TemporalAnchorPrecision.SESSION_FALLBACK) {
                continue;
            }
            LocalDate candStart = interStart.isAfter(span.rangeStart()) ? interStart : span.rangeStart();
            LocalDate candEnd = interEnd.isBefore(span.rangeEnd()) ? interEnd : span.rangeEnd();
            if (!candEnd.isBefore(candStart)) {
                if (ChronoUnit.DAYS.between(candStart, candEnd) < ChronoUnit.DAYS.between(interStart, interEnd)) {
                    narrowed = true;
                }
                interStart = candStart;
                interEnd = candEnd;
            }
        }

        if (narrowed) {
            long halfSpan = ChronoUnit.DAYS.between(interStart, interEnd) / 2;
            LocalDate midAnchor = interStart.plusDays(halfSpan);
            AnchoredTemporalSpan intersected = new AnchoredTemporalSpan(
                    midAnchor, interStart, interEnd,
                    best.precision(), best.yearInferred(),
                    best.pastCandidate(), best.futureCandidate(),
                    midAnchor.getMonthValue(), midAnchor.getDayOfMonth(),
                    best.rawExpression()
            );
            return new CollapsedAnchorResult(intersected, true);
        }
        return new CollapsedAnchorResult(best, collapsed);
    }

    /**
     * 判断推算日期的双候选解 {@code (pastCandidate, futureCandidate)} 是否与给定强锚日期在容差天数内一致。
     */
    public static boolean matchesCandidateWithinTolerance(
            AnchoredTemporalSpan inferredSpan,
            LocalDate strongDate,
            long maxToleranceDays
    ) {
        if (inferredSpan == null || strongDate == null) {
            return false;
        }
        if (inferredSpan.pastCandidate() != null
                && Math.abs(ChronoUnit.DAYS.between(inferredSpan.pastCandidate(), strongDate)) <= maxToleranceDays) {
            return true;
        }
        if (inferredSpan.futureCandidate() != null
                && Math.abs(ChronoUnit.DAYS.between(inferredSpan.futureCandidate(), strongDate)) <= maxToleranceDays) {
            return true;
        }
        return inferredSpan.explicitMonth() != null
                && inferredSpan.explicitDay() != null
                && inferredSpan.explicitMonth() == strongDate.getMonthValue()
                && Math.abs(inferredSpan.explicitDay() - strongDate.getDayOfMonth()) <= maxToleranceDays;
    }

    private static AnchoredTemporalSpan buildNoYearMonthDaySpan(
            LocalDate sessionDate,
            Month month,
            int day,
            boolean prospectiveHint,
            String rawExpr
    ) {
        if (month == null || day < 1 || day > 31) {
            return null;
        }
        LocalDate pastCand = findNearestValidDate(sessionDate, month.getValue(), day, false);
        LocalDate futureCand = findNearestValidDate(sessionDate, month.getValue(), day, true);
        if (pastCand == null && futureCand == null) {
            return null;
        }
        if (pastCand == null) {
            pastCand = futureCand;
        }
        if (futureCand == null) {
            futureCand = pastCand;
        }
        LocalDate chosen = (prospectiveHint && !futureCand.isBefore(sessionDate)) ? futureCand : pastCand;
        return new AnchoredTemporalSpan(
                chosen, chosen, chosen,
                TemporalAnchorPrecision.EXPLICIT_MD_INFERRED,
                true, pastCand, futureCand,
                month.getValue(), day, rawExpr
        );
    }

    private static LocalDate findNearestValidDate(LocalDate baseDate, int month, int day, boolean forward) {
        int baseYear = baseDate.getYear();
        for (int delta = 0; delta <= 8; delta++) {
            int y = forward ? (baseYear + delta) : (baseYear - delta);
            LocalDate cand = safeLocalDate(y, month, day);
            if (cand == null) {
                continue;
            }
            if (forward) {
                if (cand.isAfter(baseDate)) {
                    return cand;
                }
            } else {
                if (!cand.isAfter(baseDate)) {
                    return cand;
                }
            }
        }
        return null;
    }

    private static AnchoredTemporalSpan exactSpan(
            LocalDate date,
            TemporalAnchorPrecision precision,
            boolean yearInferred,
            LocalDate pastCandidate,
            LocalDate futureCandidate,
            Integer month,
            Integer day,
            String rawExpression
    ) {
        return new AnchoredTemporalSpan(
                date, date, date, precision, yearInferred,
                pastCandidate, futureCandidate, month, day, rawExpression
        );
    }

    private static AnchoredTemporalSpan fallbackSpan(LocalDate sessionDate, String raw) {
        return new AnchoredTemporalSpan(
                sessionDate, sessionDate, sessionDate,
                TemporalAnchorPrecision.SESSION_FALLBACK,
                false, null, null,
                sessionDate.getMonthValue(), sessionDate.getDayOfMonth(), raw
        );
    }

    private static Month parseMonth(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim().replace(".", "").toLowerCase(Locale.ROOT);
        return MONTH_BY_NAME.get(key);
    }

    private static LocalDate safeLocalDate(int year, int month, int day) {
        if (month < 1 || month > 12 || day < 1) {
            return null;
        }
        int maxDay = Month.of(month).length(Year.isLeap(year));
        if (day > maxDay) {
            return null;
        }
        return LocalDate.of(year, month, day);
    }

    private static int parseQuantity(String raw) {
        String lower = raw != null ? raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ") : "";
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
}
