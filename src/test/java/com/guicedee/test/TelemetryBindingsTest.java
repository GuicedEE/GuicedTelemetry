// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.google.inject.Guice;
import com.google.inject.Injector;
import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.guicedee.telemetry.implementations.TelemetryBindingsModule;
import com.guicedee.telemetry.implementations.TelemetryPreStartup;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import com.google.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TelemetryBindingsTest {

    static class Holder {
        @Inject OpenTelemetry openTelemetry;
        @Inject Tracer tracer;
        @Inject Span span;
        @Inject Baggage baggage;
    }

    @Test
    void openTelemetryTracerSpanAndBaggageAreInjectable() {
        var previous = TelemetryPreStartup.getOptions();
        OpenTelemetrySDKConfigurator.reset();
        try {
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

            Injector injector = Guice.createInjector(new TelemetryBindingsModule());
            var holder = injector.getInstance(Holder.class);

            assertNotNull(holder.openTelemetry);
            assertNotNull(holder.tracer);
            assertFalse(holder.span.getSpanContext().isValid(), "No span is current outside a scope");
            assertNull(holder.baggage.getEntryValue("key"));

            Span started = holder.tracer.spanBuilder("injected").startSpan();
            Baggage withEntry = Baggage.builder().put("key", "value").build();
            try (Scope spanScope = started.makeCurrent();
                 Scope baggageScope = withEntry.makeCurrent()) {
                assertEquals(started.getSpanContext().getSpanId(), holder.span.getSpanContext().getSpanId(),
                        "The injected span follows the current context after injection");
                assertEquals("value", holder.baggage.getEntryValue("key"));
                assertEquals(1, holder.baggage.size());
            } finally {
                started.end();
            }
            assertFalse(holder.span.getSpanContext().isValid(), "The view reverts when the scope closes");
            assertEquals(holder.span, holder.span);
            assertNotEquals(holder.span, holder.baggage);
            assertTrue(holder.span.toString().contains("current context"));
            assertEquals(1, OpenTelemetrySDKConfigurator.getInMemorySpanExporter().getFinishedSpanItems().size());
        } finally {
            OpenTelemetrySDKConfigurator.reset();
            TelemetryPreStartup.setOptions(previous);
        }
    }

    @Test
    void disabledTelemetryInjectsNoopViews() {
        var previous = TelemetryPreStartup.getOptions();
        OpenTelemetrySDKConfigurator.reset();
        try {
            TelemetryPreStartup.setOptions((TelemetryOptions) java.lang.reflect.Proxy.newProxyInstance(
                    TelemetryOptions.class.getClassLoader(),
                    new Class<?>[] {TelemetryOptions.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "annotationType" -> TelemetryOptions.class;
                        case "enabled" -> false;
                        default -> method.getDefaultValue();
                    }));
            OpenTelemetrySDKConfigurator.initialize();
            var holder = Guice.createInjector(new TelemetryBindingsModule()).getInstance(Holder.class);
            assertSame(OpenTelemetry.noop(), holder.openTelemetry);
            assertFalse(holder.tracer.spanBuilder("x").startSpan().getSpanContext().isValid());
        } finally {
            OpenTelemetrySDKConfigurator.reset();
            TelemetryPreStartup.setOptions(previous);
        }
    }
}
