// SPDX-License-Identifier: Apache-2.0
package com.guicedee.telemetry.implementations;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.telemetry.GuicedTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/**
 * Makes the OpenTelemetry API injectable, as MicroProfile Telemetry requires.
 *
 * <p>{@link OpenTelemetry} and {@link Tracer} resolve against the configured SDK, or the no-op
 * implementation when telemetry is disabled. {@link Span} and {@link Baggage} are views of the
 * current context. They are resolved on every call, so a reference held by a long-lived object
 * always describes the active request rather than the one that existed at injection time.</p>
 */
public class TelemetryBindingsModule extends AbstractModule implements IGuiceModule<TelemetryBindingsModule> {
    /** Name of the instrumentation scope for tracers injected from this module. */
    public static final String INSTRUMENTATION_NAME = "com.guicedee.telemetry";

    /**
     * Creates a new bindings module.
     */
    public TelemetryBindingsModule() {
        // ServiceLoader creates the module before Guice calls configure().
    }

    /**
     * Provides the configured OpenTelemetry instance.
     *
     * @return the SDK-backed instance, or the no-op instance while telemetry is disabled
     */
    @Provides
    OpenTelemetry openTelemetry() {
        return GuicedTelemetry.openTelemetry();
    }

    /**
     * Provides a tracer for the Guiced instrumentation scope.
     *
     * @param openTelemetry the configured OpenTelemetry instance
     * @return a tracer from the instance
     */
    @Provides
    Tracer tracer(OpenTelemetry openTelemetry) {
        return openTelemetry.getTracer(INSTRUMENTATION_NAME);
    }

    /**
     * Provides a view of the span that is current at each call.
     *
     * @return a span that delegates to {@link Span#current()}
     */
    @Provides
    Span span() {
        return currentView(Span.class, Span::current);
    }

    /**
     * Provides a view of the baggage that is current at each call.
     *
     * @return baggage that delegates to {@link Baggage#current()}
     */
    @Provides
    Baggage baggage() {
        return currentView(Baggage.class, Baggage::current);
    }

    private static <T> T currentView(Class<T> type, java.util.function.Supplier<T> current) {
        InvocationHandler handler = (proxy, method, arguments) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> type.getSimpleName() + " view of the current context";
                };
            }
            try {
                return method.invoke(current.get(), arguments);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        };
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
