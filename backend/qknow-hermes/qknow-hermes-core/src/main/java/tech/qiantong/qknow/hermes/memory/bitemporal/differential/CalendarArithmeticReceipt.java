package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

/**
 * H-NSCDS v10 (Phase 15.3, SP-DCA) 确定性 ISO-8601 日历算术求值凭单。
 *
 * @param sessionId          所属会话标识
 * @param rawExpression      原始时间短语
 * @param sessionIsoDate     会话权威 ISO 日期
 * @param sessionDayOfWeek   会话真实星期（由 LocalDate 自动纠偏计算）
 * @param resolvedIsoDate    消解后的事件绝对 ISO 日期
 * @param resolvedDayOfWeek  消解后日期的真实星期
 * @param exactDaysFromRef   距参考基准日 exact ChronoUnit.DAYS 天数差
 * @param withinPast7Days    是否严格落入最近 7 天窗口
 * @param withinPast30Days   是否严格落入最近 30 天窗口
 * @param futurePlanProtected 是否受未来计划词保护未篡改为过去事件
 */
public record CalendarArithmeticReceipt(
        String sessionId,
        String rawExpression,
        String sessionIsoDate,
        String sessionDayOfWeek,
        String resolvedIsoDate,
        String resolvedDayOfWeek,
        long exactDaysFromRef,
        boolean withinPast7Days,
        boolean withinPast30Days,
        boolean futurePlanProtected
) {
}
