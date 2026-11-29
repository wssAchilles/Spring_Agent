package tech.qiantong.qknow.hermes.cognitive.speculative;

import java.util.List;
import java.util.Objects;

/**
 * 批量只读工具拆包消费不可变凭单（Phase 21 LG-STP v2）。
 * <p>
 * 严格记录单次 {@code batch_read_passages} 调用拆包后命中的预取数、虚拟线程补拉数、节省延迟毫秒数，
 * 并保证 {@code orderedResults} 与输入标题下标 {@code 0..N-1} 严格保序同构。
 * </p>
 */
public record SpeculativeBatchConsumeOutcome(
        String requestId,
        int requestedTitles,
        int speculativeHits,
        int fallbackMisses,
        long savedLatencyMs,
        List<String> orderedResults
) {
    public SpeculativeBatchConsumeOutcome {
        requestId = requestId != null ? requestId : "";
        requestedTitles = Math.max(0, requestedTitles);
        speculativeHits = Math.max(0, speculativeHits);
        fallbackMisses = Math.max(0, fallbackMisses);
        savedLatencyMs = Math.max(0L, savedLatencyMs);
        orderedResults = List.copyOf(Objects.requireNonNullElse(orderedResults, List.of()));
    }
}
