// SPDX-License-Identifier: Apache-2.0
package com.guicedee.telemetry.implementations;

import com.google.inject.AbstractModule;
import com.google.inject.matcher.Matchers;
import com.guicedee.client.services.lifecycle.IGuiceModule;
import com.guicedee.telemetry.annotations.Trace;
import com.guicedee.telemetry.interceptors.TraceMethodInterceptor;

/**
 * Guice module that binds the {@link TraceMethodInterceptor} to any class or
 * method annotated with {@link Trace}.
 */
public class TraceModule extends AbstractModule implements IGuiceModule<TraceModule> {
    /**
     * Creates a new trace module.
     */
    public TraceModule() {
        // ServiceLoader creates the module before Guice calls configure().
    }

    /**
     * Binds the trace interceptor to classes and methods annotated with {@link Trace}.
     */
    @Override
    protected void configure() {
        if (TelemetryPreStartup.getOptions() != null
                && !TelemetryPreStartup.getOptions().enabled()) {
            return;
        }
        TraceMethodInterceptor interceptor = new TraceMethodInterceptor();
        // Intercept any method where the TYPE is annotated with @Trace
        bindInterceptor(Matchers.annotatedWith(Trace.class), Matchers.any(), interceptor);
        // Intercept any method that is itself annotated with @Trace
        bindInterceptor(Matchers.any(), Matchers.annotatedWith(Trace.class), interceptor);
    }
}
