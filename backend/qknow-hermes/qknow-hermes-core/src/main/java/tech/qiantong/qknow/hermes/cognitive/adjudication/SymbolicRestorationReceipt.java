package tech.qiantong.qknow.hermes.cognitive.adjudication;

/**
 * H-NSCDS v10 (Phase 15.2, RSES-CDHA) 符号解答确定性逆向还原与语料接地核验凭单。
 *
 * @param sessionId              置换会话标识
 * @param symbolicRawAnswer      模型在符号空间输出的原始解答
 * @param restoredNaturalAnswer  确定性逆映射还原后的自然语言解答
 * @param restoredEntityCount    成功还原的正交符号个数
 * @param unknownSymbolCount     模型幻觉编造的未注册占位符个数
 * @param restoredCorpusHits     还原后终局跨度在封闭语料中的真实命中次数
 * @param priorHijackNeutralized 是否成功摆脱原参数先验错误候选并接地至语料
 * @param restorationVerified    闭集与还原双重核验是否通过
 * @param restoredAtMs           还原时间戳
 */
public record SymbolicRestorationReceipt(
        String sessionId,
        String symbolicRawAnswer,
        String restoredNaturalAnswer,
        int restoredEntityCount,
        int unknownSymbolCount,
        int restoredCorpusHits,
        boolean priorHijackNeutralized,
        boolean restorationVerified,
        long restoredAtMs
) {
}
