package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.context.HypersphericalInfoBottleneckDistiller;
import tech.qiantong.qknow.hermes.memory.hybrid.QueryFocusedMultiWindowExtractor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 12.2 (HIB-OD) 写入边界超球面信息瓶颈观察蒸馏与多窗口去首窗税契约单测。
 */
class Phase12_2HypersphericalObsDistillerContractTest {

    @Test
    void writeBoundaryDistillerCompressesLongChitchatPreservingHardAnchorsAndOrder() {
        HypersphericalInfoBottleneckDistiller distiller = new HypersphericalInfoBottleneckDistiller();
        String focusQuery = "How much did I spend on my Thrive Market pantry order and laptop RAM upgrade last month?";
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(focusQuery, 1024);

        StringBuilder longObs = new StringBuilder();
        longObs.append("[SessionDate: 2023/05/12 | DeltaDaysFromRef: 18d]\n");
        for (int i = 0; i < 16; i++) {
            longObs.append("User: Hi assistant, I am thinking about weekend gardening, cooking recipes, and rainy weather forecasts today part ")
                    .append(i).append(". ");
            longObs.append("Assistant: Sure! Here are five general tips on watering schedules, soil aeration, and baking sourdough bread loaf ").append(i).append(".\n");
        }
        longObs.append("User: I placed an important organic pantry order last month.\n");
        longObs.append("User: That Thrive Market delivery cost $150 in total.\n");
        longObs.append("User: Also I completed the laptop 16GB RAM upgrade last week.\n");
        for (int i = 0; i < 14; i++) {
            longObs.append("Assistant: Furthermore, remember to clean your coffee grinder and organize kitchen spices alphabetically item ")
                    .append(i).append(".\n");
        }

        String raw = longObs.toString();
        assertTrue(raw.length() > 5000);

        var res = distiller.distillAtWriteBoundary(
                "req-hib-long", 1, "batch_read_passages", focusQuery, qVec, raw, 1400, Map.of()
        );
        var rec = res.receipt();
        String out = res.emittedOutput();

        assertFalse(rec.bypassedForSafetyOrShort());
        assertFalse(rec.prefixMutationOccurred(), "写入边界蒸馏严禁篡改历史 KV-Cache 前缀");
        assertTrue(rec.distilledChars() <= (int) (raw.length() * 0.55),
                "压缩后长度必须严格降幅 >= 45% (实际: " + rec.distilledChars() + "/" + raw.length() + ")");
        assertTrue(rec.onlineEmbeddingCallsUsed() <= HypersphericalInfoBottleneckDistiller.MAX_ONLINE_EMBED_BUDGET_PER_CALL,
                "单次在线嵌入调用次数严禁超过预算上限 6");
        assertTrue(rec.mustKeepAnchorUnits() >= 3);
        assertTrue(rec.submodularObjectiveScore() > 0.0);

        // 关键硬锚点 100% 零丢失且按原文序保持
        assertTrue(out.contains("2023/05/12"));
        assertTrue(out.contains("Thrive Market"));
        assertTrue(out.contains("$150"));
        assertTrue(out.contains("16GB"));
        int idxHeader = out.indexOf("2023/05/12");
        int idxLead = out.indexOf("organic pantry order");
        int idxPrice = out.indexOf("$150");
        int idxRam = out.indexOf("16GB");
        assertTrue(idxHeader < idxLead && idxLead < idxPrice && idxPrice < idxRam,
                "输出微块必须严格按原文偏移升序拼接");
    }

    @Test
    void bypassesErrorsShortObservationsAndStructuredCodeActOutputs() {
        HypersphericalInfoBottleneckDistiller distiller = new HypersphericalInfoBottleneckDistiller();
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("sum seats", 1024);

        String longError = "[ERROR] Execution failed due to malformed numeric token: " + "trace line ".repeat(140);
        var errRes = distiller.distillAtWriteBoundary(
                "req-err", 1, "read_passage_chunk", "sum seats", qVec, longError, 1200, Map.of()
        );
        assertEquals(longError, errRes.emittedOutput());
        assertTrue(errRes.receipt().bypassedForSafetyOrShort());
        assertEquals(0, errRes.receipt().onlineEmbeddingCallsUsed());

        String codeActOut = "stdout line ".repeat(150);
        var codeRes = distiller.distillAtWriteBoundary(
                "req-code", 2, "execute_verified_codeact", "sum seats", qVec, codeActOut, 1200, Map.of()
        );
        assertEquals(codeActOut, codeRes.emittedOutput());
        assertEquals("STRUCTURED_CODEACT_OR_TABLE_EXEMPT", codeRes.receipt().bypassReason());
    }

    @Test
    void multiWindowExtractorSuppressesHeadWindowTaxOnlyWhenFlagDisabled() {
        StringBuilder doc = new StringBuilder();
        doc.append("Opening chat greeting about weather and movies. ".repeat(35));
        doc.append("\nCritical middle fact: The workstation ships with 16GB ECC RAM and costs $150.\n");
        doc.append("General unrelated discussion about baking sourdough and gardening tips. ".repeat(35));
        doc.append("\nCritical follow-up fact: The RAM upgrade bundle also supports ECC RAM expansion for $150.\n");
        String full = doc.toString();

        // maxWindows=2: 强制首窗(legacy)会强制占用1个槽位为 [0..780] 首窗，而关闭后(v7)2个槽位全给高相关中/后段并附紧凑 HeadAnchor
        String legacy = QueryFocusedMultiWindowExtractor.extractMultiWindowEvidence(
                "session_1", full, "RAM upgrade $150 ECC", 2200, 780, 2
        );
        String v7Trimmed = QueryFocusedMultiWindowExtractor.extractMultiWindowEvidence(
                "session_1", full, "RAM upgrade $150 ECC", 2200, 780, 2, false
        );

        assertTrue(legacy.contains("[Offset: 0.."), "旧 6 参重载必须 100% 保持首窗保底行为以兼容 G21/G22");
        assertTrue(v7Trimmed.contains("[HeadAnchor:"), "关闭强制首窗时应附加紧凑 <=140 字符 HeadAnchor");
        assertTrue(v7Trimmed.contains("16GB ECC RAM"));
        assertTrue(v7Trimmed.contains("ECC RAM expansion"));
        assertFalse(v7Trimmed.contains("[Offset: 0.."), "关闭强制首窗时不应强占无关 pos=0 窗口槽位");
    }

    @Test
    void batchReadDistillsPerDocumentIndependentlyAndBypassesSearchIndexWithZeroOnlineEmbeds() {
        HypersphericalInfoBottleneckDistiller zeroNetDistiller =
                new HypersphericalInfoBottleneckDistiller(new tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver(), 0);
        String focusQuery = "How much did I spend on Thrive Market organic pantry order?";
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(focusQuery, 1024);

        // 1. 检索索引工具必须无条件豁免且 0 在线嵌入
        String searchSummary = "[1] title=Session_A | snippet=" + "candidate summary line ".repeat(70);
        var searchRes = zeroNetDistiller.distillAtWriteBoundary(
                "req-search-exempt", 1, "search_hippocampal_graph", focusQuery, qVec, searchSummary, 1200, Map.of()
        );
        assertEquals(searchSummary, searchRes.emittedOutput());
        assertTrue(searchRes.receipt().bypassedForSafetyOrShort());
        assertEquals("STRUCTURED_INDEX_EXEMPT", searchRes.receipt().bypassReason());
        assertEquals(0, searchRes.receipt().onlineEmbeddingCallsUsed());

        // 2. batch_read_passages 跨 3 篇合并响应：2 篇短篇 (<= 1600) 零删减保留 + 第 3 篇超长篇独立蒸馏保硬锚点 $150 + 0 次在线嵌入
        String shortDoc1 = "[Session_1]\n[SessionDate: 2023/05/01 | DeltaDaysFromRef: 20d]\n"
                + "User: Quick chat about morning jog and coffee routine. ".repeat(14);
        String shortDoc2 = "[Session_2]\n[SessionDate: 2023/05/05 | DeltaDaysFromRef: 16d]\n"
                + "User: Picked up groceries at farmers market, nothing unusual. ".repeat(14);
        assertTrue(shortDoc1.length() < 1600 && shortDoc2.length() < 1600);

        StringBuilder longDoc3 = new StringBuilder("[Session_3]\n[SessionDate: 2023/05/10 | DeltaDaysFromRef: 11d]\n");
        for (int i = 0; i < 24; i++) {
            longDoc3.append("User: General weather and gardening conversation turn ").append(i).append(". ")
                    .append("Assistant: Gardening soil tips and baking sourdough loaf ").append(i).append(".\n");
        }
        longDoc3.append("User: I placed a Thrive Market organic pantry order last month costing $150 total.\n");
        for (int i = 0; i < 22; i++) {
            longDoc3.append("Assistant: Remember to organize spice jars alphabetically item ").append(i).append(".\n");
        }
        assertTrue(longDoc3.length() > 3500);

        String batchedRaw = shortDoc1 + "\n===\n" + shortDoc2 + "\n===\n" + longDoc3;
        var batchRes = zeroNetDistiller.distillAtWriteBoundary(
                "req-batch-perdoc", 2, "batch_read_passages", focusQuery, qVec, batchedRaw, 1600, Map.of()
        );
        assertFalse(batchRes.receipt().bypassedForSafetyOrShort());
        assertEquals(0, batchRes.receipt().onlineEmbeddingCallsUsed(), "零网络模式禁止产生任何远程 Embed RTT");
        assertTrue(batchRes.emittedOutput().length() < batchedRaw.length());
        assertTrue(batchRes.emittedOutput().contains(shortDoc1.trim()), "短子篇 1 必须 100% 原样保留");
        assertTrue(batchRes.emittedOutput().contains(shortDoc2.trim()), "短子篇 2 必须 100% 原样保留");
        assertTrue(batchRes.emittedOutput().contains("$150") && batchRes.emittedOutput().contains("Thrive Market"),
                "超长子篇 3 压缩后仍必须完整保留硬锚点");
    }
}
