// SPDX-License-Identifier: Apache-2.0
package com.guicedee.telemetry.implementations;

import com.guicedee.telemetry.TelemetryOptions;
import com.guicedee.client.Environment;
import com.guicedee.telemetry.spi.GuiceTelemetryRegistration;
import com.guicedee.client.utils.LogUtils;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.testing.exporter.InMemoryLogRecordExporter;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.logs.export.SimpleLogRecordProcessor;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.instrumentation.log4j.appender.v2_17.OpenTelemetryAppender;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import lombok.Getter;
import lombok.extern.log4j.Log4j2;

import java.util.ServiceLoader;
import java.util.HashMap;
import java.util.Map;

/**
 * Configures and initializes the OpenTelemetry SDK based on {@link TelemetryOptions}.
 *
 * <p>Supports OTLP HTTP exporters for production and in-memory exporters for testing.
 * The SDK is initialized once and made available via {@link #getOpenTelemetry()}.</p>
 */
@Log4j2
public class OpenTelemetrySDKConfigurator {

    /**
     * Private constructor — utility class.
     */
    private OpenTelemetrySDKConfigurator() {}

    private static volatile OpenTelemetry openTelemetry;
    private static OpenTelemetrySdk ownedSdk;
    private static OpenTelemetry installedGlobal;
    private static Appender ownedAppender;
    private static Thread shutdownHook;
    private static final Map<String, PropertyOverride> propertyOverrides = new HashMap<>();
    private static final Map<java.util.logging.Logger, java.util.logging.Level> previousLogLevels = new HashMap<>();
    private record PropertyOverride(String previous, String value) {}

    /** True only after configuration explicitly disabled this integration. */
    @Getter
    private static volatile boolean disabled;

    @Getter
    private static InMemorySpanExporter inMemorySpanExporter;

    @Getter
    private static InMemoryLogRecordExporter inMemoryLogRecordExporter;

    private static final String APPENDER_NAME = "OpenTelemetryAppender";
    private static final String JDK_HTTP_SENDER = "io.opentelemetry.exporter.sender.jdk.internal.JdkHttpSenderProvider";

    private record ExportSettings(boolean inMemory, boolean exportLogs, String tracesEndpoint, String logsEndpoint,
                                  int maxBatchSize, int maxLogBatchSize) {}

    private record SdkSettings(String serviceName, Resource resource, ExportSettings exports,
                               boolean configureLogs, boolean logSignals) {}

    /**
     * Initializes the OpenTelemetry SDK if not already initialized.
     *
     * <p>Reads configuration from {@link TelemetryPreStartup},
     * creates exporters, tracer and logger providers, and registers SPI hooks.</p>
     */
    public static synchronized void initialize() {
        if (openTelemetry != null) {
            return;
        }

        SdkSettings settings = resolveSettings(TelemetryPreStartup.getOptions());
        if (settings == null) {
            disabled = true;
            openTelemetry = OpenTelemetry.noop();
            log.info("🚫 Telemetry is disabled via configuration.");
            return;
        }

        ExportSettings exports = settings.exports();
        SpanExporter spanExporter = createSpanExporter(exports);
        LogRecordExporter logExporter = createLogExporter(exports);
        log.info("Using {} span exporter", exports.inMemory() ? "InMemory" : "OTLP HTTP to " + exports.tracesEndpoint());
        if (!exports.exportLogs()) {
            log.info("OTLP log export is disabled (exportLogs=false). No log exporter/appender will be registered.");
        }
        if (settings.logSignals()) {
            enableSignalLogging();
        }

        ownedSdk = buildSdk(settings.resource(), exports, spanExporter, logExporter);
        registerGlobal(ownedSdk, exports.inMemory());
        openTelemetry = ownedSdk;
        if (settings.configureLogs()) {
            configureLogging(exports.exportLogs());
        }

        for (var registration : ServiceLoader.load(GuiceTelemetryRegistration.class)) {
            openTelemetry = registration.configure(openTelemetry);
        }
        log.info("OpenTelemetry SDK initialized for service: {}", settings.serviceName());
    }

    private static SdkSettings resolveSettings(TelemetryOptions options) {
        String serviceName = "GuicedEE-Service";
        String serviceVersion = "1.0.0";
        String deploymentEnvironment = "production";
        String endpoint = "http://localhost:4318";
        String tracesEndpointOption = "";
        String logsEndpointOption = "";
        boolean enabled = true;
        boolean useInMemory = false;
        boolean configureLogs = true;
        boolean exportLogs = true;
        boolean logSignals = false;
        int maxBatchSize = 512;
        int maxLogBatchSize = 512;

        if (options != null) {
            enabled = options.enabled();
            useInMemory = options.useInMemoryExporters();
            configureLogs = options.configureLogs();
            exportLogs = options.exportLogs();
            logSignals = options.logSignals();
            serviceVersion = options.serviceVersion();
            deploymentEnvironment = options.deploymentEnvironment();
            maxBatchSize = options.maxBatchSize();
            maxLogBatchSize = options.maxLogBatchSize();
            tracesEndpointOption = options.tracesEndpoint();
            logsEndpointOption = options.logsEndpoint();
            serviceName = nonBlankOrDefault(options.serviceName(), serviceName);
            endpoint = nonBlankOrDefault(options.otlpEndpoint(), endpoint);
            log.info(
                    "📋 Options found: enabled={}, useInMemory={}, serviceName={}, endpoint={}",
                    enabled,
                    useInMemory,
                    serviceName,
                    endpoint);
        } else {
            log.info("📋 No options found, using defaults");
        }

        // Environment configuration works even when no options annotation was discovered.
        enabled = Boolean.parseBoolean(
                Environment.getSystemPropertyOrEnvironment("TELEMETRY_ENABLED", String.valueOf(enabled)));
        if (!enabled) {
            return null;
        }
        useInMemory = Boolean.parseBoolean(
                Environment.getSystemPropertyOrEnvironment("TELEMETRY_USE_IN_MEMORY", String.valueOf(useInMemory)));
        configureLogs = Boolean.parseBoolean(
                Environment.getSystemPropertyOrEnvironment("TELEMETRY_CONFIGURE_LOGS", String.valueOf(configureLogs)));
        exportLogs = Boolean.parseBoolean(
                Environment.getSystemPropertyOrEnvironment("TELEMETRY_EXPORT_LOGS", String.valueOf(exportLogs)));
        logSignals = Boolean.parseBoolean(
                Environment.getSystemPropertyOrEnvironment("TELEMETRY_LOG_SIGNALS", String.valueOf(logSignals)));
        serviceName = Environment.getSystemPropertyOrEnvironment("TELEMETRY_SERVICE_NAME", serviceName);
        serviceVersion = Environment.getSystemPropertyOrEnvironment("TELEMETRY_SERVICE_VERSION", serviceVersion);
        deploymentEnvironment =
                Environment.getSystemPropertyOrEnvironment("TELEMETRY_DEPLOYMENT_ENVIRONMENT", deploymentEnvironment);
        endpoint = Environment.getSystemPropertyOrEnvironment("TELEMETRY_OTLP_ENDPOINT", endpoint);
        tracesEndpointOption =
                Environment.getSystemPropertyOrEnvironment("TELEMETRY_TRACES_ENDPOINT", tracesEndpointOption);
        logsEndpointOption = Environment.getSystemPropertyOrEnvironment("TELEMETRY_LOGS_ENDPOINT", logsEndpointOption);
        maxBatchSize = Integer.parseInt(
                Environment.getSystemPropertyOrEnvironment("TELEMETRY_MAX_BATCH_SIZE", String.valueOf(maxBatchSize)));
        maxLogBatchSize = Integer.parseInt(Environment.getSystemPropertyOrEnvironment(
                "TELEMETRY_MAX_LOG_BATCH_SIZE", String.valueOf(maxLogBatchSize)));

        // The standard OTLP endpoint overrides the shared endpoint for network exporters.
        if (!useInMemory) {
            endpoint = Environment.getSystemPropertyOrEnvironment(
                    "OTEL_EXPORTER_OTLP_ENDPOINT", endpoint);
        }

        // Resolve per-signal endpoints. Tempo/Jaeger only accept traces (/v1/traces);
        // sending logs to them produces an HTTP 404 on /v1/logs, so logs may need a
        // separate logs-capable backend (Loki / OTel Collector) or to be disabled.
        String tracesEndpoint = resolveSignalEndpoint(
                "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", tracesEndpointOption, endpoint, "/v1/traces");
        String logsEndpoint =
                resolveSignalEndpoint("OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", logsEndpointOption, endpoint, "/v1/logs");

        log.info(
                "📡 Final telemetry endpoints: traces={}, logs={} (exportLogs={}), Use InMemory: {}",
                tracesEndpoint,
                exportLogs ? logsEndpoint : "<disabled>",
                exportLogs,
                useInMemory);

        Resource resource = Resource.getDefault()
                .merge(Resource.create(Attributes.of(
                        AttributeKey.stringKey("service.name"), serviceName,
                        AttributeKey.stringKey("service.version"), serviceVersion,
                        AttributeKey.stringKey("deployment.environment"), deploymentEnvironment,
                        AttributeKey.stringKey("host.name"),
                                Environment.getSystemPropertyOrEnvironment(
                                        "HOSTNAME", "localhost"))));

        return new SdkSettings(serviceName, resource,
                new ExportSettings(useInMemory, exportLogs, tracesEndpoint, logsEndpoint, maxBatchSize, maxLogBatchSize),
                configureLogs, logSignals);
    }

    private static String nonBlankOrDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private static SpanExporter createSpanExporter(ExportSettings settings) {
        if (settings.inMemory()) {
            inMemorySpanExporter = InMemorySpanExporter.create();
            return inMemorySpanExporter;
        }

        // Select the JPMS-compatible sender. Retain the legacy key for older exporter builds.
        overrideProperty("io.opentelemetry.sdk.common.export.HttpSenderProvider", JDK_HTTP_SENDER);
        overrideProperty("io.opentelemetry.exporter.internal.http.HttpSenderProvider", JDK_HTTP_SENDER);
        return OtlpHttpSpanExporter.builder().setEndpoint(settings.tracesEndpoint()).build();
    }

    private static LogRecordExporter createLogExporter(ExportSettings settings) {
        if (!settings.exportLogs()) {
            return null;
        }
        if (settings.inMemory()) {
            inMemoryLogRecordExporter = InMemoryLogRecordExporter.create();
            return inMemoryLogRecordExporter;
        }
        return OtlpHttpLogRecordExporter.builder().setEndpoint(settings.logsEndpoint()).build();
    }

    private static void enableSignalLogging() {
        log.info("📝 Enabling signal logging (OTel internal logging)");
        overrideProperty("otel.java.logging.exporter.enabled", "true");
        // Also set the level for the OTLP exporter loggers if possible
        for (String name : java.util.List.of("io.opentelemetry.exporter.otlp",
                "io.opentelemetry.sdk.trace.export", "io.opentelemetry.sdk.logs.export")) {
            var logger = java.util.logging.Logger.getLogger(name);
            previousLogLevels.put(logger, logger.getLevel());
            logger.setLevel(java.util.logging.Level.FINEST);
        }
    }

    private static OpenTelemetrySdk buildSdk(Resource resource, ExportSettings exports,
                                             SpanExporter spanExporter, LogRecordExporter logExporter) {
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
                .addSpanProcessor(
                        exports.inMemory()
                                ? SimpleSpanProcessor.create(spanExporter)
                                : BatchSpanProcessor.builder(spanExporter)
                                        .setMaxExportBatchSize(exports.maxBatchSize())
                                        .build())
                .setResource(resource)
                .build();

        var sdkBuilder = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .setPropagators(io.opentelemetry.context.propagation.ContextPropagators.create(
                        io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator.getInstance()));
        if (logExporter != null) {
            sdkBuilder.setLoggerProvider(buildLoggerProvider(resource, exports, logExporter));
        }
        return sdkBuilder.build();
    }

    private static SdkLoggerProvider buildLoggerProvider(Resource resource, ExportSettings exports,
                                                         LogRecordExporter logExporter) {
        return SdkLoggerProvider.builder()
                .addLogRecordProcessor(
                        exports.inMemory()
                                ? SimpleLogRecordProcessor.create(logExporter)
                                : BatchLogRecordProcessor.builder(logExporter)
                                        .setMaxExportBatchSize(exports.maxLogBatchSize())
                                        .build())
                .setResource(resource)
                .build();
    }

    private static void registerGlobal(OpenTelemetrySdk sdk, boolean inMemory) {
        if (!inMemory) {
            shutdownHook = new Thread(OpenTelemetrySDKConfigurator::shutdownOwned, "guicedee-telemetry-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
        }
        try {
            GlobalOpenTelemetry.set(sdk);
            installedGlobal = GlobalOpenTelemetry.get();
        } catch (IllegalStateException e) {
            // Already set, nothing we can do but log it
            log.warn("⚠️ GlobalOpenTelemetry already set, cannot register new SDK: {}", e.getMessage());
        }
    }

    private static void configureLogging(boolean exportLogs) {
        LogUtils.addHighlightedConsoleLogger(Level.INFO);
        if (!exportLogs) {
            log.info("configureLogs=true but exportLogs=false; skipping OpenTelemetry Log4j2 appender.");
            return;
        }
        try {
            LoggerContext context = (LoggerContext) LogManager.getContext(false);
            var configuration = context.getConfiguration();
            if (configuration.getAppender(APPENDER_NAME) != null) {
                log.debug("An external OpenTelemetry appender is already configured");
            } else {
                OpenTelemetryAppender appender = OpenTelemetryAppender.builder()
                        .setName(APPENDER_NAME)
                        .setOpenTelemetry(openTelemetry)
                        .build();
                appender.start();
                configuration.addAppender(appender);
                ownedAppender = appender;
                // AppenderControl filters run before Log4j's recursion check.
                configuration.getRootLogger().addAppender(appender, Level.ALL, new AbstractFilter() {
                    @Override
                    public Result filter(LogEvent event) {
                        String logger = event.getLoggerName();
                        return logger != null
                                        && (logger.equals("io.opentelemetry")
                                                || logger.startsWith("io.opentelemetry."))
                                ? Result.DENY
                                : Result.NEUTRAL;
                    }
                });
                context.updateLoggers();
                log.info("✅ OpenTelemetry Log4j2 Appender registered.");
            }
        } catch (Exception e) {
            log.warn(
                    "⚠️ Could not register OpenTelemetry Log4j2 Appender. Ensure opentelemetry-log4j-appender is on classpath.",
                    e);
        }
    }

    /**
     * Returns the configured OpenTelemetry instance, initializing it if necessary.
     *
     * @return the OpenTelemetry instance
     */
    public static OpenTelemetry getOpenTelemetry() {
        if (openTelemetry == null) {
            initialize();
        }
        return openTelemetry;
    }

    /**
     * Shuts down and resets the OpenTelemetry SDK, clearing all state.
     */
    public static synchronized void reset() {
        shutdownOwned();
        var context = (LoggerContext) LogManager.getContext(false);
        var configured = context.getConfiguration().getAppender(APPENDER_NAME);
        if (configured != null) removeTelemetryAppender(context, configured);
        GlobalOpenTelemetry.resetForTest();
    }

    static synchronized void shutdownOwned() {
        // Detach first: SDK shutdown may itself emit diagnostics through JUL/Log4j.
        if (ownedAppender != null) {
            removeTelemetryAppender((LoggerContext) LogManager.getContext(false), ownedAppender);
            ownedAppender = null;
        }
        var sdk = ownedSdk;
        ownedSdk = null;
        if (installedGlobal != null && GlobalOpenTelemetry.getOrNoop() == installedGlobal) {
            GlobalOpenTelemetry.resetForTest();
        }
        installedGlobal = null;
        if (shutdownHook != null) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException jvmExiting) {
                // The JVM is already running shutdown hooks.
            }
            shutdownHook = null;
        }
        openTelemetry = null;
        disabled = false;
        inMemorySpanExporter = null;
        inMemoryLogRecordExporter = null;
        TelemetryPreStartup.reset();
        try {
            if (sdk != null) sdk.close();
        } finally {
            var properties = System.getProperties();
            propertyOverrides.forEach((key, change) -> properties.computeIfPresent(key, (ignored, value) ->
                    change.value().equals(value) ? change.previous() : value));
            propertyOverrides.clear();
            previousLogLevels.forEach((logger, level) -> {
                if (logger.getLevel() == java.util.logging.Level.FINEST) logger.setLevel(level);
            });
            previousLogLevels.clear();
        }
    }

    private static void overrideProperty(String key, String value) {
        propertyOverrides.put(key, new PropertyOverride(System.setProperty(key, value), value));
    }

    private static void removeTelemetryAppender(LoggerContext context, Appender owned) {
        var configuration = context.getConfiguration();
        String name = owned.getName();
        var loggers = new java.util.HashSet<>(configuration.getLoggers().values());
        loggers.add(configuration.getRootLogger());
        for (var logger : loggers) {
            if (logger.getAppenders().get(name) == owned) logger.removeAppender(name);
        }
        configuration.getAppenders().remove(name, owned);
        context.updateLoggers();
        owned.stop();
    }

    /**
     * Returns whether the SDK has been reset (i.e. not currently initialized).
     *
     * @return {@code true} if the SDK is not initialized
     */
    public static boolean isReset() {
        return openTelemetry == null;
    }

    /**
     * Resolves the full OTLP/HTTP endpoint URL for a single signal.
     *
     * <p>Resolution order:</p>
     * <ol>
     *     <li>The signal-specific environment variable / system property
     *         (e.g. {@code OTEL_EXPORTER_OTLP_TRACES_ENDPOINT}) — used verbatim.</li>
     *     <li>The {@code optionEndpoint} from {@link TelemetryOptions} (e.g.
     *         {@code tracesEndpoint()} / {@code logsEndpoint()}) — used verbatim.</li>
     *     <li>The shared {@code baseEndpoint} with {@code signalPath} appended
     *         (only if not already present).</li>
     * </ol>
     *
     * <p>The OTLP/HTTP exporters post to the configured endpoint <em>verbatim</em>;
     * they do not append the signal sub-path. This helper guarantees the correct
     * {@code /v1/traces} or {@code /v1/logs} path is present so bare base URLs do
     * not POST to {@code /} (which a Collector/Tempo answers with HTTP 404).</p>
     *
     * @param envVar      the signal-specific env/system-property name
     * @param optionEndpoint the per-signal endpoint from the options annotation (may be blank)
     * @param baseEndpoint the shared base endpoint
     * @param signalPath  the signal sub-path, e.g. {@code /v1/traces}
     * @return the fully-qualified signal endpoint
     */
    static String resolveSignalEndpoint(String envVar, String optionEndpoint, String baseEndpoint, String signalPath) {
        String override = com.guicedee.client.Environment.getSystemPropertyOrEnvironment(envVar, null);
        if (override != null && !override.isBlank()) {
            return override.trim();
        }
        if (optionEndpoint != null && !optionEndpoint.isBlank()) {
            return optionEndpoint.trim();
        }
        String base = baseEndpoint == null ? "" : baseEndpoint.trim();
        // Strip any trailing slash on the base before deciding.
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        // If a signal sub-path (or any /v1/* path) is already present, keep as-is.
        if (base.endsWith(signalPath) || base.contains("/v1/")) {
            return base;
        }
        return base + signalPath;
    }
}
