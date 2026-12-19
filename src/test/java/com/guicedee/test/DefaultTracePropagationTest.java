// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.telemetry.GuicedTelemetry;
import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.guicedee.telemetry.implementations.TelemetryPreStartup;
import io.vertx.core.MultiMap;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DefaultTracePropagationTest {
    @Test
    void defaultSdkExtractsRemoteParentAndInjectsChildContext() {
        var previous = TelemetryPreStartup.getOptions();
        OpenTelemetrySDKConfigurator.reset();
        try {
            // A runtime options proxy does not add a second annotation to the discovery test module.
            TelemetryPreStartup.setOptions((TelemetryOptions) java.lang.reflect.Proxy.newProxyInstance(
                    TelemetryOptions.class.getClassLoader(),
                    new Class<?>[] {TelemetryOptions.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "annotationType" -> TelemetryOptions.class;
                        case "useInMemoryExporters" -> true;
                        case "configureLogs", "exportLogs" -> false;
                        default -> method.getDefaultValue();
                    }));
            OpenTelemetrySDKConfigurator.initialize();
            var incoming = MultiMap.caseInsensitiveMultiMap()
                    .set("traceparent", "00-11111111111111111111111111111111-2222222222222222-01")
                    .set("tracestate", "example=value");
            var span = GuicedTelemetry.startServerSpan("GET", "/test", incoming);
            try (var ignored = GuicedTelemetry.makeCurrent(span)) {
                var outgoing = MultiMap.caseInsensitiveMultiMap();
                GuicedTelemetry.inject(outgoing);
                assertEquals(
                        "00-11111111111111111111111111111111-"
                                + span.getSpanContext().getSpanId() + "-01",
                        outgoing.get("traceparent"));
                assertEquals("example=value", outgoing.get("tracestate"));
            } finally {
                GuicedTelemetry.end(span, null);
            }
            var recorded =
                    OpenTelemetrySDKConfigurator.getInMemorySpanExporter().getFinishedSpanItems();
            assertEquals(1, recorded.size());
            assertEquals("2222222222222222", recorded.getFirst().getParentSpanId());
            assertTrue(recorded.getFirst().getParentSpanContext().isRemote());
            assertFalse(GuicedTelemetry.currentSpan().getSpanContext().isValid());
        } finally {
            OpenTelemetrySDKConfigurator.reset();
            TelemetryPreStartup.setOptions(previous);
        }
    }
}
