// SPDX-License-Identifier: Apache-2.0
package com.guicedee.telemetry.spi;

import com.guicedee.client.services.IDefaultService;
import io.opentelemetry.api.OpenTelemetry;

/**
 * SPI for telemetry registration hooks.
 * Implementations may customize or initialize the OpenTelemetry instance.
 *
 * @param <J> the implementing type for fluent use
 */
public interface GuiceTelemetryRegistration<J extends GuiceTelemetryRegistration<J>> extends IDefaultService<J> {
    /**
     * Allow implementations to customize or wrap the provided OpenTelemetry instance.
     * Return the instance to be used by the application (may be the same instance).
     *
     * @param openTelemetry the OpenTelemetry instance to configure or wrap
     * @return the OpenTelemetry instance to use
     */
    OpenTelemetry configure(OpenTelemetry openTelemetry);
}
