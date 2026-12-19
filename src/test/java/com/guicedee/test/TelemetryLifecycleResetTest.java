// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.telemetry.GuicedTelemetry;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Owner-level evidence for the telemetry lifecycle reset (GuicedEE/GuicedTelemetry#5).
 *
 * <p>Complements {@link TelemetryRestartTest} (in-memory spans, caller-supplied global) with the OTLP/HTTP exporter
 * path against a loopback stub, the Log4j appender registry and the disabled to enabled transition. No external
 * endpoint is contacted.</p>
 */
class TelemetryLifecycleResetTest {
    private static final String SENDER = "io.opentelemetry.sdk.common.export.HttpSenderProvider";
    private final Map<String, String> original = new HashMap<>();
    private final List<HttpServer> stubs = new java.util.ArrayList<>();

    @BeforeEach
    void isolate() {
        IGuiceContext.instance().destroy(); // earlier classes may have left a live or half-started context
        GlobalOpenTelemetry.resetForTest();
        set("GUICEDEE_DISCOVERY_MODE", "spi");
        set("HTTP_ENABLED", "false");
        set("HTTPS_ENABLED", "false");
        set("TELEMETRY_ENABLED", "true");
        set("TELEMETRY_USE_IN_MEMORY", "true");
        set("TELEMETRY_CONFIGURE_LOGS", "false");
        set("TELEMETRY_EXPORT_LOGS", "false");
        set("TELEMETRY_SERVICE_NAME", "lifecycle-a");
    }

    @AfterEach
    void restore() {
        try {
            IGuiceContext.instance().destroy();
        } finally {
            stubs.forEach(stub -> stub.stop(0));
            GlobalOpenTelemetry.resetForTest();
            original.forEach((key, value) -> {
                if (value == null) System.clearProperty(key);
                else System.setProperty(key, value);
            });
        }
    }

    private void clear(String key) {
        if (!original.containsKey(key)) original.put(key, System.getProperty(key));
        System.clearProperty(key);
    }

    private void set(String key, String value) {
        if (!original.containsKey(key)) original.put(key, System.getProperty(key));
        System.setProperty(key, value);
    }

    private static void start() throws Exception {
        var context = IGuiceContext.instance();
        IGuiceContext.registerModule(TelemetryLifecycleResetTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static String serviceName(io.opentelemetry.sdk.trace.data.SpanData span) {
        return span.getResource().getAttribute(AttributeKey.stringKey("service.name"));
    }

    /** Loopback OTLP/HTTP receiver that records each request path and raw body. */
    private record Stub(HttpServer server, List<String> paths, List<byte[]> bodies) {
        String endpoint() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        boolean received(String text) {
            byte[] needle = text.getBytes(StandardCharsets.UTF_8);
            return bodies.stream().anyMatch(body -> indexOf(body, needle) >= 0);
        }

        private static int indexOf(byte[] body, byte[] needle) {
            outer:
            for (int i = 0; i <= body.length - needle.length; i++) {
                for (int j = 0; j < needle.length; j++) if (body[i + j] != needle[j]) continue outer;
                return i;
            }
            return -1;
        }
    }

    private Stub stub() throws Exception {
        var paths = new CopyOnWriteArrayList<String>();
        var bodies = new CopyOnWriteArrayList<byte[]>();
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            var buffer = new ByteArrayOutputStream();
            exchange.getRequestBody().transferTo(buffer);
            paths.add(exchange.getRequestURI().getPath());
            bodies.add(buffer.toByteArray());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        stubs.add(server);
        return new Stub(server, paths, bodies);
    }

    @Test
    void otlpExporterIsReplacedAndFlushedPerGenerationAgainstLoopbackStubs() throws Exception {
        var stubA = stub();
        var stubB = stub();
        String previousSender = System.getProperty(SENDER);
        clear("OTEL_EXPORTER_OTLP_ENDPOINT"); // another class leaves this JVM property set; it outranks ours
        set("TELEMETRY_USE_IN_MEMORY", "false");
        set("TELEMETRY_OTLP_ENDPOINT", stubA.endpoint());
        start();
        assertNull(OpenTelemetrySDKConfigurator.getInMemorySpanExporter());
        GuicedTelemetry.startSpan("a-op").end();
        IGuiceContext.instance().destroy();

        // The batch processor flushes when the owned SDK is closed at destroy.
        assertTrue(stubA.paths().contains("/v1/traces"), "A exported to its own endpoint: " + stubA.paths());
        assertTrue(stubA.received("lifecycle-a"), "A's resource reached stub A");
        assertTrue(stubA.received("a-op"));
        assertTrue(OpenTelemetrySDKConfigurator.isReset());
        assertFalse(GlobalOpenTelemetry.isSet(), "owned global removed at destroy");
        assertEquals(previousSender, System.getProperty(SENDER), "exporter sender override restored");
        int stubARequests = stubA.paths().size();

        set("TELEMETRY_SERVICE_NAME", "lifecycle-b");
        set("TELEMETRY_OTLP_ENDPOINT", stubB.endpoint());
        start();
        GuicedTelemetry.startSpan("b-op").end();
        IGuiceContext.instance().destroy();

        assertTrue(stubB.received("lifecycle-b") && stubB.received("b-op"), "B exported to stub B");
        assertFalse(stubB.received("lifecycle-a") || stubB.received("a-op"), "B never carries A's spans or resource");
        assertEquals(stubARequests, stubA.paths().size(), "A's endpoint is not used by generation B");
        assertFalse(GlobalOpenTelemetry.isSet());
    }

    @Test
    void batchedOtlpUsesSignalEndpointsAndFlushesLogsAndTracesAtShutdown() throws Exception {
        var receiver = stub();
        set("TELEMETRY_USE_IN_MEMORY", "false");
        set("TELEMETRY_EXPORT_LOGS", "true");
        set("TELEMETRY_MAX_LOG_BATCH_SIZE", "2");
        set("OTEL_EXPORTER_OTLP_ENDPOINT", receiver.endpoint() + "/unused-base");
        set("TELEMETRY_TRACES_ENDPOINT", receiver.endpoint() + "/unused-traces-option");
        set("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", " " + receiver.endpoint() + "/explicit-traces ");
        set("TELEMETRY_LOGS_ENDPOINT", " " + receiver.endpoint() + "/explicit-logs ");
        set("OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", " ");

        start();
        assertNull(OpenTelemetrySDKConfigurator.getInMemoryLogRecordExporter());
        var sdk = OpenTelemetrySDKConfigurator.getOpenTelemetry();
        GuicedTelemetry.startSpan("signal-endpoint-span").end();
        sdk.getLogsBridge().get("test").logRecordBuilder().setBody("signal-endpoint-log").emit();
        IGuiceContext.instance().destroy();

        assertEquals(2, receiver.paths().size(), "One request per signal");
        assertTrue(receiver.paths().containsAll(List.of("/explicit-traces", "/explicit-logs")), receiver.paths()::toString);
        assertTrue(receiver.received("signal-endpoint-span"));
        assertTrue(receiver.received("signal-endpoint-log"));
        assertTrue(OpenTelemetrySDKConfigurator.isReset());
    }

    @Test
    void logAppenderIsRegisteredOncePerGenerationAndRecordsOnlyToTheLiveExporter() throws Exception {
        set("TELEMETRY_CONFIGURE_LOGS", "true");
        set("TELEMETRY_EXPORT_LOGS", "true");
        // The test log4j2 configuration declares an external appender of the same name; remove it so the
        // owned appender path is the one exercised (as TelemetryAppenderTest does).
        OpenTelemetrySDKConfigurator.reset();
        org.apache.logging.log4j.Logger log;

        start();
        log = LogManager.getLogger("lifecycle.reset.fixture");
        assertEquals(1, rootAppenderCount());
        var firstLogs = OpenTelemetrySDKConfigurator.getInMemoryLogRecordExporter();
        log.warn("generation-a-record");
        assertTrue(firstLogs.getFinishedLogRecordItems().stream()
                .anyMatch(record -> record.getBodyValue().asString().contains("generation-a-record")));
        IGuiceContext.instance().destroy();
        assertEquals(0, rootAppenderCount(), "appender detached at destroy");
        assertNull(context().getConfiguration().getAppender("OpenTelemetryAppender"));
        int afterDestroy = firstLogs.getFinishedLogRecordItems().size();
        log.warn("between-generations");
        assertEquals(afterDestroy, firstLogs.getFinishedLogRecordItems().size(), "A's exporter receives nothing after destroy");

        set("TELEMETRY_SERVICE_NAME", "lifecycle-b");
        start();
        log = LogManager.getLogger("lifecycle.reset.fixture");
        assertEquals(1, rootAppenderCount(), "no double registration in B");
        var secondLogs = OpenTelemetrySDKConfigurator.getInMemoryLogRecordExporter();
        assertNotSame(firstLogs, secondLogs);
        log.warn("generation-b-record");
        assertTrue(secondLogs.getFinishedLogRecordItems().stream()
                .anyMatch(record -> record.getBodyValue().asString().contains("generation-b-record")));
        assertTrue(secondLogs.getFinishedLogRecordItems().stream()
                .noneMatch(record -> record.getBodyValue().asString().contains("generation-a-record")));
        assertEquals(afterDestroy, firstLogs.getFinishedLogRecordItems().size());
    }

    private static LoggerContext context() {
        return (LoggerContext) LogManager.getContext(false);
    }

    private static long rootAppenderCount() {
        return context().getConfiguration().getRootLogger().getAppenders().keySet().stream()
                .filter("OpenTelemetryAppender"::equals)
                .count();
    }

    @Test
    void disabledGenerationBetweenEnabledGenerationsLeavesNoStaleSdk() throws Exception {
        start();
        var first = OpenTelemetrySDKConfigurator.getInMemorySpanExporter();
        GuicedTelemetry.startSpan("a-op").end();
        assertEquals("lifecycle-a", serviceName(first.getFinishedSpanItems().getFirst()));
        IGuiceContext.instance().destroy();

        set("TELEMETRY_ENABLED", "false");
        start();
        assertTrue(OpenTelemetrySDKConfigurator.isDisabled());
        assertNull(OpenTelemetrySDKConfigurator.getInMemorySpanExporter());
        assertFalse(GuicedTelemetry.startSpan("b-op").getSpanContext().isValid(), "noop span while disabled");
        assertFalse(GlobalOpenTelemetry.isSet());
        IGuiceContext.instance().destroy();
        assertFalse(OpenTelemetrySDKConfigurator.isDisabled(), "disabled flag cleared at destroy");

        set("TELEMETRY_ENABLED", "true");
        set("TELEMETRY_SERVICE_NAME", "lifecycle-c");
        start();
        var third = OpenTelemetrySDKConfigurator.getInMemorySpanExporter();
        assertNotNull(third);
        assertNotSame(first, third);
        GuicedTelemetry.startSpan("c-op").end();
        assertEquals(1, third.getFinishedSpanItems().size());
        assertEquals("lifecycle-c", serviceName(third.getFinishedSpanItems().getFirst()));
    }
}
