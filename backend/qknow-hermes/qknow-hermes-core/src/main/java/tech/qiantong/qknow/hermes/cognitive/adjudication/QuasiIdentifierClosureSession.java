package tech.qiantong.qknow.hermes.cognitive.adjudication;

import java.util.Map;
import java.util.Objects;

/**
 * H-NSCDS v11 (Phase 16.3, QIC-OGV) 准标识符闭包三通道双射会话不可变凭单。
 * <p>
 * 同时记录多词专名 {@code __ENT_xx__}、单词首字母大写准标识符 {@code __QID_xx__}、
 * 4 位历史年份仿射平移同构 {@code affineYearShift} 以及洁净隔离上下文零残留自证标志。
 * </p>
 */
public record QuasiIdentifierClosureSession(
        String sessionId,
        String requestId,
        Map<String, String> tokenToSymbol,
        Map<String, String> symbolToToken,
        int affineYearShift,
        String forbiddenPriorSymbol,
        int entityChannelCount,
        int quasiIdChannelCount,
        int yearChannelCount,
        boolean isolatedContextLeakFree,
        boolean roundTripSelfVerified,
        long createdAtMs
) {
    public QuasiIdentifierClosureSession {
        sessionId = sessionId != null ? sessionId : "";
        requestId = requestId != null ? requestId : "";
        tokenToSymbol = Map.copyOf(Objects.requireNonNullElse(tokenToSymbol, Map.of()));
        symbolToToken = Map.copyOf(Objects.requireNonNullElse(symbolToToken, Map.of()));
        forbiddenPriorSymbol = forbiddenPriorSymbol != null ? forbiddenPriorSymbol : "";
    }

    public QuasiIdentifierClosureSession withLeakFreeFlag(boolean leakFree) {
        return new QuasiIdentifierClosureSession(
                sessionId, requestId, tokenToSymbol, symbolToToken,
                affineYearShift, forbiddenPriorSymbol,
                entityChannelCount, quasiIdChannelCount, yearChannelCount,
                leakFree, roundTripSelfVerified, createdAtMs
        );
    }
}
