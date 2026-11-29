package tech.qiantong.qknow.hermes.cognitive.control;

/**
 * 不可逆单调双系统思考模式枚举（Phase 12.1 M-DSG，定理 1）。
 * <p>
 * 严格对应 DeepSeek 多轮协议约束：
 * <ul>
 *     <li>{@link #SYSTEM1_FAST_NONE}：快系统无思考直通模式（{@code enable_thinking=false}），适用于确定性首轮及纯检索步骤；</li>
 *     <li>{@link #SYSTEM2_DELIBERATE_THINK}：慢系统深度思考吸收态（{@code enable_thinking=true}），全会话一经进入永不回退。</li>
 * </ul>
 * </p>
 */
public enum DualSystemThinkingMode {
    SYSTEM1_FAST_NONE,
    SYSTEM2_DELIBERATE_THINK
}
