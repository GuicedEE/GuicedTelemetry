// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.google.inject.Key;
import com.guicedee.client.IGuiceContext;
import com.guicedee.client.scopes.CallScoper;
import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.guicedee.telemetry.implementations.TelemetryPreStartup;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@TelemetryOptions(serviceName = "IntegrationTest", useInMemoryExporters = true)
public class TelemetryIntegrationTest {

    private static final String DISCOVERY_MODE = "GUICEDEE_DISCOVERY_MODE";
    private static final Key<Span> SPAN = Key.get(Span.class);

    private final Map<String, String> previousProperties = new HashMap<>();
    private InMemorySpanExporter spanExporter;
    private InMemoryLogRecordExporter logExporter;

    @BeforeEach
    public void setup() throws Exception {
        setProperty(DISCOVERY_MODE, "spi");
        setProperty("HTTP_ENABLED", "false");
        setProperty("HTTPS_ENABLED", "false");
        var context = IGuiceContext.instance();
        context.destroy();
        OpenTelemetrySDKConfigurator.reset();
        TelemetryPreStartup.setOptions(TelemetryIntegrationTest.class.getAnnotation(TelemetryOptions.class));
        IGuiceContext.registerModule(TelemetryIntegrationTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        spanExporter = OpenTelemetrySDKConfigurator.getInMemorySpanExporter();
        logExporter = OpenTelemetrySDKConfigurator.getInMemoryLogRecordExporter();
        assertNotNull(spanExporter);
        assertNotNull(logExporter);
    }

    @AfterEach
    public void tearDown() {
        try {
            IGuiceContext.instance().destroy();
            OpenTelemetrySDKConfigurator.reset();
        } finally {
            previousProperties.forEach((key, value) -> {
                if (value == null) {
                    System.clearProperty(key);
                } else {
                    System.setProperty(key, value);
                }
            });
        }
    }

    private void setProperty(String key, String value) {
        previousProperties.put(key, System.setProperty(key, value));
    }

    @Test
    public void testFullTracingAndLogging() {
        TracedService service = IGuiceContext.get(TracedService.class);
        service.doWork();

        // Verify Span
        List<SpanData> spans = spanExporter.getFinishedSpanItems();
        assertFalse(spans.isEmpty(), "Should have captured at least one span. Captured: " + spans.size());
        SpanData span = spans.stream()
                .filter(s -> s.getName().equals("TestSpan"))
                .findFirst()
                .orElseThrow();
        assertEquals("IntegrationTest", span.getResource().getAttribute(AttributeKey.stringKey("service.name")));

        // Verify Log
        List<LogRecordData> logs = logExporter.getFinishedLogRecordItems();
        LogRecordData logRecord = logs.stream()
                .filter(l -> l.getBodyValue() != null
                        && l.getBodyValue().asString().contains("Doing some work"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected log message not found. Captured logs: " + logs));
        assertEquals(span.getSpanContext().getTraceId(), logRecord.getSpanContext().getTraceId());
        assertEquals(span.getSpanContext().getSpanId(), logRecord.getSpanContext().getSpanId());
    }

    @Test
    public void testSpanAttributes() {
        TracedService service = IGuiceContext.get(TracedService.class);

        service.methodWithAttributes("world", 42, new java.util.HashMap<>(java.util.Map.of("key", "value")));

        List<SpanData> spans = spanExporter.getFinishedSpanItems();
        SpanData span = spans.stream()
                .filter(s -> s.getName().equals("AttributeSpan"))
                .findFirst()
                .orElseThrow();

        assertEquals("world", span.getAttributes().get(AttributeKey.stringKey("param1")));
        assertEquals(42L, span.getAttributes().get(AttributeKey.longKey("p2")));
        assertEquals("Hello world 42", span.getAttributes().get(AttributeKey.stringKey("my_result")));
    }

    @Test
    public void testUniTracing() {
        TracedService service = IGuiceContext.get(TracedService.class);

        String result = service.uniMethod("mutiny").await().indefinitely();
        assertEquals("Hello mutiny", result);

        List<SpanData> spans = spanExporter.getFinishedSpanItems();
        SpanData span = spans.stream()
                .filter(s -> s.getName().equals("UniSpan"))
                .findFirst()
                .orElseThrow();

        assertEquals("mutiny", span.getAttributes().get(AttributeKey.stringKey("uni_param")));
        assertEquals("Hello mutiny", span.getAttributes().get(AttributeKey.stringKey("uni_result")));
    }

    @Test
    public void testNestedUniTracing() {
        TracedService service = IGuiceContext.get(TracedService.class);

        String result = service.nestedOuter().await().indefinitely();
        assertEquals("inner", result);

        List<SpanData> spans = spanExporter.getFinishedSpanItems();
        assertTrue(spans.size() >= 2, "Should have at least 2 spans");

        SpanData outerSpan = spans.stream()
                .filter(s -> s.getName().equals("NestedOuter"))
                .findFirst()
                .orElseThrow();
        SpanData innerSpan = spans.stream()
                .filter(s -> s.getName().equals("NestedInner"))
                .findFirst()
                .orElseThrow();

        // Verify both spans were created successfully
        assertNotNull(outerSpan.getSpanContext().getTraceId());
        assertNotNull(innerSpan.getSpanContext().getTraceId());
    }

    @Test
    public void testFutureTracing() {
        TracedService service = IGuiceContext.get(TracedService.class);

        assertEquals(
                "future",
                service.futureMethod().toCompletionStage().toCompletableFuture().join());

        SpanData span = spanExporter.getFinishedSpanItems().stream()
                .filter(s -> s.getName().equals("FutureSpan"))
                .findFirst()
                .orElseThrow();
        assertEquals("future", span.getAttributes().get(AttributeKey.stringKey("future_result")));
    }

    @Test
    void classLevelTracingRecordsTypedAndNullAttributes() throws NoSuchMethodException {
        var service = IGuiceContext.get(TracedService.class);
        assertNull(service.typedAttributes(true, 42L, 1.25, 0.5f, null));

        var attributes = finishedSpan("TracedService.typedAttributes").getAttributes();
        var parameters = TracedService.class
                .getMethod("typedAttributes", boolean.class, long.class, double.class, float.class, Object.class)
                .getParameters();
        assertEquals(true, attributes.get(AttributeKey.booleanKey("flag")));
        assertEquals(42L, attributes.get(AttributeKey.longKey("count")));
        assertEquals(1.25, attributes.get(AttributeKey.doubleKey("ratio")));
        assertEquals(0.5, attributes.get(AttributeKey.doubleKey("fraction")));
        assertEquals("null", attributes.get(AttributeKey.stringKey(parameters[4].getName())));
        assertEquals("null", attributes.get(AttributeKey.stringKey("return_value")));
    }

    @Test
    void synchronousFailureRecordsErrorAndRestoresSeededParent() throws Exception {
        var service = IGuiceContext.get(TracedService.class);
        var scoper = IGuiceContext.get(CallScoper.class);
        var parent = OpenTelemetrySDKConfigurator.getOpenTelemetry()
                .getTracer("test").spanBuilder("seeded-parent").startSpan();
        var failure = new IllegalStateException("synchronous failure");
        try {
            inCallScope(scoper, () -> {
                scoper.seed(SPAN, parent);
                assertSame(failure, assertThrows(IllegalStateException.class, () -> service.failSynchronously(failure)));
                assertSame(parent, scoper.getValues().get(SPAN));
                var span = assertFailedSpan("SyncFailure", failure);
                assertEquals(parent.getSpanContext(), span.getParentSpanContext());
            });
        } finally {
            parent.end();
        }
    }

    @Test
    void failedUniEndsOnSubscriptionAndClearsUnseededScope() throws Exception {
        var service = IGuiceContext.get(TracedService.class);
        var scoper = IGuiceContext.get(CallScoper.class);
        var failure = new IllegalStateException("Uni failure");
        inCallScope(scoper, () -> {
            var result = service.failUni(failure);
            assertTrue(spanExporter.getFinishedSpanItems().stream().noneMatch(span -> span.getName().equals("UniFailure")));
            var completion = result.subscribeAsCompletionStage();
            assertTrue(completion.isCompletedExceptionally());
            assertSame(failure, assertThrows(CompletionException.class, completion::join).getCause());
            assertFailedSpan("UniFailure", failure);
            assertFalse(scoper.getValues().containsKey(SPAN));
        });
    }

    @Test
    void failedFutureEndsOnCompletionAndPreservesCause() {
        var service = IGuiceContext.get(TracedService.class);
        var failure = new IllegalStateException("Future failure");
        var promise = Promise.<String>promise();
        var result = service.failFuture(promise.future());
        assertFalse(result.isComplete());
        assertTrue(spanExporter.getFinishedSpanItems().stream().noneMatch(span -> span.getName().equals("FutureFailure")));

        promise.fail(failure);
        assertSame(failure, result.cause());
        assertFailedSpan("FutureFailure", failure);
    }

    private SpanData finishedSpan(String name) {
        var spans = spanExporter.getFinishedSpanItems().stream().filter(span -> span.getName().equals(name)).toList();
        assertEquals(1, spans.size(), "Finished spans named " + name);
        return spans.getFirst();
    }

    private static void inCallScope(CallScoper scoper, Runnable assertions) throws Exception {
        var outcome = new CompletableFuture<Void>();
        IGuiceContext.get(Vertx.class).getOrCreateContext().runOnContext(ignored -> {
            try {
                scoper.enter();
                try {
                    assertions.run();
                } finally {
                    scoper.exit();
                }
                outcome.complete(null);
            } catch (Throwable error) {
                outcome.completeExceptionally(error);
            }
        });
        outcome.get(10, TimeUnit.SECONDS);
    }

    private SpanData assertFailedSpan(String name, RuntimeException failure) {
        var span = finishedSpan(name);
        assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals(failure.getMessage(), span.getStatus().getDescription());
        assertTrue(span.getEvents().stream().anyMatch(event -> event.getName().equals("exception")
                && failure.getMessage().equals(event.getAttributes().get(AttributeKey.stringKey("exception.message")))));
        return span;
    }

    @Test
    public void testLogSignalsConfig() {
        OpenTelemetrySDKConfigurator.reset();
        String signalLoggingProperty = "otel.java.logging.exporter.enabled";
        String previousValue = System.getProperty(signalLoggingProperty);
        // Custom options with logSignals = true
        TelemetryOptions customOptions = new TelemetryOptions() {
            @Override
            public Class<? extends java.lang.annotation.Annotation> annotationType() {
                return TelemetryOptions.class;
            }

            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public String serviceName() {
                return "LogSignalTest";
            }

            @Override
            public String otlpEndpoint() {
                return "http://localhost:4317";
            }

            @Override
            public String tracesEndpoint() {
                return "";
            }

            @Override
            public String logsEndpoint() {
                return "";
            }

            @Override
            public boolean exportLogs() {
                return true;
            }

            @Override
            public boolean useInMemoryExporters() {
                return true;
            }

            @Override
            public boolean configureLogs() {
                return true;
            }

            @Override
            public String serviceVersion() {
                return "1.0.0";
            }

            @Override
            public String deploymentEnvironment() {
                return "test";
            }

            @Override
            public int maxBatchSize() {
                return 1;
            }

            @Override
            public int maxLogBatchSize() {
                return 1;
            }

            @Override
            public boolean logSignals() {
                return true;
            }
        };

        // Use public setter instead of direct field access
        TelemetryPreStartup.setOptions(customOptions);

        OpenTelemetrySDKConfigurator.initialize();
        assertEquals("true", System.getProperty(signalLoggingProperty));
        OpenTelemetrySDKConfigurator.reset();
        assertEquals(previousValue, System.getProperty(signalLoggingProperty));
    }
}
