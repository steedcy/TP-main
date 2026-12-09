package com.airport.ai.task;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TerminalLocationNormalizerTest {

    @Test
    @DisplayName("带下划线的标准商铺/设施 POI 编码不得被误归一化为登机口")
    void underscorePoiCodesAreNotHijackedAsGates() {
        assertEquals("SHOP_FOOD_S1", TerminalLocationNormalizer.normalize("SHOP_FOOD_S1"));
        assertEquals("SHOP_S2", TerminalLocationNormalizer.normalize("SHOP_S2"));
        assertEquals("FAC_WATER_N1", TerminalLocationNormalizer.normalize("FAC_WATER_N1"));
        assertEquals("FAC_WATER_N2", TerminalLocationNormalizer.normalize("FAC_WATER_N2"));
        assertEquals("FAC_WC_S1", TerminalLocationNormalizer.normalize("FAC_WC_S1"));
        assertEquals("FAC_ELEV_N1", TerminalLocationNormalizer.normalize("FAC_ELEV_N1"));
        assertEquals("FAC_ESC_UP_S2", TerminalLocationNormalizer.normalize("FAC_ESC_UP_S2"));
        assertEquals("SHOP_FOOD_S1", TerminalLocationNormalizer.normalize("味千拉面"));
    }

    @Test
    @DisplayName("真实登机口与出入口编码及别名仍正常归一化")
    void gateAndEntranceNormalizationStillWorks() {
        assertEquals("GATE_01", TerminalLocationNormalizer.normalize("GATE_01"));
        assertEquals("GATE_04", TerminalLocationNormalizer.normalize("GATE-04"));
        assertEquals("GATE_04", TerminalLocationNormalizer.normalize("H16"));
        assertEquals("GATE_03", TerminalLocationNormalizer.normalize("C21"));
        assertEquals("GATE_02", TerminalLocationNormalizer.normalize("2号登机口"));
        assertEquals("ENTRANCE_02", TerminalLocationNormalizer.normalize("ENTRANCE_02"));
        assertEquals("ENTRANCE_02", TerminalLocationNormalizer.normalize("5号门"));
        assertEquals("OVERSIZE_CHECKIN", TerminalLocationNormalizer.normalize("超规行李托运处"));
    }
}
