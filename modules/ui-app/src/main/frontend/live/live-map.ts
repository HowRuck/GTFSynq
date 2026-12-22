import { Map as MapLibreMap, Popup } from 'maplibre-gl';
import type { GeoJSONSource, PointLike } from 'maplibre-gl';
import { BasemapElement, parseJsonPayload, type FitOptions } from './basemap-element';
import { installModeIcons, modeForRouteType, modeIconName } from './map-mode-icons';
import { pointCoordinates, popupOffset, themeColor } from './map-basemap';

/**
 * One trip position as a compact tuple:
 * [lat, lon, label, detail, delaySeconds, reachedMinutesAgo, tripUpdateId, routeType].
 *
 * <p>The id is a string because a 64-bit id can exceed JavaScript's safe integer range.
 *
 * <p>The tuple form replaces a keyed object because the marker array is pushed to the browser on
 * every poll; repeating the keys per marker costs more than the values themselves at scale.
 */
type LiveMapMarker = [number, number, string, string, number | null, number | null, string, number | null];

interface MarkerProperties {
  label: string;
  detail: string;
  delayClass: 'early' | 'on-time' | 'late' | 'severe' | 'unknown';
  reachedMinutesAgo: number | null;
  tripUpdateId: string;
  modeIcon: string;
}

interface MarkerFeature {
  type: 'Feature';
  geometry: { type: 'Point'; coordinates: [number, number] };
  properties: MarkerProperties;
}

interface MarkerFeatureCollection {
  type: 'FeatureCollection';
  features: MarkerFeature[];
}

const SOURCE_ID = 'live-trips';
const CLUSTER_LAYER = 'live-trips-clusters';
const CLUSTER_COUNT_LAYER = 'live-trips-cluster-count';
const POINT_LAYER = 'live-trips-points';
const MODE_LAYER = 'live-trips-modes';

/** Optional raster overlay blended over the vector basemap (e.g. Thunderforest Transport). */
const TRANSPORT_SOURCE = 'transport-overlay';
const TRANSPORT_LAYER = 'transport-overlay';
const TRANSPORT_ATTRIBUTION = '© OpenStreetMap contributors, Thunderforest';

/**
 * Map-space tuning, in CSS-free map units: pixels below the cluster radius are merged. Clustering
 * stays on until street zoom: many trips share the same latest stop, and unclustering too early
 * would stack their markers on one pixel even though the cluster counted them separately.
 */
const CLUSTER_MAX_ZOOM = 16;
const CLUSTER_RADIUS = 48;

/**
 * Marker colours resolved from the Aura tokens, so the map reads exactly like the table's delay
 * cells and the trip timeline: the same delay gets the same colour on every surface, in both
 * light and dark mode. MapLibre parses its style colours itself and cannot read Aura's
 * `oklch()` / `light-dark()` values, so the tokens are resolved through a probe element when the
 * layers are (re)installed — a theme switch reloads the style and reinstalls the layers.
 */
interface MarkerPalette {
  early: string;
  onTime: string;
  late: string;
  severe: string;
  unknown: string;
  cluster: string;
  clusterText: string;
  halo: string;
}

function markerPalette(): MarkerPalette {
  return {
    early: themeColor(['--aura-blue-text'], '#4d699b'),
    onTime: themeColor(['--aura-green-text'], '#6f894e'),
    late: themeColor(['--aura-orange-text'], '#cc6d00'),
    severe: themeColor(['--aura-red-text'], '#c84053'),
    unknown: themeColor(['--vaadin-text-color-secondary'], '#6d6d69'),
    cluster: themeColor(['--aura-accent-color'], '#4d699b'),
    clusterText: themeColor(['--aura-accent-contrast-color'], '#ffffff'),
    halo: themeColor(['--vaadin-background-color'], 'rgba(255, 255, 255, 0.9)'),
  };
}

/** Longest popup label shown before it is elided; matches the table's id limit. */
const MAX_POPUP_LABEL_LENGTH = 32;

function isLiveMapMarker(value: unknown): value is LiveMapMarker {
  if (!Array.isArray(value) || value.length !== 8) {
    return false;
  }
  const [lat, lon, label, detail, delay, reachedMinutesAgo, tripUpdateId, routeType] = value;
  return (
    typeof lat === 'number' &&
    typeof lon === 'number' &&
    typeof label === 'string' &&
    typeof detail === 'string' &&
    (delay === null || typeof delay === 'number') &&
    (reachedMinutesAgo === null || typeof reachedMinutesAgo === 'number') &&
    typeof tripUpdateId === 'string' &&
    (routeType === null || typeof routeType === 'number')
  );
}

function elideLabel(value: string): string {
  return value.length <= MAX_POPUP_LABEL_LENGTH
    ? value
    : `${value.slice(0, MAX_POPUP_LABEL_LENGTH - 1)}…`;
}

function delayClass(delay: number | null): MarkerProperties['delayClass'] {
  if (delay === null) {
    return 'unknown';
  }
  // The same thresholds as Columns.delayPart() in the grid, so one delay value colours the map
  // marker and the table cell the same way.
  if (delay >= 300) {
    return 'severe';
  }
  if (delay >= 60) {
    return 'late';
  }
  if (delay <= -60) {
    return 'early';
  }
  return 'on-time';
}

/**
 * Decompresses a gzip + base64 payload pushed by Flow. The server compresses the marker JSON
 * when it exceeds ~1 KB, cutting the SSE wire size by ~60-75%. Compressed payloads are
 * detectable by the base64 prefix 'H4sI' (the encoding of the gzip magic bytes 0x1f 0x8b);
 * anything else is raw JSON and is returned as-is.
 *
 * Uses the browser's native DecompressionStream — no external dependency. The decompression
 * is async, so callers must handle ordering (a newer payload may arrive before an older one
 * finishes decompressing).
 */
async function decompressPayload(payload: string): Promise<string> {
  if (!payload.startsWith('H4sI')) {
    return payload;
  }
  const binary = atob(payload);
  const bytes = Uint8Array.from(binary, c => c.charCodeAt(0));
  const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
  return await new Response(stream).text();
}

/**
 * Parses the pushed marker array and builds the GeoJSON features in a single pass over the parsed
 * entries. At tens of thousands of trips a separate guard pass plus a feature-build pass would
 * double the main-thread work per poll, so the guard, the finite-coordinate check and the feature
 * build all happen in this one loop. Entries that fail any of them are skipped.
 */
function parseMarkerFeatures(json: string): MarkerFeature[] {
  const parsed = parseJsonPayload(json, 'live-map');
  if (!Array.isArray(parsed)) {
    return [];
  }

  const features: MarkerFeature[] = [];
  for (const entry of parsed) {
    if (!isLiveMapMarker(entry)) {
      continue;
    }
    const [lat, lon, label, detail, delay, reachedMinutesAgo, tripUpdateId, routeType] = entry;
    // MapLibre cannot render non-finite coordinates; skip them here instead of in a second pass.
    if (!Number.isFinite(lat) || !Number.isFinite(lon)) {
      continue;
    }
    features.push({
      type: 'Feature',
      geometry: { type: 'Point', coordinates: [lon, lat] },
      properties: {
        label,
        detail,
        delayClass: delayClass(delay),
        reachedMinutesAgo,
        tripUpdateId,
        modeIcon: modeIconName(modeForRouteType(routeType)),
      },
    });
  }
  return features;
}

/**
 * MapLibre wrapper for the live updates view.
 *
 * <p>Flow sets the {@code markers} property with a compact JSON array — one
 * {@code [lat, lon, label, detail, delay]} tuple per trip — on every poll. The array form keeps the
 * pushed payload small for a feed with tens of thousands of live trips, and Flow skips the push when
 * the snapshot did not change. The trips are held in a clustered GeoJSON source rather than as DOM
 * markers, so a city full of trips stays one readable cluster instead of overlapping pins; the map
 * itself is created once and a poll only replaces the source data.
 */
class LiveMap extends BasemapElement {
  private markerFeatures: MarkerFeature[] = [];
  private followMarkers = true;
  private markersAt = Date.now();
  private reachedJustNowText = 'Reached just now';
  private reachedMinutesFormat = 'Reached {0} min ago';
  private openTripLabel = 'Open trip';
  private transportUrl?: string;
  private transportOpacity = 0.55;
  /** Sequence number for marker updates; a decompressing payload that is superseded is dropped. */
  private markerUpdateSeq = 0;

  protected subjectPositions(): [number, number][] {
    return this.markerFeatures.map((feature): [number, number] => {
      const [lon, lat] = feature.geometry.coordinates;
      return [lat, lon];
    });
  }

  protected fitOptions(): FitOptions {
    return { singleSubjectZoom: 12, padding: 48, maxZoom: 12 };
  }

  protected shouldFollowSubject(): boolean {
    return this.followMarkers;
  }

  protected onMapCreated(map: MapLibreMap): void {
    // Stop following the markers once the user pans or zooms; a poll must not yank the view back.
    map.on('dragstart', () => {
      this.followMarkers = false;
    });

    map.on('zoomstart', (event) => {
      if ((event as { originalEvent?: Event }).originalEvent) {
        this.followMarkers = false;
      }
    });

    map.on('click', (event) => this.onMapClick(map, event.point));
    this.registerHoverCursor(map);
  }

  protected onStyleLoaded(): void {
    this.updateSource();
  }

  /**
   * Replaces the markers; assigned by Flow as a JSON string, optionally gzip + base64 encoded.
   * Compressed payloads (detected by the 'H4sI' base64 prefix) are decompressed async via
   * DecompressionStream; raw JSON is parsed synchronously. A sequence number ensures a slow
   * decompression cannot overwrite a newer snapshot that arrived while it was in flight.
   */
  set markers(payload: string) {
    const seq = ++this.markerUpdateSeq;
    if (payload.startsWith('H4sI')) {
      decompressPayload(payload)
        .then(json => this.applyMarkers(json, seq))
        .catch(error => console.warn('[live-map] failed to decompress marker payload', error));
    } else {
      this.applyMarkers(payload, seq);
    }
  }

  private applyMarkers(json: string, seq: number): void {
    if (seq !== this.markerUpdateSeq) {
      return; // Superseded by a newer payload while decompressing.
    }
    this.markerFeatures = parseMarkerFeatures(json);
    // The popup ages the "reached N min ago" text from the moment this snapshot arrived.
    this.markersAt = Date.now();
    this.updateSource();
  }

  /** Localized text for a stop reached less than a minute ago. */
  set reachedJustNow(value: string) {
    this.reachedJustNowText = value || 'Reached just now';
  }

  /** Localized text with a {0} placeholder for the elapsed minutes. */
  set reachedMinutes(value: string) {
    this.reachedMinutesFormat = value || 'Reached {0} min ago';
  }

  /** Localized action label that opens the trip's detail pane. */
  set openTripText(value: string) {
    this.openTripLabel = value || 'Open trip';
  }

  /** Optional raster tile URL; an empty value removes the overlay. */
  set transportOverlayUrl(url: string) {
    this.transportUrl = url || undefined;
    this.syncTransportOverlay();
  }

  /** Opacity of the transport overlay, clamped to 0..1. */
  set transportOverlayOpacity(value: number) {
    this.transportOpacity = Number.isFinite(value) ? Math.min(1, Math.max(0, value)) : 0.55;
    const map = this.map;
    if (map?.getLayer(TRANSPORT_LAYER)) {
      map.setPaintProperty(TRANSPORT_LAYER, 'raster-opacity', this.transportOpacity);
    }
  }

  private updateSource(): void {
    const map = this.map;
    // Our own flag, not map.isStyleLoaded(): during the style.load event the map can still report
    // an unloaded style, which would skip installing the sources for good on a first render.
    if (!map || !this.styleLoaded) {
      return;
    }
    this.syncTransportOverlay();
    this.installLayers();

    (map.getSource(SOURCE_ID) as GeoJSONSource | undefined)?.setData(this.featureCollection());
    this.requestFit();
  }

  private installLayers(): void {
    const map = this.map;
    if (!map) {
      return;
    }
    // Resolved here, on every style load, so a light/dark switch repaints the markers in the
    // new scheme's colours.
    const palette = markerPalette();
    this.ensureMarkerSource(map);
    this.installClusterLayers(map, palette);
    this.installPointLayer(map, palette);
    // The glyphs sit inside the delay-coloured points, so they go on top of them.
    installModeIcons(map);
    this.installModeLayer(map);
  }

  private ensureMarkerSource(map: MapLibreMap): void {
    if (map.getSource(SOURCE_ID)) {
      return;
    }
    map.addSource(SOURCE_ID, {
      type: 'geojson',
      data: this.featureCollection(),
      cluster: true,
      clusterMaxZoom: CLUSTER_MAX_ZOOM,
      clusterRadius: CLUSTER_RADIUS,
    });
  }

  private installClusterLayers(map: MapLibreMap, palette: MarkerPalette): void {
    if (!map.getLayer(CLUSTER_LAYER)) {
      map.addLayer({
        id: CLUSTER_LAYER,
        type: 'circle',
        source: SOURCE_ID,
        filter: ['has', 'point_count'],
        paint: {
          'circle-color': palette.cluster,
          'circle-radius': ['step', ['get', 'point_count'], 14, 10, 18, 50, 24],
          'circle-stroke-width': 2,
          'circle-stroke-color': palette.halo,
          'circle-opacity': 0.92,
        },
      });
    }
    if (!map.getLayer(CLUSTER_COUNT_LAYER)) {
      map.addLayer({
        id: CLUSTER_COUNT_LAYER,
        type: 'symbol',
        source: SOURCE_ID,
        filter: ['has', 'point_count'],
        layout: {
          'text-field': ['get', 'point_count_abbreviated'],
          // Supplied by the OpenFreeMap glyph server the style already points at.
          'text-font': ['Noto Sans Bold'],
          'text-size': 12,
        },
        paint: { 'text-color': palette.clusterText },
      });
    }
  }

  private installPointLayer(map: MapLibreMap, palette: MarkerPalette): void {
    if (map.getLayer(POINT_LAYER)) {
      return;
    }
    map.addLayer({
      id: POINT_LAYER,
      type: 'circle',
      source: SOURCE_ID,
      filter: ['!', ['has', 'point_count']],
      paint: {
        'circle-color': [
          'match',
          ['get', 'delayClass'],
          'early',
          palette.early,
          'on-time',
          palette.onTime,
          'late',
          palette.late,
          'severe',
          palette.severe,
          palette.unknown,
        ],
        // Big enough to hold the mode glyph while still reading as a point, not a cluster.
        'circle-radius': 9,
        'circle-stroke-width': 2,
        'circle-stroke-color': palette.halo,
      },
    });
  }

  /**
   * Draws the transit mode as a white glyph inside each delay-coloured point. The layer carries no
   * text and ignores placement, so a glyph never disappears behind a neighbouring label.
   */
  private installModeLayer(map: MapLibreMap): void {
    if (map.getLayer(MODE_LAYER)) {
      return;
    }
    map.addLayer({
      id: MODE_LAYER,
      type: 'symbol',
      source: SOURCE_ID,
      filter: ['!', ['has', 'point_count']],
      layout: {
        'icon-image': ['get', 'modeIcon'],
        'icon-size': 0.5,
        'icon-allow-overlap': true,
        'icon-ignore-placement': true,
      },
    });
  }

  /**
   * Adds or removes the optional raster basemap overlay. It is inserted below the marker layers so
   * clusters and points stay readable on top of it.
   */
  private syncTransportOverlay(): void {
    const map = this.map;
    if (!map || !this.styleLoaded) {
      return;
    }
    const url = this.transportUrl;
    if (!url) {
      this.removeTransportOverlay(map);
      return;
    }

    this.addTransportOverlay(map, url);
  }

  private removeTransportOverlay(map: MapLibreMap): void {
    if (map.getLayer(TRANSPORT_LAYER)) {
      map.removeLayer(TRANSPORT_LAYER);
    }
    if (map.getSource(TRANSPORT_SOURCE)) {
      map.removeSource(TRANSPORT_SOURCE);
    }
  }

  private addTransportOverlay(map: MapLibreMap, url: string): void {
    if (!map.getSource(TRANSPORT_SOURCE)) {
      map.addSource(TRANSPORT_SOURCE, {
        type: 'raster',
        tiles: [url],
        tileSize: 256,
        maxzoom: 19,
        attribution: TRANSPORT_ATTRIBUTION,
      });
    }

    if (!map.getLayer(TRANSPORT_LAYER)) {
      const before = map.getLayer(CLUSTER_LAYER) ? CLUSTER_LAYER : undefined;
      map.addLayer(
        {
          id: TRANSPORT_LAYER,
          type: 'raster',
          source: TRANSPORT_SOURCE,
          paint: { 'raster-opacity': this.transportOpacity },
        },
        before,
      );
      return;
    }
    map.setPaintProperty(TRANSPORT_LAYER, 'raster-opacity', this.transportOpacity);
  }

  private featureCollection(): MarkerFeatureCollection {
    return {
      type: 'FeatureCollection',
      features: this.markerFeatures,
    };
  }

  /** Expands clusters on click and shows the trip details of a single point. */
  private onMapClick(map: MapLibreMap, point: PointLike): void {
    if (this.expandCluster(map, point)) {
      return;
    }
    this.openPointPopup(map, point);
  }

  /** Expands a cluster when the click hit one; returns whether it did. */
  private expandCluster(map: MapLibreMap, point: PointLike): boolean {
    if (!map.getLayer(CLUSTER_LAYER)) {
      return false;
    }
    const cluster = map.queryRenderedFeatures(point, { layers: [CLUSTER_LAYER] })[0];
    if (!cluster) {
      return false;
    }
    const clusterId = Number(cluster.properties?.cluster_id);
    const coordinates = pointCoordinates(cluster.geometry);
    const source = map.getSource(SOURCE_ID) as GeoJSONSource | undefined;

    if (coordinates) {
      source
        ?.getClusterExpansionZoom(clusterId)
        .then((zoom) => map.easeTo({ center: coordinates, zoom }))
        .catch(() => undefined);
    }
    return true;
  }

  private openPointPopup(map: MapLibreMap, point: PointLike): void {
    if (!map.getLayer(POINT_LAYER)) {
      return;
    }
    const feature = map.queryRenderedFeatures(point, { layers: [POINT_LAYER] })[0];
    if (!feature) {
      return;
    }
    const coordinates = pointCoordinates(feature.geometry);
    if (!coordinates) {
      return;
    }
    const properties = feature.properties as MarkerProperties;
    new Popup({ offset: popupOffset(), closeButton: false })
      .setLngLat(coordinates)
      .setDOMContent(this.popupContent(properties))
      .addTo(map);
  }

  /** Turns the pointer into a hand over anything clickable. */
  private registerHoverCursor(map: MapLibreMap): void {
    for (const layer of [CLUSTER_LAYER, POINT_LAYER]) {
      map.on('mouseenter', layer, () => {
        map.getCanvas().style.cursor = 'pointer';
      });
      map.on('mouseleave', layer, () => {
        map.getCanvas().style.cursor = '';
      });
    }
  }

  private popupContent(properties: MarkerProperties): HTMLElement {
    const wrapper = document.createElement('div');
    wrapper.className = 'live-map-popup';
    wrapper.appendChild(this.popupTitle(properties.label));

    if (properties.detail) {
      wrapper.appendChild(this.popupDetail(properties.detail));
    }

    if (typeof properties.reachedMinutesAgo === 'number') {
      wrapper.appendChild(this.popupReached(properties.reachedMinutesAgo));
    }

    if (properties.tripUpdateId && properties.tripUpdateId !== '0') {
      wrapper.appendChild(this.popupOpenButton(properties.tripUpdateId));
    }

    return wrapper;
  }

  private popupTitle(label: string): HTMLElement {
    const title = document.createElement('strong');
    title.textContent = elideLabel(label);
    // The elided id stays readable in full on hover; the popup must not grow to fit it.
    title.title = label;
    return title;
  }

  private popupDetail(detail: string): HTMLElement {
    const element = document.createElement('div');
    element.textContent = detail;
    return element;
  }

  private popupReached(reachedMinutesAgo: number): HTMLElement {
    // The popup ages the "reached N min ago" text from the moment this snapshot arrived.
    const minutes = reachedMinutesAgo + Math.floor((Date.now() - this.markersAt) / 60_000);

    const reached = document.createElement('div');
    reached.className = 'live-map-popup-reached';
    reached.textContent =
      minutes <= 0
        ? this.reachedJustNowText
        : this.reachedMinutesFormat.replace('{0}', String(minutes));
    return reached;
  }

  private popupOpenButton(tripUpdateId: string): HTMLElement {
    const open = document.createElement('button');
    open.type = 'button';
    open.className = 'live-map-popup-open';
    open.textContent = this.openTripLabel;

    open.addEventListener('click', (event) => {
      event.preventDefault();
      event.stopPropagation();
      this.dispatchEvent(
        new CustomEvent('trip-open', {
          detail: tripUpdateId,
          bubbles: true,
          composed: true,
        }),
      );
    });
    return open;
  }
}

customElements.define('live-map', LiveMap);
