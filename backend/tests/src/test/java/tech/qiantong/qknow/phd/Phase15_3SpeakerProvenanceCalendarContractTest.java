package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ProvenanceAnnotatedSession;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.SpeakerProvenanceCalendarEngine;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 15.3 (SP-DCA) 发言者溯源隔离、滑窗角色延续与确定性 ISO 日历算术零双重偏移契约单测。
 */
class Phase15_3SpeakerProvenanceCalendarContractTest {

    @Test
    void isolatesAssistantTimeMentionsAndComputesExactCalendarArithmeticWithStrictIdempotence() {
        SpeakerProvenanceCalendarEngine engine = new SpeakerProvenanceCalendarEngine();

        long refMs = Instant.parse("2023-08-05T23:49:00Z").toEpochMilli();
        long sessMs = Instant.parse("2023-07-15T04:39:00Z").toEpochMilli();

        // 模拟 LONGMEM-gpt4_85da3956 真实污染场景：assistant 误含 "three weeks ago"，user 同行含两处时间表达式
        String rawSession = """
                user: We went to Universal Studios Hollywood on July 14 and also saw a show a couple of weeks ago!
                assistant: Glad you liked Universal Studios! I didn't know you went to Universal Studios Hollywood three weeks ago.
                user: Yes, and last Friday we also bought souvenirs, and we plan to visit again next week.
                """;

        ProvenanceAnnotatedSession res = engine.annotateFullSessionOnce(
                "sess-summer", rawSession, "2023/07/15 (Tue) 04:39", sessMs, refMs
        );
        assertFalse(res.idempotentSkipTriggered());
        assertEquals("2023-07-15", res.sessionIsoDate());
        assertEquals("SATURDAY", res.sessionDayOfWeek(), "即使原文本错标 (Tue)，LocalDate 必须自动纠偏为真实 SATURDAY");
        assertEquals(21L, res.exactSessionDaysFromRef(), "2023-07-15 距 2023-08-05 必须精确为 21 天");

        // 1. assistant 的 "three weeks ago" 严禁出现 ResolvedDate，且须被打上紧凑隔离警告头
        String annText = res.fullAnnotatedContent();
        String[] annLines = annText.split("\\r?\\n");
        assertFalse(annLines[1].contains("ResolvedDate:"), "ASSISTANT 轮次严禁注入用户事实时间锚标");
        assertTrue(annLines[1].contains(SpeakerProvenanceCalendarEngine.ASSISTANT_TIME_IGNORE_TAG));

        // 2. user 第一行同行 2 处相对/绝对时间必须全部被解析（July 14 -> 2023-07-14；a couple of weeks ago -> 2023-07-01）
        assertTrue(annLines[0].contains("2023-07-14"));
        assertTrue(annLines[0].contains("2023-07-01"));

        // 3. last Friday anchored to 2023-07-15 (Saturday) -> 2023-07-14，同时该句含 "plan to ... next week" 受将来计划保护
        assertTrue(annLines[2].contains("FuturePlanBounded"), "包含 plan to / next week 的行须保留未来计划边界保护");

        // 4. 跨会话日历台账渲染必须含精确天数与整周换算
        String ledger = engine.renderCalendarLedgerBlock(List.of(res), LocalDate.of(2023, 8, 5), 6);
        assertTrue(ledger.contains("<calendar_arithmetic_ledger"));
        assertTrue(ledger.contains("2023-07-01"));

        // 5. 严格幂等律：二次调用文本 100% 不变，禁止产生双重偏移
        ProvenanceAnnotatedSession secondPass = engine.annotateFullSessionOnce(
                "sess-summer", annText, "2023/07/15", sessMs, refMs
        );
        assertTrue(secondPass.idempotentSkipTriggered());
        assertEquals(annText, secondPass.fullAnnotatedContent(), "SP-DCA 必须严格满足 A(A(x)) == A(x) 幂等律");
    }

    @Test
    void injectsSpeakerContinuationHeadersWhenMultiWindowExtractsMidTurnAssistantChunks() {
        SpeakerProvenanceCalendarEngine engine = new SpeakerProvenanceCalendarEngine();
        long sessMs = LocalDate.of(2023, 7, 15).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        long refMs = LocalDate.of(2023, 8, 5).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();

        String filler = "Additional general recommendation context about park rides, ticket tiers, snacks, and queues. ".repeat(22);
        String longSession = "user: Let's talk about theme parks.\n"
                + "assistant: Here is a very long guide on Six Flags tickets. " + filler
                + "TARGET_MID_ASSISTANT_TOKEN You might have visited Summer Nights three weeks ago according to general advice.\n"
                + "user: Actually I went to Summer Nights for real on 2023-07-15.";

        ProvenanceAnnotatedSession session = engine.annotateFullSessionOnce(
                "sess-long-mid", longSession, "2023/07/15", sessMs, refMs
        );
        assertFalse(session.fullAnnotatedContent().contains("ResolvedDate: 2023-06-24"),
                "assistant 中的 three weeks ago 绝不能被解析为 2023-06-24");

        // 从中段抽取含 TARGET_MID_ASSISTANT_TOKEN 的聚焦窗口（避开 assistant: 开头行）
        String windowed = engine.extractSpeakerPreservingWindows(
                session, "TARGET_MID_ASSISTANT_TOKEN park rides", 1600, 650, 2, false
        );
        assertTrue(windowed.contains("TARGET_MID_ASSISTANT_TOKEN"));
        assertTrue(windowed.contains("[SpeakerContinued: ASSISTANT]"),
                "滑窗从 assistant 轮中段切入时必须强制恢复发言者角色延续标签！");

        Map<String, Object> stats = engine.getTelemetryStats();
        assertTrue(((Number) stats.get("speakerContinuationsInjected")).longValue() >= 1L);
        assertTrue(((Number) stats.get("assistantTurnsIsolated")).longValue() >= 1L);
    }
}
