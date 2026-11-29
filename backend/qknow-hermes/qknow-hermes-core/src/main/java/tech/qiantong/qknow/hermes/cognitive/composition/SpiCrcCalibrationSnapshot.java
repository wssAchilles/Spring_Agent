package tech.qiantong.qknow.hermes.cognitive.composition;

/**
 * H-NSCDS v9 (SMCA) SPI-CRC 有限样本风险控制与 SPIBB 保护半径校准快照（定理 14.3）。
 */
public record SpiCrcCalibrationSnapshot(
        int sampleCount,
        double riskBudgetAlpha,
        double confidenceDelta,
        int minSupportN,
        double calibratedLambdaHat,
        double empiricalCollateralRisk,
        double spibbProtectionRadius
) {
}
