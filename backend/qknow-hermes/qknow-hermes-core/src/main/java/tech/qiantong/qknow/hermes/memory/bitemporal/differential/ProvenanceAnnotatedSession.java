package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import java.util.List;

/**
 * H-NSCDS v10 (Phase 15.3, SP-DCA) 全会话角色溯源与日历锚定结果。
 *
 * @param sessionId                会话标识
 * @param sessionIsoDate           会话权威 ISO 日期
 * @param sessionDayOfWeek         会话真实星期
 * @param exactSessionDaysFromRef  会话日期距参考日精确整数天数差
 * @param fullAnnotatedContent     全会话角色隔离与幂等时间锚定后全文
 * @param turns                    按字符偏移索引的话语轮次序列
 * @param resolvedDates            所有权威 USER 侧消解的确定性日历凭单
 * @param idempotentSkipTriggered  是否命中幂等守卫跳过重复重写
 */
public record ProvenanceAnnotatedSession(
        String sessionId,
        String sessionIsoDate,
        String sessionDayOfWeek,
        long exactSessionDaysFromRef,
        String fullAnnotatedContent,
        List<SpeakerUtteranceTurn> turns,
        List<CalendarArithmeticReceipt> resolvedDates,
        boolean idempotentSkipTriggered
) {
}
