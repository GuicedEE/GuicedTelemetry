// SPDX-License-Identifier: Apache-2.0
package com.guicedee.telemetry.implementations;

import com.guicedee.client.services.config.IGuiceScanModuleInclusions;

import java.util.HashSet;
import java.util.Set;

/**
 * Declares modules to include in the ClassGraph scan for telemetry.
 */
public class GuiceTelemetryModuleInclusions implements IGuiceScanModuleInclusions<GuiceTelemetryModuleInclusions> {
    /**
     * Creates a new module inclusions instance.
     */
    public GuiceTelemetryModuleInclusions() {
        // ServiceLoader creates this provider without any startup state.
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<String> includeModules() {
        return new HashSet<>();
    }
}
