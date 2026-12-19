// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.client.Environment;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.guicedee.telemetry.implementations.TelemetryPreStartup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import static org.junit.jupiter.api.Assertions.*;

class EnvironmentOnlyTelemetryTest {
    @TempDir
    Path directory;

    @Test
    void disablesTelemetryWithoutAnnotationsAndAllowsExplicitOverride() throws Exception {
        Properties original = (Properties) System.getProperties().clone();
        try {
            OpenTelemetrySDKConfigurator.reset();
            System.getProperties()
                    .keySet()
                    .removeIf(key -> key.toString().startsWith("TELEMETRY_")
                            || key.toString().startsWith("OTEL_"));
            System.setProperty("user.dir", directory.toString());
            System.setProperty("GUICEDEE_DISCOVERY_MODE", "spi");
            Files.writeString(
                    directory.resolve(".env"),
                    "TELEMETRY_ENABLED=true\nTELEMETRY_USE_IN_MEMORY=true\nTELEMETRY_CONFIGURE_LOGS=false\nTELEMETRY_EXPORT_LOGS=false\n");
            Files.writeString(directory.resolve(".env.local"), "TELEMETRY_ENABLED=false\n");
            Environment.reloadDotEnv();
            new TelemetryPreStartup().onStartup();
            assertNull(TelemetryPreStartup.getOptions(), "No options annotation should be required");
            var disabled = OpenTelemetrySDKConfigurator.getOpenTelemetry()
                    .getTracer("test")
                    .spanBuilder("disabled")
                    .startSpan();
            assertFalse(disabled.getSpanContext().isValid());
            disabled.end();
            OpenTelemetrySDKConfigurator.reset();
            System.setProperty("TELEMETRY_ENABLED", "true");
            new TelemetryPreStartup().onStartup();
            var enabled = OpenTelemetrySDKConfigurator.getOpenTelemetry()
                    .getTracer("test")
                    .spanBuilder("enabled")
                    .startSpan();
            assertTrue(enabled.getSpanContext().isValid());
            enabled.end();
        } finally {
            OpenTelemetrySDKConfigurator.reset();
            System.setProperties(original);
            Environment.reloadDotEnv();
        }
    }
}
