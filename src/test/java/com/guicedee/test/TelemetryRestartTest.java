// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.telemetry.GuicedTelemetry;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TelemetryRestartTest {
    @Test
    void replacesOwnedExporterAndPreservesCallerGlobal() throws Exception {
        Map<String, String> original = new HashMap<>();
        var context = IGuiceContext.instance();
        try {
            set(original, "GUICEDEE_DISCOVERY_MODE", "spi");
            set(original, "HTTP_ENABLED", "false");
            set(original, "HTTPS_ENABLED", "false");
            set(original, "TELEMETRY_ENABLED", "true");
            set(original, "TELEMETRY_USE_IN_MEMORY", "true");
            set(original, "TELEMETRY_CONFIGURE_LOGS", "false");
            set(original, "TELEMETRY_EXPORT_LOGS", "false");
            set(original, "TELEMETRY_SERVICE_NAME", "reset-a");
            start(context);
            var first = OpenTelemetrySDKConfigurator.getInMemorySpanExporter();
            GuicedTelemetry.startSpan("first").end();
            assertEquals("reset-a", first.getFinishedSpanItems().getFirst().getResource()
                    .getAttribute(AttributeKey.stringKey("service.name")));
            context.destroy();
            assertTrue(OpenTelemetrySDKConfigurator.isReset());
            assertFalse(GlobalOpenTelemetry.isSet());

            GlobalOpenTelemetry.set(OpenTelemetry.noop());
            var external = GlobalOpenTelemetry.get();
            System.setProperty("TELEMETRY_SERVICE_NAME", "reset-b");
            start(context);
            var second = OpenTelemetrySDKConfigurator.getInMemorySpanExporter();
            assertNotSame(first, second);
            OpenTelemetrySDKConfigurator.getOpenTelemetry().getTracer("fixture").spanBuilder("second").startSpan().end();
            assertSame(external, GuicedTelemetry.openTelemetry());
            assertEquals("reset-b", second.getFinishedSpanItems().getFirst().getResource()
                    .getAttribute(AttributeKey.stringKey("service.name")));
            context.destroy();
            assertSame(external, GlobalOpenTelemetry.getOrNoop());
        } finally {
            context.destroy();
            GlobalOpenTelemetry.resetForTest();
            original.forEach((key, value) -> {
                if (value == null) System.clearProperty(key);
                else System.setProperty(key, value);
            });
        }
    }

    private static void set(Map<String, String> original, String key, String value) {
        original.put(key, System.setProperty(key, value));
    }

    private static void start(IGuiceContext context) throws Exception {
        IGuiceContext.registerModule(TelemetryRestartTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }
}
