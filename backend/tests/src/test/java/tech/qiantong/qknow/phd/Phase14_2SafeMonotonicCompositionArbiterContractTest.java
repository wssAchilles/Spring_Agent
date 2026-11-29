package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.composition.CompositionArbitrationReceipt;
import tech.qiantong.qknow.hermes.cognitive.composition.ModuleActivationMask;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.composition.SpiCrcCalibrationSnapshot;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 14.2 (SMCA) 安全策略改进型单调组合仲裁器契约单测。
 */
class Phase14_2SafeMonotonicCompositionArbiterContractTest {

    @Test
    void enforcesEffortFloorBlocksOfflineLshDistillationAndRejectsHarmfulRewrites() {
        SafeMonotonicCompositionArbiter arbiter = new SafeMonotonicCompositionArbiter();
        ModuleActivationMask temporalMask = new ModuleActivationMask(
                false, false, false, 0, 1, false, false, false, false, true, true
        );

        // 1. 算力地板保护：阻断 M-DSG 把非直答簇强压进 NONE
        CompositionArbitrationReceipt eff = arbiter.arbitrateEffortFloor(
                "r1", 0, DeepSeekReasoningEffort.NONE, DeepSeekReasoningEffort.LOW, temporalMask
        );
        assertTrue(eff.revertedToV6Anchor());
        assertFalse(eff.accepted());
        assertEquals("LOW", eff.effectiveValue());

        // 2. 离线 LSH (onlineEmbedBudget=0) 有损蒸馏：原子阻断并保真原文（消除 C4）
        CompositionArbitrationReceipt dist = arbiter.arbitrateObservationDistillation(
                "r2", 1,
                "I started with 250 Instagram followers and reached 350.",
                "Shortened text missing 250",
                0, 0.85,
                new ModuleActivationMask(false, true, false, 0, 1, false, false, false, false, true, true)
        );
        assertTrue(dist.revertedToV6Anchor());
        assertTrue(dist.effectiveValue().contains("250"));

        // 3. y_references 重排否决（阻止 [183, 838, ...] -> [12119, ...] 丢 EM）
        CompositionArbitrationReceipt seriesReorder = arbiter.arbitrateSurfaceProjection(
                "r3", "Create pie chart y_references",
                "y_references = [[183, 838, 232, 258, 12119]]",
                "y_references = [[12119, 838, 258, 232, 183]]",
                List.of("FASAP_SERIES_NORMALIZED"), true
        );
        assertTrue(seriesReorder.revertedToV6Anchor());
        assertEquals("y_references = [[183, 838, 232, 258, 12119]]", seriesReorder.effectiveValue());

        // 4. 括号误剥离城市名否决（阻止 Paradise, Nevada (Las Vegas) 砍掉 Las Vegas）
        CompositionArbitrationReceipt parenBlock = arbiter.arbitrateSurfaceProjection(
                "r4", "Where is the Bellagio located?",
                "Paradise, Nevada (Las Vegas)",
                "Paradise, Nevada",
                List.of("FASAP_TRAILING_PARENTHETICAL_STRIPPED"), true
        );
        assertTrue(parenBlock.revertedToV6Anchor());
        assertEquals("Paradise, Nevada (Las Vegas)", parenBlock.effectiveValue());

        // 5. 无客观缺陷扩写实体否决（阻止 United -> United Airlines 失 EM）
        CompositionArbitrationReceipt ungroundedExpand = arbiter.arbitrateSurfaceProjection(
                "r5", "Order airlines from oldest to newest",
                "JetBlue, Delta, United, American Airlines",
                "JetBlue, Delta, United Airlines, American Airlines",
                List.of(), true
        );
        assertTrue(ungroundedExpand.revertedToV6Anchor());

        // 6. 合法白名单改进必须放行（如唯一表格全称 Kayin State -> Kayin State Hluttaw）
        CompositionArbitrationReceipt safeTableFix = arbiter.arbitrateSurfaceProjection(
                "r6", "Which state/region has highest Military MPs?",
                "Kayin State, 26.09%",
                "Kayin State Hluttaw, 26.09%",
                List.of("FASAP_TABLE_ENTITY_TRUNCATED_REPAIRED"), true
        );
        assertTrue(safeTableFix.accepted());
        assertFalse(safeTableFix.revertedToV6Anchor());
        assertEquals("Kayin State Hluttaw, 26.09%", safeTableFix.effectiveValue());
    }

    @Test
    void calibratesConformalRiskThresholdWithinFiniteSampleAlphaBound() {
        SafeMonotonicCompositionArbiter arbiter = new SafeMonotonicCompositionArbiter();
        // 风险分低的样本发生较大负迁移，风险分高 (>= 0.6) 的样本带来严格正收益
        List<Double> scores = List.of(0.10, 0.20, 0.30, 0.40, 0.50, 0.65, 0.75, 0.85, 0.90, 0.95);
        List<Double> baseU = List.of(1.0, 1.0, 1.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.5, 0.0);
        List<Double> candU = List.of(0.0, 0.0, 0.0, 0.0, 0.2, 1.0, 1.0, 1.0, 1.0, 1.0);

        SpiCrcCalibrationSnapshot snap = arbiter.calibrateSpiCrcThreshold(
                scores, baseU, candU, 0.12, 0.05, 5, 4, 3
        );
        assertEquals(10, snap.sampleCount());
        assertTrue(snap.calibratedLambdaHat() >= 0.60, "低分负迁移区域必须被校准阈值屏蔽");
        assertEquals(0.0, snap.empiricalCollateralRisk(), 1e-9);
        assertTrue(snap.spibbProtectionRadius() > 0.0);
    }
}
