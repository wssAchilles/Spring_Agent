package tech.qiantong.qknow.hermes.cognitive.adjudication;

import java.util.Map;

/**
 * H-NSCDS v10 (Phase 15.2, RSES-CDHA) 可逆符号置换双射会话凭单。
 *
 * @param sessionId              置换会话标识
 * @param requestId              请求唯一标识
 * @param entityToSymbol         规范实体到正交符号的正向双射映射
 * @param symbolToEntity         正交符号到规范实体的逆向双射映射
 * @param forbiddenPriorSymbol   冲突参数先验对应的符号（若不在语料中则为空或独立禁用符号）
 * @param roundTripSelfVerified  构建期往返恒等检验是否 100% 通过
 * @param createdAtMs            创建时间戳
 */
public record SymbolicSubstitutionSession(
        String sessionId,
        String requestId,
        Map<String, String> entityToSymbol,
        Map<String, String> symbolToEntity,
        String forbiddenPriorSymbol,
        boolean roundTripSelfVerified,
        long createdAtMs
) {
}
