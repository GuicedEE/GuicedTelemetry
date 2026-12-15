package com.guicedee.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.guicedee.telemetry.implementations.TelemetryPreStartup;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@TelemetryOptions(serviceName = "IntegrationTest", useInMemoryExporters = true)
public class TelemetryIntegrationTest {

    private static final String DISCOVERY_MODE = "GUICEDEE_DISCOVERY_MODE";

    private String previousDiscoveryMode;
    private InMemorySpanExporter spanExporter;
    private InMemoryLogRecordExporter logExporter;

    @BeforeEach
    public void setup() throws Exception {
        previousDiscoveryMode = System.setProperty(DISCOVERY_MODE, "spi");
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
            if (previousDiscoveryMode == null) {
                System.clearProperty(DISCOVERY_MODE);
            } else {
                System.setProperty(DISCOVERY_MODE, previousDiscoveryMode);
            }
        }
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
