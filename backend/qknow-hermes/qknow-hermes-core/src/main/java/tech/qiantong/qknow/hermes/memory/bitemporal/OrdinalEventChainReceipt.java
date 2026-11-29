package tech.qiantong.qknow.hermes.memory.bitemporal;

import java.util.List;
import java.util.Objects;

/**
 * H-NSCDS v15 (Phase 20, TO-PCM) 双时态序数事件演化链不可变凭单（定理 20.3）。
 */
public record OrdinalEventChainReceipt(
        String chainId,
        List<String> orderedEventNodeIds,
        String earliestNodeId,
        String latestAuthoritativeNodeId,
        List<OrdinalPartialOrderEdge> partialOrderEdges,
        List<List<String>> concurrentClusters,
        boolean acyclicVerified
) {
    public OrdinalEventChainReceipt {
        chainId = chainId != null ? chainId : "";
        orderedEventNodeIds = List.copyOf(Objects.requireNonNullElse(orderedEventNodeIds, List.of()));
        earliestNodeId = earliestNodeId != null ? earliestNodeId : "";
        latestAuthoritativeNodeId = latestAuthoritativeNodeId != null ? latestAuthoritativeNodeId : "";
        partialOrderEdges = List.copyOf(Objects.requireNonNullElse(partialOrderEdges, List.of()));
        if (concurrentClusters == null || concurrentClusters.isEmpty()) {
            concurrentClusters = List.of();
        } else {
            concurrentClusters = concurrentClusters.stream()
                    .filter(Objects::nonNull)
                    .map(List::copyOf)
                    .toList();
        }
    }

    /**
     * 不可变序数偏序边记录（携带确定性日差与双时态超边 ID 溯源）。
     */
    public record OrdinalPartialOrderEdge(
            String fromNodeId,
            String toNodeId,
            TemporalPartialOrderRelation relation,
            Long exactDayDelta,
            String edgeId
    ) {
        public OrdinalPartialOrderEdge {
            fromNodeId = fromNodeId != null ? fromNodeId : "";
            toNodeId = toNodeId != null ? toNodeId : "";
            relation = Objects.requireNonNullElse(relation, TemporalPartialOrderRelation.PRECEDES);
            edgeId = edgeId != null ? edgeId : "";
        }
    }
}
