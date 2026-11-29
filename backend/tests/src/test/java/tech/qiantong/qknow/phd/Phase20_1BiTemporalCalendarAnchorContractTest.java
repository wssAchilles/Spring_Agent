package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.AnchoredTemporalSpan;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.CollapsedAnchorResult;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.TemporalAnchorPrecision;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 20.1 (H-NSCDS v15, BTR-EA) 双时态历法精度格与跨会话强锚定时间坍缩契约单测（定理 20.1）。
 */
class Phase20_1BiTemporalCalendarAnchorContractTest {

    @Test
    void parsesExplicitCalendarDatesWeekendsAndLeapYearBoundariesWithPrecisionLattice() {
        LocalDate refDate = LocalDate.of(2023, 4, 1);

        // 1. 显式月日 + 倒序日月
        LocalDate sessionMar26 = LocalDate.of(2023, 3, 26);
        AnchoredTemporalSpan feb26 = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "I attended the charity marathon on February 26th with my friends.", sessionMar26, refDate, false);
        assertEquals(LocalDate.of(2023, 2, 26), feb26.anchorDate());
        assertEquals(TemporalAnchorPrecision.EXPLICIT_MD_INFERRED, feb26.precision());
        assertTrue(feb26.yearInferred());

        AnchoredTemporalSpan mar19 = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "I hosted a dinner party on the 19th of March.", sessionMar26, refDate, false);
        assertEquals(LocalDate.of(2023, 3, 19), mar19.anchorDate());
        assertTrue(feb26.anchorDate().isBefore(mar19.anchorDate()));

        // 2. 完整年月日最高精度 EXPLICIT_YMD (rank 5) > EXPLICIT_SAME_DAY (rank 4) > EXPLICIT_MD_INFERRED (rank 3)
        AnchoredTemporalSpan fullYmd = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "Flight booked on Feb 10, 2023 from JFK to LAX.", sessionMar26, refDate, false);
        assertEquals(LocalDate.of(2023, 2, 10), fullYmd.anchorDate());
        assertEquals(TemporalAnchorPrecision.EXPLICIT_YMD, fullYmd.precision());
        assertFalse(fullYmd.yearInferred());

        AnchoredTemporalSpan todaySpan = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "I just got back from a terrible flight today.", LocalDate.of(2023, 2, 10), refDate, false);
        assertEquals(LocalDate.of(2023, 2, 10), todaySpan.anchorDate());
        assertEquals(TemporalAnchorPrecision.EXPLICIT_SAME_DAY, todaySpan.precision());

        assertTrue(fullYmd.precision().rank() > todaySpan.precision().rank());
        assertTrue(todaySpan.precision().rank() > feb26.precision().rank());

        // 3. 相对星期与周末解析
        LocalDate wedSession = LocalDate.of(2023, 3, 22);
        AnchoredTemporalSpan lastSunday = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "I visited the museum last Sunday.", wedSession, refDate, false);
        assertEquals(LocalDate.of(2023, 3, 19), lastSunday.anchorDate());
        assertEquals(TemporalAnchorPrecision.RELATIVE_EXACT, lastSunday.precision());

        AnchoredTemporalSpan lastWeekend = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "We went hiking last weekend.", wedSession, refDate, false);
        assertEquals(LocalDate.of(2023, 3, 18), lastWeekend.rangeStart());
        assertEquals(LocalDate.of(2023, 3, 19), lastWeekend.rangeEnd());
        assertEquals(TemporalAnchorPrecision.COARSE_WEEKEND_OR_MONTH, lastWeekend.precision());

        // 4. 纯月份与相对前天/数周前
        AnchoredTemporalSpan inAug = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "I completed my internship in August.", LocalDate.of(2023, 1, 15), refDate, false);
        assertEquals(LocalDate.of(2022, 8, 1), inAug.rangeStart());
        assertEquals(LocalDate.of(2022, 8, 31), inAug.rangeEnd());

        AnchoredTemporalSpan dby = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "I received the package the day before yesterday.", wedSession, refDate, false);
        assertEquals(LocalDate.of(2023, 3, 20), dby.anchorDate());

        // 5. 闰年 2 月 29 日双候选安全跨越 ±4 年边界（绝不抛 DateTimeException）
        AnchoredTemporalSpan leapSpan = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "Special summit scheduled on February 29th.", LocalDate.of(2023, 5, 1), refDate, false);
        assertEquals(LocalDate.of(2020, 2, 29), leapSpan.pastCandidate());
        assertEquals(LocalDate.of(2024, 2, 29), leapSpan.futureCandidate());
    }

    @Test
    void collapsesCrossSessionNoYearDateTowardStrongAnchorSymmetrically() {
        LocalDate refDate = LocalDate.of(2023, 3, 2);
        // 复现共性跨会话无年份困境：S1 [2023-01-15] 提及无年份 February 10th，S3 [2023-02-10] 提及 today
        AnchoredTemporalSpan s1Mention = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "On my flight from New York to Los Angeles on February 10th, the seat was broken.",
                LocalDate.of(2023, 1, 15), refDate, false);
        assertEquals(LocalDate.of(2022, 2, 10), s1Mention.pastCandidate());
        assertEquals(LocalDate.of(2023, 2, 10), s1Mention.futureCandidate());
        assertTrue(s1Mention.yearInferred());

        AnchoredTemporalSpan s3Mention = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "I had a terrible American Airlines flight from New York to Los Angeles today.",
                LocalDate.of(2023, 2, 10), refDate, false);
        assertEquals(TemporalAnchorPrecision.EXPLICIT_SAME_DAY, s3Mention.precision());
        assertFalse(s3Mention.yearInferred());

        // 无论输入顺序是 (S1, S3) 还是 (S3, S1)，必须唯一坍缩至强锚定精确日期 2023-02-10
        CollapsedAnchorResult forward = BiTemporalCalendarAnchorResolver.collapseStrongestAnchor(
                List.of(s1Mention, s3Mention),
                List.of(LocalDate.of(2023, 1, 15), LocalDate.of(2023, 2, 10)));
        CollapsedAnchorResult reverse = BiTemporalCalendarAnchorResolver.collapseStrongestAnchor(
                List.of(s3Mention, s1Mention),
                List.of(LocalDate.of(2023, 2, 10), LocalDate.of(2023, 1, 15)));

        assertEquals(LocalDate.of(2023, 2, 10), forward.collapsedSpan().anchorDate());
        assertEquals(LocalDate.of(2023, 2, 10), reverse.collapsedSpan().anchorDate());
        assertTrue(forward.collapsedFromWeaker());
        assertTrue(reverse.collapsedFromWeaker());
    }

    @Test
    void shrinksIntervalWidthMonotonicallyUnderConsistentIntersection() {
        LocalDate refDate = LocalDate.of(2023, 4, 1);
        LocalDate sess = LocalDate.of(2023, 3, 22);
        AnchoredTemporalSpan weekendCoarse = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "We celebrated last weekend.", sess, refDate, false);
        AnchoredTemporalSpan sundayExact = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "We celebrated last Sunday.", sess, refDate, false);

        assertEquals(1L, weekendCoarse.widthDays());
        assertEquals(0L, sundayExact.widthDays());

        CollapsedAnchorResult intersected = BiTemporalCalendarAnchorResolver.collapseStrongestAnchor(
                List.of(weekendCoarse, sundayExact), List.of(sess, sess));
        assertEquals(0L, intersected.collapsedSpan().widthDays());
        assertEquals(LocalDate.of(2023, 3, 19), intersected.collapsedSpan().anchorDate());
        assertTrue(intersected.collapsedFromWeaker());
    }

    @Test
    void advancesProspectiveMonthToNextYearWithoutContaminatingPastMonthRetrospection() {
        LocalDate refDate = LocalDate.of(2023, 3, 2);
        // 前瞻语境：2022-11-17 说 "planning a spring break trip to Fort Lauderdale in March" -> 必须指向 2023-03，绝不可倒退为 2022-03
        AnchoredTemporalSpan futureMarch = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "I'm also planning a spring break trip to Fort Lauderdale in March.",
                LocalDate.of(2022, 11, 17), refDate, false);
        assertEquals(LocalDate.of(2023, 3, 1), futureMarch.rangeStart());
        assertEquals(LocalDate.of(2023, 3, 31), futureMarch.rangeEnd());

        // 显式回顾语境："back in August" on 2023-01-15 -> 依然保持 2022-08
        AnchoredTemporalSpan retroAug = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                "We met back in August during orientation.",
                LocalDate.of(2023, 1, 15), refDate, false);
        assertEquals(LocalDate.of(2022, 8, 1), retroAug.rangeStart());
    }
}
