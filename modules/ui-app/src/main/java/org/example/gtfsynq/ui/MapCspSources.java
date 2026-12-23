package org.example.gtfsynq.ui;

import com.vaadin.flow.server.ServiceInitEvent;
import com.vaadin.flow.server.communication.IndexHtmlResponse;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.net.URI;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/// Allows the map's tile origins in Vaadin's strict Content Security Policy.
///
/// The strict policy Vaadin sends holds {@code img-src 'self' data:} and
/// {@code connect-src 'self' data:}, which would leave the live map blank: MapLibre fetches the
/// OpenFreeMap style, vector tiles, glyphs and sprite metadata (connect-src) and paints the
/// sprite image and the OpenStreetMap raster fallback tiles as images (img-src). The optional
/// transport overlay is raster too, so its origin joins img-src when one is configured. The
/// policy object is null when the mode is off or another filter sends the policy, and the
/// listener then changes nothing.
@ApplicationScoped
public class MapCspSources {

    private static final System.Logger LOGGER = System.getLogger(MapCspSources.class.getName());

    private static final String OPENFREEMAP_ORIGIN = "https://tiles.openfreemap.org";

    private static final String OPENSTREETMAP_ORIGIN = "https://tile.openstreetmap.org";

    // Optional is the MicroProfile Config way to read a property that may be absent: an empty
    // value in application.yaml counts as absent for a plain String injection.
    @SuppressWarnings("OptionalUsedAsFieldOrParameterType")
    @ConfigProperty(name = "gtfsynq.ui.map.transport-overlay-url")
    Optional<String> transportOverlayUrl;

    void onServiceInit(@Observes ServiceInitEvent event) {
        event.addIndexHtmlRequestListener(this::allowMapOrigins);
    }

    private void allowMapOrigins(IndexHtmlResponse response) {
        var policy = response.getContentSecurityPolicy();
        if (policy == null) {
            return;
        }
        policy.addSources("connect-src", OPENFREEMAP_ORIGIN);
        policy.addSources("img-src", OPENFREEMAP_ORIGIN, OPENSTREETMAP_ORIGIN);
        transportOverlayUrl.flatMap(MapCspSources::originOf).ifPresent(origin -> policy.addSources("img-src", origin));
    }

    /// The origin of a tile URL template, so any configured overlay provider is allowed without
    /// naming it here. A template that does not parse adds nothing rather than breaking the
    /// bootstrap page of every view.
    private static Optional<String> originOf(String tilesUrl) {
        try {
            var uri = URI.create(tilesUrl);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return Optional.empty();
            }
            var port = uri.getPort() >= 0 ? ":" + uri.getPort() : "";
            return Optional.of(uri.getScheme() + "://" + uri.getHost() + port);
        } catch (IllegalArgumentException e) {
            LOGGER.log(System.Logger.Level.WARNING, "Ignoring unparseable transport overlay URL: " + tilesUrl, e);
            return Optional.empty();
        }
    }
}
