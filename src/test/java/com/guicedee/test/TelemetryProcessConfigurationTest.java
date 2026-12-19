// SPDX-License-Identifier: Apache-2.0
package com.guicedee.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.client.services.IGuiceDiscovery;
import com.guicedee.client.utils.Discovery;
import com.guicedee.telemetry.GuicedTelemetry;
import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.telemetry.implementations.OpenTelemetrySDKConfigurator;
import com.guicedee.telemetry.implementations.TelemetryPreStartup;
import io.opentelemetry.api.common.AttributeKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class TelemetryProcessConfigurationTest {
    private final Map<String, String> previousProperties = new HashMap<>();

    @AfterEach
    void restoreConfiguration() {
        try {
            OpenTelemetrySDKConfigurator.reset();
            IGuiceContext.instance().destroy();
        } finally {
            ProcessDiscovery.register();
            previousProperties.forEach((key, value) -> {
                if (value == null) {
                    System.clearProperty(key);
                } else {
                    System.setProperty(key, value);
                }
            });
        }
    }

    @Test
    void processModuleRejectsMissingTelemetryDeclaration() {
        selectTestProcessModule();
        var failure = assertThrows(IllegalStateException.class, new TelemetryPreStartup()::onStartup);
        assertEquals("No telemetry configuration declared in the process module", failure.getMessage());
        assertTrue(OpenTelemetrySDKConfigurator.isReset());
    }

    @Test
    void processModuleRejectsTwoTelemetryDeclarations() {
        selectTestProcessModule(TelemetryIntegrationTest.class, TracedService.class);
        var failure = assertThrows(IllegalStateException.class, new TelemetryPreStartup()::onStartup);
        assertEquals("Only one telemetry configuration may be declared in the process module", failure.getMessage());
        assertTrue(OpenTelemetrySDKConfigurator.isReset());
    }

    @Test
    void processModuleUsesModernDeclaration() {
        selectTestProcessModule(TelemetryIntegrationTest.class);
        var startup = new TelemetryPreStartup().onStartup().getFirst();
        assertTrue(startup.succeeded());
        assertEquals(Boolean.TRUE, startup.result());
        assertEquals(TelemetryOptions.class, TelemetryPreStartup.getOptions().annotationType());
        assertNotNull(OpenTelemetrySDKConfigurator.getInMemorySpanExporter());
    }

    @Test
    void processModuleAdaptsLegacyDeclarationAndAppliesOverrides() {
        selectTestProcessModule(TracedService.class);
        setProperty("TELEMETRY_SERVICE_NAME", "legacy-process-override");
        setProperty("TELEMETRY_SERVICE_VERSION", "2.7-test");
        setProperty("TELEMETRY_DEPLOYMENT_ENVIRONMENT", "coverage-test");

        assertEquals(Boolean.TRUE, new TelemetryPreStartup().onStartup().getFirst().result());
        var options = TelemetryPreStartup.getOptions();
        assertEquals(TelemetryOptions.class, options.annotationType());
        assertEquals("legacy-process-override", options.serviceName());
        assertTrue(options.enabled());
        assertTrue(options.useInMemoryExporters());
        assertFalse(options.exportLogs());
        assertFalse(options.configureLogs());
        assertFalse(options.logSignals());
        var sdk = OpenTelemetrySDKConfigurator.getOpenTelemetry();
        OpenTelemetrySDKConfigurator.initialize();
        assertSame(sdk, OpenTelemetrySDKConfigurator.getOpenTelemetry());

        GuicedTelemetry.startSpan("legacy-configuration").end();
        var spans = OpenTelemetrySDKConfigurator.getInMemorySpanExporter().getFinishedSpanItems();
        assertEquals(1, spans.size());
        var resource = spans.getFirst().getResource();
        assertEquals("legacy-process-override", resource.getAttribute(AttributeKey.stringKey("service.name")));
        assertEquals("2.7-test", resource.getAttribute(AttributeKey.stringKey("service.version")));
        assertEquals("coverage-test", resource.getAttribute(AttributeKey.stringKey("deployment.environment")));
    }

    private void selectTestProcessModule(Class<?>... configurationClasses) {
        IGuiceContext.instance().destroy();
        OpenTelemetrySDKConfigurator.reset();
        String moduleName = getClass().getModule().getName();
        assertNotNull(moduleName, "Process configuration requires a named test module");
        setProperty("jdk.module.main", moduleName);
        setProperty("GUICEDEE_PROCESS_CONFIG_MODULE", moduleName);
        setProperty("GUICEDEE_DISCOVERY_MODE", "spi");
        setProperty("TELEMETRY_ENABLED", "true");
        setProperty("TELEMETRY_USE_IN_MEMORY", "true");
        setProperty("TELEMETRY_EXPORT_LOGS", "false");
        setProperty("TELEMETRY_CONFIGURE_LOGS", "false");
        setProperty("TELEMETRY_LOG_SIGNALS", "false");
        IGuiceContext.registerModule(getClass());
        ProcessDiscovery.register(configurationClasses);
    }

    private void setProperty(String key, String value) {
        previousProperties.put(key, System.setProperty(key, value));
    }

    public static class ProcessDiscovery implements IGuiceDiscovery<ProcessDiscovery> {
        private static List<Class<?>> declarations = List.of();

        static void register(Class<?>... configurationClasses) {
            declarations = List.of(configurationClasses);
            Discovery.clearRegistration();
        }

        @Override
        public List<Class<?>> classes() {
            return declarations;
        }
    }
}
