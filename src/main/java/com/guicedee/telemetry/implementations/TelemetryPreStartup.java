// SPDX-License-Identifier: Apache-2.0
package com.guicedee.telemetry.implementations;

import com.guicedee.client.Environment;
import com.guicedee.client.utils.Discovery;
import com.guicedee.client.services.lifecycle.IGuicePreStartup;
import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.telemetry.annotations.Telemetry;
import io.vertx.core.Future;
import lombok.Getter;
import lombok.extern.log4j.Log4j2;

import java.util.List;

/**
 * Pre-startup hook that discovers {@link TelemetryOptions} or {@link Telemetry}
 * annotations from the classpath and initializes the OpenTelemetry SDK.
 */
@Log4j2
public class TelemetryPreStartup implements IGuicePreStartup<TelemetryPreStartup>,
        IGuicePreDestroy<TelemetryPreStartup> {

    @Override
    public void onDestroy() {
        OpenTelemetrySDKConfigurator.shutdownOwned();
    }

    @Override
    public Integer shutdownSortOrder() {
        return Integer.MAX_VALUE - 25;
    }

    /**
     * Creates a new telemetry pre-startup handler.
     */
    public TelemetryPreStartup() {
        // Guice discovers the lifecycle hook before calling onStartup().
    }

    @Getter
    private static TelemetryOptions options;

    /**
     * Sets the telemetry options programmatically.
     *
     * @param options the telemetry options to use
     */
    public static void setOptions(TelemetryOptions options) {
        TelemetryPreStartup.options = options;
    }

    /**
     * Resets the telemetry options to {@code null}.
     */
    public static void reset() {
        options = null;
    }

    /**
     * Discovers telemetry configuration and initializes the OpenTelemetry SDK.
     *
     * @return a list of futures representing startup completion
     */
    @Override
    public List<Future<Boolean>> onStartup() {
        discoverOptions();
        OpenTelemetrySDKConfigurator.initialize();
        return List.of(Future.succeededFuture(true));
    }

    private static void discoverOptions() {
        var process = Discovery.processConfigurationModule();
        if (options != null && process.isEmpty()) {
            log.debug("Telemetry options already set, skipping discovery");
            return;
        }

        TelemetryOptions declaredOptions = (process.isPresent()
                        ? Discovery.processAnnotation(TelemetryOptions.class, process.orElseThrow())
                        : Discovery.singleAnnotation(TelemetryOptions.class))
                .orElse(null);
        if (process.isPresent()) {
            Telemetry declaredLegacy = Discovery.processAnnotation(Telemetry.class, process.orElseThrow())
                    .orElse(null);
            if (declaredOptions == null && declaredLegacy == null) {
                throw new IllegalStateException("No telemetry configuration declared in the process module");
            }
            if (declaredOptions != null && declaredLegacy != null) {
                throw new IllegalStateException(
                        "Only one telemetry configuration may be declared in the process module");
            }
            options = declaredOptions != null
                    ? withEnvironmentOverrides(declaredOptions)
                    : withEnvironmentOverrides(declaredLegacy);
        } else if (declaredOptions != null) {
            options = withEnvironmentOverrides(declaredOptions);
        } else {
            Discovery.singleAnnotation(Telemetry.class)
                    .ifPresent(legacy -> options = withEnvironmentOverrides(legacy));
        }
    }

    private static TelemetryOptions withEnvironmentOverrides(TelemetryOptions telOptions) {
        return new TelemetryOptions() {
            @Override
            public Class<? extends java.lang.annotation.Annotation> annotationType() {
                return TelemetryOptions.class;
            }

            @Override
            public boolean enabled() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_ENABLED", String.valueOf(telOptions.enabled())));
            }

            @Override
            public String serviceName() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_SERVICE_NAME", telOptions.serviceName());
            }

            @Override
            public String otlpEndpoint() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_OTLP_ENDPOINT", telOptions.otlpEndpoint());
            }

            @Override
            public String tracesEndpoint() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_TRACES_ENDPOINT", telOptions.tracesEndpoint());
            }

            @Override
            public String logsEndpoint() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_LOGS_ENDPOINT", telOptions.logsEndpoint());
            }

            @Override
            public boolean exportLogs() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_EXPORT_LOGS", String.valueOf(telOptions.exportLogs())));
            }

            @Override
            public boolean useInMemoryExporters() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_USE_IN_MEMORY", String.valueOf(telOptions.useInMemoryExporters())));
            }

            @Override
            public boolean configureLogs() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_CONFIGURE_LOGS", String.valueOf(telOptions.configureLogs())));
            }

            @Override
            public String serviceVersion() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_SERVICE_VERSION", telOptions.serviceVersion());
            }

            @Override
            public String deploymentEnvironment() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_DEPLOYMENT_ENVIRONMENT", telOptions.deploymentEnvironment());
            }

            @Override
            public int maxBatchSize() {
                return Integer.parseInt(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_MAX_BATCH_SIZE", String.valueOf(telOptions.maxBatchSize())));
            }

            @Override
            public int maxLogBatchSize() {
                return Integer.parseInt(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_MAX_LOG_BATCH_SIZE", String.valueOf(telOptions.maxLogBatchSize())));
            }

            @Override
            public boolean logSignals() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_LOG_SIGNALS", String.valueOf(telOptions.logSignals())));
            }
        };
    }

    private static TelemetryOptions withEnvironmentOverrides(Telemetry tel) {
        return new TelemetryOptions() {
            @Override
            public Class<? extends java.lang.annotation.Annotation> annotationType() {
                return TelemetryOptions.class;
            }

            @Override
            public boolean enabled() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_ENABLED", String.valueOf(tel.enabled())));
            }

            @Override
            public String serviceName() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_SERVICE_NAME", tel.serviceName());
            }

            @Override
            public String otlpEndpoint() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_OTLP_ENDPOINT", tel.otlpEndpoint());
            }

            @Override
            public String tracesEndpoint() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_TRACES_ENDPOINT", tel.tracesEndpoint());
            }

            @Override
            public String logsEndpoint() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_LOGS_ENDPOINT", tel.logsEndpoint());
            }

            @Override
            public boolean exportLogs() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_EXPORT_LOGS", String.valueOf(tel.exportLogs())));
            }

            @Override
            public boolean useInMemoryExporters() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_USE_IN_MEMORY", String.valueOf(tel.useInMemoryExporters())));
            }

            @Override
            public boolean configureLogs() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_CONFIGURE_LOGS", String.valueOf(tel.configureLogs())));
            }

            @Override
            public String serviceVersion() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_SERVICE_VERSION", "1.0.0");
            }

            @Override
            public String deploymentEnvironment() {
                return Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_DEPLOYMENT_ENVIRONMENT", "production");
            }

            @Override
            public int maxBatchSize() {
                return Integer.parseInt(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_MAX_BATCH_SIZE", "512"));
            }

            @Override
            public int maxLogBatchSize() {
                return Integer.parseInt(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_MAX_LOG_BATCH_SIZE", "512"));
            }

            @Override
            public boolean logSignals() {
                return Boolean.parseBoolean(Environment.getSystemPropertyOrEnvironment(
                        "TELEMETRY_LOG_SIGNALS", String.valueOf(tel.logSignals())));
            }
        };
    }

    /**
     * Returns the sort order for this pre-startup hook.
     *
     * @return the sort order value
     */
    @Override
    public Integer sortOrder() {
        // Initialize telemetry before Vert.x builds its instance.
        return Integer.MIN_VALUE + 35;
    }
}
