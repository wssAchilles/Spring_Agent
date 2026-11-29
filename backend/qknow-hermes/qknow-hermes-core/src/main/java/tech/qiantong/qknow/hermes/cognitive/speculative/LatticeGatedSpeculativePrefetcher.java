package tech.qiantong.qknow.hermes.cognitive.speculative;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import tech.qiantong.qknow.hermes.transaction.frontier.ToolSideEffectTier;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 安全格约束的模式感知投机工具预取器（LG-STP，对应 Phase 7 原创架构机制三，Phase 21 演进至 LG-STP v2）。
 * <p>
 * 核心机制：
 * 1. 仅允许对 {@link ToolSideEffectTier#BUFFERABLE} 只读检索类工具开启思考期并发预取；
 * 2. 一旦匹配到 {@code EXTERNALIZED_REVERSIBLE} 或 {@code IRREVERSIBLE} 工具模式，确定性拦截并记录安全阻断计数；
 * 3. 基于 Java 21 虚拟线程（{@code newVirtualThreadPerTaskExecutor}）在思考输出空隙异步投机执行；
 * 4. Phase 21 (LG-STP v2) 新增按工具家族与规范标题索引的聚焦解耦预取及 {@code batch_read_passages} 批拆包并发补拉，
 *    支持在消费时刻以 {@code <1ms} 内存投影应用调用方的 {@code focus_query}，100% 保留原有精确 JSON 键匹配兼容性。
 * </p>
 */
public class LatticeGatedSpeculativePrefetcher {

    public static final String FAMILY_PASSAGE_READ = "PASSAGE_READ";

    private static final class SpeculativeSlot {
        final CompletableFuture<String> future;
        final long startTimeMs;
        final ToolSideEffectTier tier;

        SpeculativeSlot(CompletableFuture<String> future, long startTimeMs, ToolSideEffectTier tier) {
            this.future = future;
            this.startTimeMs = startTimeMs;
            this.tier = tier;
        }
    }

    /**
     * Phase 21 规范化只读投机槽位（原子封口防超时脏读与重复计数）。
     */
    private static final class CanonicalReadSlot {
        final CompletableFuture<String> future;
        final long startTimeMs;
        final ToolSideEffectTier tier;
        final AtomicBoolean closed = new AtomicBoolean(false);
        final AtomicBoolean consumed = new AtomicBoolean(false);

        CanonicalReadSlot(CompletableFuture<String> future, long startTimeMs, ToolSideEffectTier tier) {
            this.future = future;
            this.startTimeMs = startTimeMs;
            this.tier = tier;
        }
    }

    private final ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Map<String, SpeculativeSlot>> slotsByRequest = new ConcurrentHashMap<>();
    private final Map<String, Map<String, CanonicalReadSlot>> canonicalSlotsByRequest = new ConcurrentHashMap<>();
    private final Map<String, List<SpeculativePrefetchReceipt>> receiptsByRequest = new ConcurrentHashMap<>();
    private final AtomicLong totalScheduledCount = new AtomicLong();
    private final AtomicLong totalCacheHits = new AtomicLong();
    private final AtomicLong totalSafetyLatticeBlocks = new AtomicLong();
    private final AtomicLong totalSavedLatencyMs = new AtomicLong();

    /**
     * 提交模式感知投机预取任务：严格校安全格，只有 BUFFERABLE 工具方允许进入虚拟线程异步预执行。
     *
     * @return true 表示合法进入虚拟线程异步预取，false 表示因安全格约束或置信度不足被拒绝
     */
    public boolean scheduleSpeculativePrefetch(
            String requestId,
            SpeculativeToolPattern pattern,
            String normalizedArgsKey,
            Supplier<String> readOnlySupplier
    ) {
        Objects.requireNonNull(pattern, "SpeculativeToolPattern 不能为空");
        Objects.requireNonNull(readOnlySupplier, "readOnlySupplier 不能为空");
        String safeReq = normalizeReqId(requestId);
        String argsKey = normalizeArgs(normalizedArgsKey);

        // 安全格前置不变量检查：非 BUFFERABLE 一律禁止投机，根绝外部状态污染
        if (pattern.sideEffectTier() != ToolSideEffectTier.BUFFERABLE || pattern.confidence() < 0.65) {
            totalSafetyLatticeBlocks.incrementAndGet();
            recordReceipt(safeReq, new SpeculativePrefetchReceipt(
                    safeReq, pattern.targetToolName(), argsKey, false, true, 0L, System.currentTimeMillis()
            ));
            return false;
        }

        String slotKey = buildSlotKey(pattern.targetToolName(), argsKey);
        Map<String, SpeculativeSlot> reqSlots = slotsByRequest.computeIfAbsent(safeReq, k -> new ConcurrentHashMap<>());
        long startMs = System.currentTimeMillis();
        CompletableFuture<String> future = CompletableFuture.supplyAsync(readOnlySupplier, virtualExecutor);
        reqSlots.putIfAbsent(slotKey, new SpeculativeSlot(future, startMs, pattern.sideEffectTier()));
        totalScheduledCount.incrementAndGet();
        return true;
    }

    /**
     * 主控制面消费投机槽位：若命中合法只读预取且在超时窗口内完成，直接 O(1) 返回结果并统计节省的毫秒数。
     */
    public String consumeIfReady(
            String requestId,
            String toolName,
            String normalizedArgsKey,
            ToolSideEffectTier actualTier,
            long maxWaitMs
    ) {
        String safeReq = normalizeReqId(requestId);
        String argsKey = normalizeArgs(normalizedArgsKey);
        if (actualTier != ToolSideEffectTier.BUFFERABLE) {
            return null;
        }
        Map<String, SpeculativeSlot> reqSlots = slotsByRequest.get(safeReq);
        if (reqSlots == null) {
            return null;
        }
        SpeculativeSlot slot = reqSlots.remove(buildSlotKey(toolName, argsKey));
        if (slot == null || slot.tier != ToolSideEffectTier.BUFFERABLE) {
            return null;
        }
        try {
            long waitStart = System.currentTimeMillis();
            String val = slot.future.get(Math.max(10L, maxWaitMs), TimeUnit.MILLISECONDS);
            long savedMs = Math.max(0L, waitStart - slot.startTimeMs);
            totalCacheHits.incrementAndGet();
            totalSavedLatencyMs.addAndGet(savedMs);
            recordReceipt(safeReq, new SpeculativePrefetchReceipt(
                    safeReq, toolName, argsKey, true, false, savedMs, System.currentTimeMillis()
            ));
            return val;
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Phase 21 (LG-STP v2)：提交聚焦解耦的规范化只读投机预取任务，严格验证安全格。
     */
    public boolean scheduleCanonicalReadPrefetch(
            String requestId,
            String toolFamily,
            String rawTitle,
            double confidence,
            ToolSideEffectTier tier,
            Supplier<String> rawContentSupplier
    ) {
        Objects.requireNonNull(rawContentSupplier, "rawContentSupplier 不能为空");
        String safeReq = normalizeReqId(requestId);
        String family = normalizeToolFamily(toolFamily);
        String normTitle = normalizeCanonicalTitle(rawTitle);

        if (tier != ToolSideEffectTier.BUFFERABLE || confidence < 0.65) {
            totalSafetyLatticeBlocks.incrementAndGet();
            recordReceipt(safeReq, new SpeculativePrefetchReceipt(
                    safeReq, family, normTitle, false, true, 0L, System.currentTimeMillis()
            ));
            return false;
        }
        if (normTitle.isEmpty()) {
            return false;
        }

        CanonicalPrefetchKey key = new CanonicalPrefetchKey(family, normTitle);
        String slotKey = key.toSlotKey();
        Map<String, CanonicalReadSlot> reqSlots = canonicalSlotsByRequest.computeIfAbsent(
                safeReq, k -> new ConcurrentHashMap<>());
        CompletableFuture<String> future = new CompletableFuture<>();
        CanonicalReadSlot newSlot = new CanonicalReadSlot(future, System.currentTimeMillis(), tier);
        if (reqSlots.putIfAbsent(slotKey, newSlot) != null) {
            return false;
        }
        totalScheduledCount.incrementAndGet();
        CompletableFuture.runAsync(() -> {
            if (newSlot.closed.get()) {
                future.cancel(false);
                return;
            }
            try {
                String raw = rawContentSupplier.get();
                if (!newSlot.closed.get()) {
                    future.complete(raw);
                } else {
                    future.cancel(false);
                }
            } catch (Throwable ex) {
                future.complete(null);
            }
        }, virtualExecutor);
        return true;
    }

    /**
     * Phase 21 (LG-STP v2)：规范化只读槽位消费（支持先试精确槽位，再以工具家族 + 规范标题命中并在内存投影 focus_query）。
     */
    public String consumeCanonicalReadIfReady(
            String requestId,
            String toolName,
            String rawArgsJson,
            ToolSideEffectTier actualTier,
            long maxWaitMs,
            Function<String, String> focusProjector
    ) {
        if (actualTier != ToolSideEffectTier.BUFFERABLE) {
            return null;
        }
        String safeReq = normalizeReqId(requestId);
        // 1. 优先尝试历史精确 JSON 键匹配，保持 100% 向后兼容
        String exact = consumeIfReady(safeReq, toolName, rawArgsJson, actualTier, maxWaitMs);
        if (exact != null) {
            return focusProjector != null ? safeApplyProjector(focusProjector, exact) : exact;
        }

        // 2. 回退至规范化工具家族 + 标题匹配（彻底消除 focus_query 差异与空白/大小写键失配）
        String rawTitle = extractTitleFromArgsJson(rawArgsJson);
        String normTitle = normalizeCanonicalTitle(rawTitle);
        if (normTitle.isEmpty()) {
            return null;
        }
        CanonicalPrefetchKey key = new CanonicalPrefetchKey(normalizeToolFamily(toolName), normTitle);
        Map<String, CanonicalReadSlot> reqSlots = canonicalSlotsByRequest.get(safeReq);
        if (reqSlots == null) {
            return null;
        }
        CanonicalReadSlot slot = reqSlots.get(key.toSlotKey());
        if (slot == null || slot.tier != ToolSideEffectTier.BUFFERABLE
                || slot.closed.get()
                || !slot.consumed.compareAndSet(false, true)) {
            return null;
        }
        reqSlots.remove(key.toSlotKey(), slot);
        try {
            long waitStart = System.currentTimeMillis();
            String rawVal = slot.future.get(Math.max(10L, maxWaitMs), TimeUnit.MILLISECONDS);
            if (rawVal == null || slot.closed.get()) {
                return null;
            }
            String projected = focusProjector != null ? safeApplyProjector(focusProjector, rawVal) : rawVal;
            long savedMs = Math.max(0L, waitStart - slot.startTimeMs);
            totalCacheHits.incrementAndGet();
            totalSavedLatencyMs.addAndGet(savedMs);
            recordReceipt(safeReq, new SpeculativePrefetchReceipt(
                    safeReq, toolName, key.toSlotKey(), true, false, savedMs, System.currentTimeMillis()
            ));
            return projected;
        } catch (Exception ignored) {
            slot.closed.set(true);
            slot.future.cancel(true);
            return null;
        }
    }

    /**
     * Phase 21 (LG-STP v2)：批量只读工具拆包消费与虚拟线程并发补拉（严格按输入下标保序归并）。
     */
    public SpeculativeBatchConsumeOutcome consumeBatchReadWithSpeculativeFallback(
            String requestId,
            List<String> titles,
            String focusQuery,
            ToolSideEffectTier actualTier,
            long perSlotMaxWaitMs,
            Function<String, Function<String, String>> projectorByTitle,
            Function<String, Supplier<String>> missFallbackSupplierByTitle
    ) {
        String safeReq = normalizeReqId(requestId);
        if (titles == null || titles.isEmpty()) {
            return new SpeculativeBatchConsumeOutcome(safeReq, 0, 0, 0, 0L, List.of());
        }
        int n = titles.size();
        String[] results = new String[n];
        if (actualTier != ToolSideEffectTier.BUFFERABLE) {
            totalSafetyLatticeBlocks.incrementAndGet();
            recordReceipt(safeReq, new SpeculativePrefetchReceipt(
                    safeReq, "batch_read_passages", "BATCH_BLOCKED", false, true, 0L, System.currentTimeMillis()
            ));
            for (int i = 0; i < n; i++) {
                String t = titles.get(i);
                Supplier<String> sup = missFallbackSupplierByTitle != null ? missFallbackSupplierByTitle.apply(t) : null;
                String out = sup != null ? sup.get() : "";
                results[i] = out != null ? out : "";
            }
            return new SpeculativeBatchConsumeOutcome(safeReq, n, 0, n, 0L, java.util.Arrays.asList(results));
        }

        long hitsBeforeSavedMs = totalSavedLatencyMs.get();
        int hits = 0;
        List<Integer> missIndices = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String t = titles.get(i) != null ? titles.get(i) : "";
            Function<String, String> projector = projectorByTitle != null ? projectorByTitle.apply(t) : null;
            String argsJson = JSON.toJSONString(Map.of("title", t));
            String hitOut = consumeCanonicalReadIfReady(
                    safeReq, "read_passage_chunk", argsJson, actualTier, perSlotMaxWaitMs, projector
            );
            if (hitOut != null) {
                results[i] = hitOut;
                hits++;
            } else {
                missIndices.add(i);
            }
        }

        if (!missIndices.isEmpty() && missFallbackSupplierByTitle != null) {
            Map<Integer, CompletableFuture<String>> missFutures = new java.util.LinkedHashMap<>();
            for (int idx : missIndices) {
                String t = titles.get(idx) != null ? titles.get(idx) : "";
                Supplier<String> sup = missFallbackSupplierByTitle.apply(t);
                CompletableFuture<String> fut = CompletableFuture.supplyAsync(() -> {
                    try {
                        String val = sup != null ? sup.get() : "";
                        return val != null ? val : "";
                    } catch (Throwable ex) {
                        return "[TOOL_ERROR: " + ex.getMessage() + "]";
                    }
                }, virtualExecutor);
                missFutures.put(idx, fut);
            }
            for (var entry : missFutures.entrySet()) {
                int idx = entry.getKey();
                try {
                    String val = entry.getValue().get(10_000L, TimeUnit.MILLISECONDS);
                    results[idx] = val != null ? val : "";
                } catch (Exception ex) {
                    entry.getValue().cancel(true);
                    results[idx] = "[TOOL_ERROR: batch fallback timeout]";
                }
            }
        } else {
            for (int idx : missIndices) {
                results[idx] = "";
            }
        }

        long savedDelta = Math.max(0L, totalSavedLatencyMs.get() - hitsBeforeSavedMs);
        List<String> ordered = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ordered.add(results[i] != null ? results[i] : "");
        }
        return new SpeculativeBatchConsumeOutcome(
                safeReq, n, hits, missIndices.size(), savedDelta, ordered
        );
    }

    public Map<String, Object> getTelemetryStats() {
        long sched = totalScheduledCount.get();
        long hits = totalCacheHits.get();
        double rate = sched > 0 ? Math.min(1.0, (double) hits / sched) : 0.0;
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("totalScheduledCount", sched);
        map.put("totalCacheHits", hits);
        map.put("totalSafetyLatticeBlocks", totalSafetyLatticeBlocks.get());
        map.put("totalSavedLatencyMs", totalSavedLatencyMs.get());
        map.put("speculativeHitRate", Math.round(rate * 10000.0) / 10000.0);
        return Collections.unmodifiableMap(map);
    }

    public static String normalizeToolFamily(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return "TOOL";
        }
        String norm = toolName.trim().toLowerCase(Locale.ROOT);
        if ("read_passage_chunk".equals(norm)
                || "batch_read_passages".equals(norm)
                || "passage_read".equals(norm)) {
            return FAMILY_PASSAGE_READ;
        }
        return norm.toUpperCase(Locale.ROOT);
    }

    public static String normalizeCanonicalTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.isBlank()) {
            return "";
        }
        String collapsed = rawTitle.trim().replaceAll("\\s+", " ");
        collapsed = collapsed.replaceAll("[.,:;!?]+$", "").trim();
        return collapsed.toLowerCase(Locale.ROOT);
    }

    public static String extractTitleFromArgsJson(String rawArgsJson) {
        if (rawArgsJson == null || rawArgsJson.isBlank()) {
            return "";
        }
        String trimmed = rawArgsJson.trim();
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                JSONObject obj = JSON.parseObject(trimmed);
                if (obj != null) {
                    String t = obj.getString("title");
                    if (t != null && !t.isBlank()) {
                        return t;
                    }
                    String dt = obj.getString("docTitle");
                    if (dt != null && !dt.isBlank()) {
                        return dt;
                    }
                    String dtSnake = obj.getString("doc_title");
                    if (dtSnake != null && !dtSnake.isBlank()) {
                        return dtSnake;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    private static String safeApplyProjector(Function<String, String> projector, String rawVal) {
        String out = projector.apply(rawVal);
        return out != null ? out : rawVal;
    }

    public List<SpeculativePrefetchReceipt> getReceipts(String requestId) {
        if (requestId == null) {
            return List.of();
        }
        List<SpeculativePrefetchReceipt> list = receiptsByRequest.get(requestId);
        return list == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(list));
    }

    public long getTotalSafetyLatticeBlocks() {
        return totalSafetyLatticeBlocks.get();
    }

    public long getTotalCacheHits() {
        return totalCacheHits.get();
    }

    public long getTotalSavedLatencyMs() {
        return totalSavedLatencyMs.get();
    }

    public void clearRequest(String requestId) {
        if (requestId == null) {
            return;
        }
        Map<String, SpeculativeSlot> removed = slotsByRequest.remove(requestId);
        if (removed != null) {
            for (SpeculativeSlot slot : removed.values()) {
                slot.future.cancel(true);
            }
        }
        Map<String, CanonicalReadSlot> removedCanonical = canonicalSlotsByRequest.remove(requestId);
        if (removedCanonical != null) {
            for (CanonicalReadSlot slot : removedCanonical.values()) {
                slot.closed.set(true);
                slot.future.cancel(true);
            }
        }
    }

    private void recordReceipt(String reqId, SpeculativePrefetchReceipt receipt) {
        receiptsByRequest.computeIfAbsent(reqId, k -> Collections.synchronizedList(new ArrayList<>())).add(receipt);
    }

    private static String buildSlotKey(String toolName, String argsKey) {
        return (toolName != null ? toolName.trim() : "tool") + "::" + argsKey;
    }

    private static String normalizeArgs(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        // 对 JSON 参数执行键序规范化，消除 {"title": "A"} 与 {"title":"A"} 及不同键顺序造成的投机缓存失配
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                JSONObject obj = JSON.parseObject(trimmed);
                if (obj != null && !obj.isEmpty()) {
                    TreeMap<String, Object> sorted = new TreeMap<>();
                    for (Map.Entry<String, Object> entry : obj.entrySet()) {
                        String key = entry.getKey() == null ? "" : entry.getKey().trim().toLowerCase(Locale.ROOT);
                        Object val = entry.getValue();
                        if (val instanceof String s) {
                            sorted.put(key, s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
                        } else {
                            sorted.put(key, val);
                        }
                    }
                    return JSON.toJSONString(sorted);
                }
            } catch (Exception ignored) {
            }
        }
        return trimmed.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static String normalizeReqId(String reqId) {
        return (reqId == null || reqId.isBlank()) ? "req-speculative" : reqId;
    }
}
