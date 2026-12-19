// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.telemetry.annotations.SpanAttribute;
import com.guicedee.telemetry.interceptors.TraceMethodInterceptor;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScopedTraceTest {
    @Test
    void scopesSpanParameterAndReturnKeysToDeclaringMethod() throws Exception {
        String key = "TELEMETRY_TRACE_COM_GUICEDEE_TEST_TRACEDSERVICE_METHODWITHATTRIBUTES_";
        var method = TracedService.class.getMethod("methodWithAttributes", String.class, int.class, Object.class);
        var saved = (java.util.Properties) System.getProperties().clone();
        try {
            System.setProperty(key + "NAME", "orders");
            System.setProperty(key + "ARG_0", "account");
            System.setProperty(key + "RETURN", "status");
            assertEquals("orders", TraceMethodInterceptor.resolveSpanName(method));
            assertEquals("account", TraceMethodInterceptor.attributeName(method, "ARG_0",
                    method.getParameters()[0].getAnnotation(SpanAttribute.class), "x"));
            assertEquals("status", TraceMethodInterceptor.attributeName(method, "RETURN",
                    method.getAnnotation(SpanAttribute.class), "y"));
            assertEquals("TestSpan", TraceMethodInterceptor.resolveSpanName(TracedService.class.getMethod("doWork")));
        } finally {
            System.setProperties(saved);
        }
    }
}
