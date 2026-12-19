// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import static org.junit.jupiter.api.Assertions.*;

import com.guicedee.client.IGuiceContext;
import com.guicedee.telemetry.GuicedTelemetry;
import io.opentelemetry.api.GlobalOpenTelemetry;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

/**
 * Same-process destroy and re-initialise against real OpenTelemetry collectors (OTLP/HTTP) in disposable containers.
 *
 * <p>Generation A exports to collector A and generation B to collector B. Each collector's own debug exporter log is
 * the evidence: it records the resource (service name) and span names it actually received. A must reach only A's
 * collector, B only B's, and B must carry nothing of A.
 */
@Tag("integration")
class TelemetryCollectorResetTest {
    private static final String IMAGE = "otel/opentelemetry-collector:latest";
    private static final String CONFIG =
            """
            receivers:
              otlp:
                protocols:
                  http:
                    endpoint: 0.0.0.0:4318
            exporters:
              debug:
                verbosity: detailed
            service:
              pipelines:
                traces:
                  receivers: [otlp]
                  exporters: [debug]
            """;
    private static final String SENDER = "io.opentelemetry.sdk.common.export.HttpSenderProvider";
    private final Map<String, String> original = new HashMap<>();

    @SuppressWarnings("resource")
    private static GenericContainer<?> collector() {
        return new GenericContainer<>(IMAGE)
                .withExposedPorts(4318)
                .withCopyToContainer(Transferable.of(CONFIG), "/etc/otelcol/config.yaml")
                .waitingFor(Wait.forLogMessage(".*Everything is ready.*", 1).withStartupTimeout(Duration.ofSeconds(60)));
    }

    @BeforeEach
    void isolate() {
        IGuiceContext.instance().destroy();
        GlobalOpenTelemetry.resetForTest();
        set("GUICEDEE_DISCOVERY_MODE", "spi");
        set("HTTP_ENABLED", "false");
        set("HTTPS_ENABLED", "false");
        set("TELEMETRY_ENABLED", "true");
        set("TELEMETRY_USE_IN_MEMORY", "false");
        set("TELEMETRY_CONFIGURE_LOGS", "false");
        set("TELEMETRY_EXPORT_LOGS", "false");
        // Another test class leaves this property set in the JVM, and it outranks the module's own endpoint.
        clear("OTEL_EXPORTER_OTLP_ENDPOINT");
    }

    @AfterEach
    void restore() {
        try {
            IGuiceContext.instance().destroy();
        } finally {
            GlobalOpenTelemetry.resetForTest();
            original.forEach((key, value) -> {
                if (value == null) System.clearProperty(key);
                else System.setProperty(key, value);
            });
        }
    }

    private void set(String key, String value) {
        if (!original.containsKey(key)) original.put(key, System.getProperty(key));
        System.setProperty(key, value);
    }

    private void clear(String key) {
        if (!original.containsKey(key)) original.put(key, System.getProperty(key));
        System.clearProperty(key);
    }

    private static void start() throws Exception {
        var context = IGuiceContext.instance();
        IGuiceContext.registerModule(TelemetryCollectorResetTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static String endpoint(GenericContainer<?> collector) {
        return "http://" + collector.getHost() + ":" + collector.getMappedPort(4318);
    }

    /** Waits for the collector to log the text; its debug exporter prints each received span and resource. */
    private static boolean eventuallyLogs(GenericContainer<?> collector, String text) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (collector.getLogs().contains(text)) return true;
            Thread.sleep(200);
        }
        return false;
    }

    @Test
    void eachGenerationExportsToItsOwnCollectorAndNeverToTheOther() throws Exception {
        String previousSender = System.getProperty(SENDER);
        try (var collectorA = collector();
                var collectorB = collector()) {
            collectorA.start();
            collectorB.start();

            set("TELEMETRY_SERVICE_NAME", "collector-a");
            set("TELEMETRY_OTLP_ENDPOINT", endpoint(collectorA));
            start();
            GuicedTelemetry.startSpan("a-operation").end();
            IGuiceContext.instance().destroy(); // closing the owned SDK flushes the batch processor

            assertTrue(eventuallyLogs(collectorA, "a-operation"), "Collector A received A's span:\n" + collectorA.getLogs());
            assertTrue(collectorA.getLogs().contains("collector-a"), "A's resource reached collector A");
            assertFalse(GlobalOpenTelemetry.isSet(), "the owned global is removed at destroy");
            assertEquals(previousSender, System.getProperty(SENDER), "the exporter sender override is restored");
            assertFalse(collectorB.getLogs().contains("a-operation"), "Collector B has seen nothing from A");

            set("TELEMETRY_SERVICE_NAME", "collector-b");
            set("TELEMETRY_OTLP_ENDPOINT", endpoint(collectorB));
            start();
            GuicedTelemetry.startSpan("b-operation").end();
            IGuiceContext.instance().destroy();

            assertTrue(eventuallyLogs(collectorB, "b-operation"), "Collector B received B's span:\n" + collectorB.getLogs());
            assertTrue(collectorB.getLogs().contains("collector-b"), "B's resource reached collector B");
            assertFalse(collectorB.getLogs().contains("collector-a") || collectorB.getLogs().contains("a-operation"),
                    "B carries nothing of A");
            assertFalse(collectorA.getLogs().contains("b-operation") || collectorA.getLogs().contains("collector-b"),
                    "A's collector is not used by generation B");
        }
    }
}
