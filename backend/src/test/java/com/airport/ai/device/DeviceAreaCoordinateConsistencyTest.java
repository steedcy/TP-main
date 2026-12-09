package com.airport.ai.device;

import com.airport.ai.common.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeviceAreaCoordinateConsistencyTest {

    @Test
    @DisplayName("隔离区内设备须位于候机区坐标范围 (0 <= Y < 235)")
    void holdingZoneAcceptsValidAndRejectsOutside() {
        assertDoesNotThrow(() -> DeviceService.validateAreaCoordinateConsistency(
                "隔离区内", new BigDecimal("380"), new BigDecimal("145")));
        assertDoesNotThrow(() -> DeviceService.validateAreaCoordinateConsistency(
                "隔离区内", new BigDecimal("0"), new BigDecimal("0")));

        BusinessException exCheckinY = assertThrows(BusinessException.class,
                () -> DeviceService.validateAreaCoordinateConsistency(
                        "隔离区内", new BigDecimal("380"), new BigDecimal("425")));
        assertTrue(exCheckinY.getMessage().contains("隔离区内"));

        assertThrows(BusinessException.class,
                () -> DeviceService.validateAreaCoordinateConsistency(
                        "隔离区内", new BigDecimal("500"), new BigDecimal("235")));
    }

    @Test
    @DisplayName("隔离区外设备须位于值机区坐标范围 (341 < Y <= 600)")
    void checkinZoneAcceptsValidAndRejectsOutside() {
        assertDoesNotThrow(() -> DeviceService.validateAreaCoordinateConsistency(
                "隔离区外", new BigDecimal("520"), new BigDecimal("425")));
        assertDoesNotThrow(() -> DeviceService.validateAreaCoordinateConsistency(
                "隔离区外", new BigDecimal("2000"), new BigDecimal("600")));

        BusinessException exHoldingY = assertThrows(BusinessException.class,
                () -> DeviceService.validateAreaCoordinateConsistency(
                        "隔离区外", new BigDecimal("380"), new BigDecimal("145")));
        assertTrue(exHoldingY.getMessage().contains("隔离区外"));

        assertThrows(BusinessException.class,
                () -> DeviceService.validateAreaCoordinateConsistency(
                        "隔离区外", new BigDecimal("500"), new BigDecimal("341")));
    }

    @Test
    @DisplayName("隔离区设备 X 坐标须在 0~2000 范围内，自定义非隔离区测试区域保持兼容")
    void xRangeValidatedAndCustomAreaPreserved() {
        assertThrows(BusinessException.class,
                () -> DeviceService.validateAreaCoordinateConsistency(
                        "隔离区外", new BigDecimal("2001"), new BigDecimal("425")));
        assertThrows(BusinessException.class,
                () -> DeviceService.validateAreaCoordinateConsistency(
                        "隔离区内", new BigDecimal("-1"), new BigDecimal("120")));
        assertDoesNotThrow(() -> DeviceService.validateAreaCoordinateConsistency(
                "F2_TEST", new BigDecimal("10"), new BigDecimal("4600.5")));
    }
}
