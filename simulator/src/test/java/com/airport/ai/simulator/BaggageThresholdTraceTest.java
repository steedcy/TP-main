package com.airport.ai.simulator;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class BaggageThresholdTraceTest {
    @Test
    void returnsThresholdNumbersSourceAndInclusiveBoundary() {
        SimulatorProperties settings = new SimulatorProperties();
        settings.setBaggageLengthCm(80); settings.setBaggageWidthCm(55);
        settings.setBaggageHeightCm(23); settings.setBaggageWeightKg(32);
        BaggageScannerDriver scanner = new BaggageScannerDriver(settings);
        Map<String, Object> result = scanner.execute("CAP_BAGGAGE_MEASURE", Map.of("measureMode", "AUTO", "timeout", 30));
        assertEquals(false, result.get("isOversize"));
        assertEquals(158.0, result.get("totalDimensionCm"));
        assertEquals(158, result.get("dimensionThresholdCm"));
        assertEquals(32, result.get("weightThresholdKg"));
        assertTrue(result.get("thresholdSource").toString().contains("附录F"));
        settings.setBaggageWeightKg(35);
        assertEquals(true, scanner.execute("CAP_BAGGAGE_MEASURE", Map.of("measureMode", "AUTO", "timeout", 30)).get("isOversize"));
    }

    @Test
    void respectsExplicitDimensionsAndExpectedOversizeHintFromTaskGoal() {
        SimulatorProperties normalDefault = new SimulatorProperties();
        BaggageScannerDriver scanner = new BaggageScannerDriver(normalDefault);

        // Explicit oversize dimensions override normal default
        Map<String, Object> explicitOver = scanner.execute("CAP_BAGGAGE_MEASURE",
                Map.of("measureMode", "AUTO", "timeout", 30, "length", 90, "width", 60, "height", 40, "weight", 28));
        assertEquals(true, explicitOver.get("isOversize"));
        assertEquals(190.0, explicitOver.get("totalDimensionCm"));

        // Explicit normal dimensions override oversize default
        normalDefault.setBaggageLengthCm(80); normalDefault.setBaggageWidthCm(55);
        normalDefault.setBaggageHeightCm(35); normalDefault.setBaggageWeightKg(35);
        Map<String, Object> explicitNorm = scanner.execute("CAP_BAGGAGE_MEASURE",
                Map.of("measureMode", "AUTO", "timeout", 30, "length", 50, "width", 35, "height", 20, "weight", 12));
        assertEquals(false, explicitNorm.get("isOversize"));
        assertEquals(105.0, explicitNorm.get("totalDimensionCm"));

        // expectedOversize=false overrides oversize default
        Map<String, Object> hintNorm = scanner.execute("CAP_BAGGAGE_MEASURE",
                Map.of("measureMode", "AUTO", "timeout", 30, "expectedOversize", false));
        assertEquals(false, hintNorm.get("isOversize"));

        // expectedOversize=true overrides normal default
        normalDefault.setBaggageLengthCm(55); normalDefault.setBaggageWidthCm(40);
        normalDefault.setBaggageHeightCm(20); normalDefault.setBaggageWeightKg(10);
        Map<String, Object> hintOver = scanner.execute("CAP_BAGGAGE_MEASURE",
                Map.of("measureMode", "AUTO", "timeout", 30, "expectedOversize", true));
        assertEquals(true, hintOver.get("isOversize"));
    }
}
