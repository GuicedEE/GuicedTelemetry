// SPDX-License-Identifier: Apache-2.0
package com.guicedee.telemetry.implementations;

import com.guicedee.telemetry.spi.GuiceTelemetryRegistration;
import io.opentelemetry.api.OpenTelemetry;

/**
 * Default no-op Telemetry registration.
 *
 * This implementation allows Guiced environments to discover a baseline
 * telemetry configurator via ServiceLoader. It simply returns the provided
 * OpenTelemetry instance unchanged. Projects may provide their own
 * implementation with higher priority to customize the instance.
 */
public class DefaultTelemetryRegistration implements GuiceTelemetryRegistration<DefaultTelemetryRegistration> {

    /**
     * Creates a new default telemetry registration.
     */
    public DefaultTelemetryRegistration() {
        // ServiceLoader creates this stateless pass-through provider.
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public OpenTelemetry configure(OpenTelemetry openTelemetry) {
        // No-op configuration by default; projects can override via their own SPI implementation
        return openTelemetry;
    }
}
