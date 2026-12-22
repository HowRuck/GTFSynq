package org.example.gtfsynq.ui;

import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.annotation.WebListener;
import org.eclipse.microprofile.config.ConfigProvider;

/// Sets Vaadin's Content Security Policy mode before the Vaadin servlet initializes.
///
/// Vaadin reads its {@code contentSecurityPolicy} parameter from the {@code vaadin.} system
/// property prefix, and the Quarkus extension does not bridge the application configuration
/// into it: the same setting in application.yaml produces no policy header, while
/// {@code -Dvaadin.contentSecurityPolicy=strict} does. A servlet context listener runs before
/// every load-on-startup servlet, which is when Vaadin reads the parameter, so this listener
/// sets the system property from the application configuration in time. A system property
/// passed on the command line always wins over the configuration.
@WebListener
public class CspModeListener implements ServletContextListener {

    private static final String VAADIN_CSP_PROPERTY = "vaadin.contentSecurityPolicy";

    private static final String CONFIG_KEY = "gtfsynq.ui.content-security-policy";

    private static final String DEFAULT_MODE = "strict";

    @Override
    public void contextInitialized(ServletContextEvent event) {
        if (System.getProperty(VAADIN_CSP_PROPERTY) != null) {
            return;
        }
        var mode = ConfigProvider.getConfig()
                .getOptionalValue(CONFIG_KEY, String.class)
                .orElse(DEFAULT_MODE);
        System.setProperty(VAADIN_CSP_PROPERTY, mode);
    }
}
