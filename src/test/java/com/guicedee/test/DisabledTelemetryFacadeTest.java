// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.telemetry.GuicedTelemetry;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.*;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import org.junit.jupiter.api.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class DisabledTelemetryFacadeTest {
    private String previous;

    @BeforeEach
    void disable() {
        previous = System.getProperty("TELEMETRY_ENABLED");
        OpenTelemetrySDKConfigurator.reset();
        System.setProperty("TELEMETRY_ENABLED", "false");
        OpenTelemetrySDKConfigurator.initialize();
    }

    @AfterEach
    void restore() {
        OpenTelemetrySDKConfigurator.reset();
        if (previous == null) System.clearProperty("TELEMETRY_ENABLED");
        else System.setProperty("TELEMETRY_ENABLED", previous);
    }

    @Test
    void disabledBoundariesDoNotInitializeGlobalTelemetry() {
        assertFalse(GuicedTelemetry.startServerSpan("GET", "/test", MultiMap.caseInsensitiveMultiMap())
                .getSpanContext()
                .isValid());
        assertFalse(GuicedTelemetry.startClientSpan("GET", "http://localhost/test")
                .getSpanContext()
                .isValid());
        assertFalse(GuicedTelemetry.startSpan("internal").getSpanContext().isValid());
        assertSame(OpenTelemetry.noop(), GuicedTelemetry.openTelemetry());
        // GlobalOpenTelemetry.get() would lock in its no-op instance and make this fail.
        assertDoesNotThrow(() -> GlobalOpenTelemetry.set(OpenTelemetry.noop()));
    }

    @Test
    void disabledReactiveBoundariesPreserveTheOperationAndCancellation() {
        var cancelled = new AtomicBoolean();
        Uni<String> operation = Uni.createFrom().emitter(e -> e.onTermination(() -> cancelled.set(true)));
        Span span = GuicedTelemetry.startSpan("disabled");
        assertSame(operation, GuicedTelemetry.withSpan(span, operation));
        assertSame(operation, GuicedTelemetry.finish(span, operation));
        var subscription =
                GuicedTelemetry.finish(span, operation).subscribe().with(ignored -> fail("No item expected"));
        subscription.cancel();
        assertTrue(cancelled.get());
        Future<String> future = Future.failedFuture("expected");
        assertSame(future, GuicedTelemetry.withSpan(span, future));
        assertSame(future, GuicedTelemetry.finish(span, future));
    }

    @Test
    void validNonRecordingExternalSpansStillPropagate() {
        Span parent = Span.wrap(SpanContext.create(
                "12345678901234567890123456789012",
                "1234567890123456",
                TraceFlags.getDefault(),
                TraceState.getDefault()));
        assertFalse(parent.isRecording());
        Uni<String> operation =
                Uni.createFrom().item(() -> Span.current().getSpanContext().getTraceId());
        assertEquals(
                parent.getSpanContext().getTraceId(),
                GuicedTelemetry.withSpan(parent, operation).await().indefinitely());
        assertFalse(Span.current().getSpanContext().isValid());
    }
}
