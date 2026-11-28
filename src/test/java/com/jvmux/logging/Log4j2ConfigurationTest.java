package com.jvmux.logging;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Log4j 2 Configuration Tests")
class Log4j2ConfigurationTest {

    @Test
    @DisplayName("Should successfully initialize Log4j 2 and retrieve configured loggers and appenders")
    void shouldInitializeLog4j2Configuration() {
        Logger logger = LogManager.getLogger("com.jvmux.TestLogger");
        assertNotNull(logger);

        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        assertNotNull(context);

        Configuration configuration = context.getConfiguration();
        assertNotNull(configuration);

        // Verify configured appenders exist
        assertTrue(configuration.getAppenders().containsKey("Console"), "Expected Console appender to be configured");
        assertTrue(configuration.getAppenders().containsKey("RollingFile"), "Expected RollingFile appender to be configured");
        assertTrue(configuration.getAppenders().containsKey("OpenTelemetryAppender"), "Expected OpenTelemetryAppender to be configured");

        // Verify root and com.jvmux logger levels
        assertNotNull(configuration.getLoggerConfig("com.jvmux"));
        assertEquals(Level.INFO, configuration.getLoggerConfig("com.jvmux").getLevel());

        // Emit log messages to verify formatting without exceptions
        logger.info("Log4j 2 configured successfully for JVMux");
        logger.debug("Debug log message test");
    }
}
