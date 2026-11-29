package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

/**
 * H-NSCDS v10 (Phase 15.3, SP-DCA) 单轮说话者偏移与锚定记录。
 *
 * @param turnIndex     轮次序号
 * @param role          发言者角色
 * @param startOffset   在全会话锚定文本中的起始字符偏移（含）
 * @param endOffset     在全会话锚定文本中的结束字符偏移（不含）
 * @param rawText       原始轮次文本
 * @param annotatedText 锚定及隔离后的轮次文本
 */
public record SpeakerUtteranceTurn(
        int turnIndex,
        SpeakerRole role,
        int startOffset,
        int endOffset,
        String rawText,
        String annotatedText
) {
}
