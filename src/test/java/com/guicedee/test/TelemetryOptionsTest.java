// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.guicedee.telemetry.implementations.TelemetryPreStartup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class TelemetryOptionsTest {

    @AfterEach
    void releaseSdk() {
        // onStartup() initializes an owned SDK outside the context lifecycle; do not leave it for later classes.
        OpenTelemetrySDKConfigurator.reset();
    }

    @Test
    public void testOptionsScanning() {
        OpenTelemetrySDKConfigurator.reset();
        IGuiceContext.registerModule(TelemetryIntegrationTest.class);
        String property = "TELEMETRY_SERVICE_NAME";
        String previousServiceName = System.setProperty(property, "scanned-options-override");
        try {
            new TelemetryPreStartup().onStartup();
            TelemetryOptions options = TelemetryPreStartup.getOptions();
            assertNotNull(options, "Options should be available after scanning the registered module");
            assertTrue(options.enabled());
            assertEquals("scanned-options-override", options.serviceName());
            assertTrue(options.useInMemoryExporters());
        } finally {
            if (previousServiceName == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previousServiceName);
            }
        }
    }
}
