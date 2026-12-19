package org.example.gtfsynq.ui;

import com.vaadin.flow.component.dependency.StyleSheet;
import com.vaadin.flow.component.page.AppShellConfigurator;
import com.vaadin.flow.component.page.ColorScheme;
import com.vaadin.flow.component.page.Meta;
import com.vaadin.flow.component.page.Push;
import com.vaadin.flow.server.PWA;
import com.vaadin.flow.shared.ui.Transport;
import com.vaadin.flow.theme.aura.Aura;

/// Host page for the console.
///
/// Server push delivers the live view's streamed marker updates. It streams over Server-Sent
/// Events instead of a WebSocket so it survives proxies and firewalls that block WebSocket
/// connections; the transport is experimental and needs the {@code ssePushTransport} feature flag,
/// enabled in {@code vaadin-featureflags.properties}. Aura is loaded explicitly because Vaadin 25 applies no theme
/// without an annotation. The color scheme follows the operating system so Aura's light-dark()
/// tokens and the console's dark palette are both live; see {@code aura-theme.css}.
///
/// {@link PWA} makes the console installable: Vaadin serves the web application manifest at
/// {@code /manifest.webmanifest} and generates the icon set, the Splash screens and the page-header
/// icon links from {@code icons/icon.png} in the static web resources. Every manifest value is an
/// annotation constant, so unlike the rest of the UI these strings cannot be translated; the name
/// and description are the product name and the one-line description the site already uses. The
/// theme and background colors repeat the mark's own Kanso blue rather than an Aura token, because a
/// manifest is read by the browser before any stylesheet loads and has no access to CSS custom
/// properties; the same blue is the background of the iOS Splash images Vaadin generates from the
/// icon's top-left pixel. The annotation also enables the generated service worker, which caches the
/// shell so an installed console still opens (onto Vaadin's offline page) when the API is
/// unreachable.
@StyleSheet(Aura.STYLESHEET)
@StyleSheet("styles.css")
@Meta(name = "color-scheme", content = "dark light")
@ColorScheme(ColorScheme.Value.SYSTEM)
@Push(transport = Transport.SERVER_SENT_EVENTS)
@PWA(
        name = "GTFSynq",
        shortName = "GTFSynq",
        description = "Public transit data, checked, stored and shown in a web console",
        themeColor = "#4d699b",
        backgroundColor = "#4d699b")
public class AppShell implements AppShellConfigurator {}
