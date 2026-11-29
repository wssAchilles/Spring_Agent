package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.speculative.CanonicalPrefetchKey;
import tech.qiantong.qknow.hermes.cognitive.speculative.LatticeGatedSpeculativePrefetcher;
import tech.qiantong.qknow.hermes.cognitive.speculative.SpeculativeBatchConsumeOutcome;
import tech.qiantong.qknow.hermes.cognitive.tool.BatchParallelReadCoordinator;
import tech.qiantong.qknow.hermes.transaction.frontier.ToolSideEffectTier;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 21.1 (LG-STP v2 + BPR-LM v2)：规范化安全格投机预取与批量只读拆包契约单测。
 */
class Phase21_1CanonicalSpeculativeBatchPrefetchContractTest {

    @Test
    void canonicalKeyDecouplesFocusQueryAndEnforcesSafetyLatticeAndSingleConsume() {
        CanonicalPrefetchKey k1 = new CanonicalPrefetchKey("passage_read", "  Calvin Coolidge  ");
        CanonicalPrefetchKey k2 = new CanonicalPrefetchKey("PASSAGE_READ", "calvin coolidge");
        assertEquals(k1.toSlotKey(), k2.toSlotKey());
        assertEquals("PASSAGE_READ::calvin coolidge", k1.toSlotKey());

        LatticeGatedSpeculativePrefetcher prefetcher = new LatticeGatedSpeculativePrefetcher();
        try {
            // 1. 安全格严禁不可逆或低置信度投机预取
            assertFalse(prefetcher.scheduleCanonicalReadPrefetch(
                    "req-p21-1", LatticeGatedSpeculativePrefetcher.FAMILY_PASSAGE_READ,
                    "Unsafe Action", 0.95, ToolSideEffectTier.IRREVERSIBLE, () -> "blocked"
            ));
            assertFalse(prefetcher.scheduleCanonicalReadPrefetch(
                    "req-p21-1", LatticeGatedSpeculativePrefetcher.FAMILY_PASSAGE_READ,
                    "Low Conf Doc", 0.40, ToolSideEffectTier.BUFFERABLE, () -> "blocked"
            ));
            assertEquals(2L, prefetcher.getTotalSafetyLatticeBlocks());

            // 2. Turn-0 调度规范化只读预取后，单读工具即使带有全新 focus_query 参数也必须命中
            AtomicInteger supplierCalls = new AtomicInteger(0);
            assertTrue(prefetcher.scheduleCanonicalReadPrefetch(
                    "req-p21-1", LatticeGatedSpeculativePrefetcher.FAMILY_PASSAGE_READ,
                    "Plymouth Notch", 0.82, ToolSideEffectTier.BUFFERABLE,
                    () -> {
                        supplierCalls.incrementAndGet();
                        return "Calvin Coolidge was born in Plymouth Notch, Vermont on July 4, 1872.";
                    }
            ));

            String hit1 = prefetcher.consumeCanonicalReadIfReady(
                    "req-p21-1", "read_passage_chunk",
                    "{\"title\":\"Plymouth Notch\",\"focus_query\":\"birthplace and date\"}",
                    ToolSideEffectTier.BUFFERABLE, 400L,
                    raw -> "[FOCUSED] " + raw
            );
            assertNotNull(hit1);
            assertTrue(hit1.startsWith("[FOCUSED] "));
            assertTrue(hit1.contains("Plymouth Notch, Vermont"));
            assertEquals(1, supplierCalls.get());
            assertEquals(1L, prefetcher.getTotalCacheHits());

            // 3. 同一请求同一规范化槽位不可被重复消费或误触发补拉
            String hit2 = prefetcher.consumeCanonicalReadIfReady(
                    "req-p21-1", "read_passage_chunk",
                    "{\"title\":\"plymouth notch\",\"focus_query\":\"another query\"}",
                    ToolSideEffectTier.BUFFERABLE, 50L,
                    raw -> raw
            );
            assertNull(hit2);
            assertEquals(1, supplierCalls.get());

            // 4. 不可逆声明调用严禁消费投机结果，批量拆包触发安全格阻断计数
            assertTrue(prefetcher.scheduleCanonicalReadPrefetch(
                    "req-p21-1", LatticeGatedSpeculativePrefetcher.FAMILY_PASSAGE_READ,
                    "Restricted Doc", 0.85, ToolSideEffectTier.BUFFERABLE, () -> "sensitive content"
            ));
            String blockedConsume = prefetcher.consumeCanonicalReadIfReady(
                    "req-p21-1", "read_passage_chunk",
                    "{\"title\":\"Restricted Doc\"}",
                    ToolSideEffectTier.IRREVERSIBLE, 50L,
                    raw -> raw
            );
            assertNull(blockedConsume);
            SpeculativeBatchConsumeOutcome blockedBatch = prefetcher.consumeBatchReadWithSpeculativeFallback(
                    "req-p21-1", List.of("Restricted Doc"), "audit",
                    ToolSideEffectTier.IRREVERSIBLE, 50L,
                    t -> raw -> raw, t -> () -> "should not execute"
            );
            assertEquals(0, blockedBatch.speculativeHits());
            assertEquals(3L, prefetcher.getTotalSafetyLatticeBlocks());
        } finally {
            prefetcher.clearRequest("req-p21-1");
        }
    }

    @Test
    void batchReadUnpacksMixedPrefetchHitsAndVirtualThreadFallbacksInExactOrder() {
        LatticeGatedSpeculativePrefetcher prefetcher = new LatticeGatedSpeculativePrefetcher();
        BatchParallelReadCoordinator coordinator = new BatchParallelReadCoordinator();
        try {
            // 仅预取标题 A 与 C；标题 B 未预取将走虚拟线程并发补拉
            assertTrue(prefetcher.scheduleCanonicalReadPrefetch(
                    "req-p21-batch", LatticeGatedSpeculativePrefetcher.FAMILY_PASSAGE_READ,
                    "Alpha Entity", 0.88, ToolSideEffectTier.BUFFERABLE,
                    () -> "Alpha raw evidence text"
            ));
            assertTrue(prefetcher.scheduleCanonicalReadPrefetch(
                    "req-p21-batch", LatticeGatedSpeculativePrefetcher.FAMILY_PASSAGE_READ,
                    "Gamma Entity", 0.79, ToolSideEffectTier.BUFFERABLE,
                    () -> "Gamma raw evidence text"
            ));

            List<String> titles = List.of("Alpha Entity", "Beta Entity", "Gamma Entity");
            SpeculativeBatchConsumeOutcome outcome = prefetcher.consumeBatchReadWithSpeculativeFallback(
                    "req-p21-batch",
                    titles,
                    "bridge fact",
                    ToolSideEffectTier.BUFFERABLE,
                    400L,
                    title -> raw -> title + "::" + raw,
                    title -> () -> "Fallback fetched content for " + title
            );

            assertEquals(3, outcome.requestedTitles());
            assertEquals(2, outcome.speculativeHits());
            assertEquals(1, outcome.fallbackMisses());
            assertEquals(3, outcome.orderedResults().size());
            assertEquals("Alpha Entity::Alpha raw evidence text", outcome.orderedResults().get(0));
            assertEquals("Fallback fetched content for Beta Entity", outcome.orderedResults().get(1));
            assertEquals("Gamma Entity::Gamma raw evidence text", outcome.orderedResults().get(2));
            assertTrue(outcome.savedLatencyMs() >= 0L);

            // 验证 BatchParallelReadCoordinator.executeOrderedWithPrefetch 与预取协同保序
            assertTrue(prefetcher.scheduleCanonicalReadPrefetch(
                    "req-p21-bpr", LatticeGatedSpeculativePrefetcher.FAMILY_PASSAGE_READ,
                    "Delta Doc", 0.90, ToolSideEffectTier.BUFFERABLE,
                    () -> "Delta prefetched"
            ));
            List<BatchParallelReadCoordinator.ToolInvocationTask> tasks = List.of(
                    new BatchParallelReadCoordinator.ToolInvocationTask(
                            "c1", "read_passage_chunk",
                            "{\"title\":\"Delta Doc\",\"focus_query\":\"year\"}",
                            ToolSideEffectTier.BUFFERABLE,
                            () -> "Delta fallback should not run"
                    ),
                    new BatchParallelReadCoordinator.ToolInvocationTask(
                            "c2", "read_passage_chunk",
                            "{\"title\":\"Epsilon Doc\",\"focus_query\":\"city\"}",
                            ToolSideEffectTier.BUFFERABLE,
                            () -> "Epsilon fresh fetch"
                    )
            );
            BatchParallelReadCoordinator.BatchPrefetchExecutionOutcome bprOutcome =
                    coordinator.executeOrderedWithPrefetch(
                            "req-p21-bpr", tasks, Duration.ofSeconds(2), prefetcher, 400L
                    );
            assertEquals(1, bprOutcome.speculativeHitTasks());
            assertEquals(List.of("Delta prefetched", "Epsilon fresh fetch"), bprOutcome.orderedResults());
            assertEquals(1, bprOutcome.receipt().totalTasks());
            assertNotNull(prefetcher.getTelemetryStats().get("speculativeHitRate"));
        } finally {
            prefetcher.clearRequest("req-p21-batch");
            prefetcher.clearRequest("req-p21-bpr");
        }
    }
}
