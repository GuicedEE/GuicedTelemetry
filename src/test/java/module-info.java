// SPDX-License-Identifier: Apache-2.0
import com.guicedee.telemetry.spi.GuiceTelemetryRegistration;

open module guiced.telemetry.test {
    requires transitive com.guicedee.telemetry;
    requires org.junit.jupiter.api;
    requires com.google.guice;
    requires com.guicedee.client;
    requires com.google.common;
    requires com.guicedee.modules.services.opentelemetry;
    requires com.guicedee.health;
    requires jdk.httpserver;
    requires org.testcontainers;
    requires org.apache.logging.log4j;

    exports com.guicedee.test;

    uses GuiceTelemetryRegistration;
    provides com.guicedee.client.services.IGuiceDiscovery
            with com.guicedee.test.TelemetryProcessConfigurationTest.ProcessDiscovery;
}
