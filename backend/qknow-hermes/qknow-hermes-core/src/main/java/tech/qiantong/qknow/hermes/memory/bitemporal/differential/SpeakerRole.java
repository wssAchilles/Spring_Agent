package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

/**
 * H-NSCDS v10 (Phase 15.3, SP-DCA) 会话话语发言者角色枚举。
 */
public enum SpeakerRole {
    /** 用户原始陈述，具备事件与时间偏移一级权威性 */
    USER,
    /** 助手回复或建议，严禁作为用户事实时间锚点 */
    ASSISTANT,
    /** 会话日期或系统级元数据头 */
    SYSTEM_META
}
