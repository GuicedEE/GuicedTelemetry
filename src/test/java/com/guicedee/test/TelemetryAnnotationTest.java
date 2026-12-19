// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.telemetry.annotations.Telemetry;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.guicedee.telemetry.implementations.TelemetryPreStartup;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Telemetry(
        enabled = true,
        serviceName = "AnnotationService",
        otlpEndpoint = "http://localhost:4317",
        useInMemoryExporters = true)
public class TelemetryAnnotationTest {

    @Test
    public void testAnnotationScanning() {
        OpenTelemetrySDKConfigurator.reset();
        String previousMode = System.setProperty("GUICEDEE_DISCOVERY_MODE", "spi");
        String previousEnabled = System.setProperty("TELEMETRY_ENABLED", "false");
        TelemetryProcessConfigurationTest.ProcessDiscovery.register(TelemetryAnnotationTest.class);
        try {
            assertEquals(Boolean.TRUE, new TelemetryPreStartup().onStartup().getFirst().result());
            TelemetryOptions options = TelemetryPreStartup.getOptions();
            assertNotNull(options);
            assertEquals(TelemetryOptions.class, options.annotationType());
            assertEquals("AnnotationService", options.serviceName());
            assertEquals("http://localhost:4317", options.otlpEndpoint());
            assertTrue(options.useInMemoryExporters());
            assertFalse(options.enabled());
            assertTrue(OpenTelemetrySDKConfigurator.isDisabled());
        } finally {
            OpenTelemetrySDKConfigurator.reset();
            TelemetryProcessConfigurationTest.ProcessDiscovery.register();
            restore("TELEMETRY_ENABLED", previousEnabled);
            restore("GUICEDEE_DISCOVERY_MODE", previousMode);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
