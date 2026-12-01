/*
 * Applies the Aura theme to Chart.js charts.
 *
 * Chart.js draws on a canvas and cannot inherit CSS custom properties, so the
 * text, grid, tick and font defaults are resolved from the theme tokens before a
 * chart is built and refreshed when the browser switches between light and
 * dark. Tokens are resolved through a hidden element because their values may
 * be light-dark() or color-mix() expressions, which a canvas cannot parse.
 *
 * Series colours work the same way: the server writes a series as an Aura token
 * reference (var(--aura-blue-text) and so on) instead of a fixed hex value, and
 * the plugin below replaces that reference with the colour the active theme
 * paints. One palette therefore lives in aura-theme.css and both colour schemes
 * follow it.
 *
 * Chart.js arrives as a global from the vaadin-chartjs-wrapper, not as an npm
 * import, so only the members used here are typed.
 */

interface ChartInstance {
  update(mode?: string): void;
}

interface AxisTicks {
  autoSkip: boolean;
  maxTicksLimit: number;
  maxRotation?: number;
  minRotation?: number;
  callback?: (value: string | number) => string;
  [key: string]: unknown;
}

interface AxisGrid {
  color: string;
  [key: string]: unknown;
}

interface AxisBorder {
  color: string;
  [key: string]: unknown;
}

interface ChartScale {
  ticks: AxisTicks;
  grid?: AxisGrid;
  border?: AxisBorder;
  [key: string]: unknown;
}

interface LegendLabels {
  usePointStyle: boolean;
  pointStyle: string;
  boxWidth: number;
  boxHeight: number;
  padding: number;
  color: string;
  font: { family: string; size: number };
}

interface ChartLegend {
  position: string;
  align: string;
  labels: LegendLabels;
}

interface TooltipContext {
  dataset: { label?: string };
  parsed: { y: number };
}

interface TooltipCallbacks {
  label: (context: TooltipContext) => string;
}

interface ChartTooltip {
  mode: string;
  intersect: boolean;
  backgroundColor: string;
  titleColor: string;
  bodyColor: string;
  borderColor: string;
  borderWidth: number;
  cornerRadius: number;
  padding: number;
  displayColors: boolean;
  boxWidth: number;
  boxHeight: number;
  callbacks: TooltipCallbacks;
}

interface ChartDefaults {
  color: string;
  borderColor: string;
  font: { family: string; size: number };
  layout: { padding: { top: number; right: number; bottom: number; left: number } };
  scales: { category: ChartScale; linear: ChartScale };
  plugins: { legend: ChartLegend; tooltip: ChartTooltip };
  elements: {
    line: { tension: number; borderWidth: number; pointRadius: number; pointHoverRadius: number };
  };
}

interface ChartDataset {
  borderColor?: unknown;
  backgroundColor?: unknown;
  pointBackgroundColor?: unknown;
  pointBorderColor?: unknown;
  [key: string]: unknown;
}

interface ChartData {
  datasets: ChartDataset[];
}

interface ChartLike extends ChartInstance {
  data: ChartData;
}

interface ChartPlugin {
  id: string;
  beforeUpdate: (chart: ChartLike) => void;
}

interface ChartConstructor {
  defaults: ChartDefaults;
  register(plugin: ChartPlugin): void;
  getChart(canvas: HTMLCanvasElement): ChartInstance | undefined;
}

interface ChartThemeWindow extends Window {
  Chart?: ChartConstructor;
  gtfsynqChartTheme?: { apply: () => void };
}

const chartWindow = window as ChartThemeWindow;

// Aura tokens only: the console runs Aura, which defines the --vaadin-* base tokens and no
// --lumo-* ones.
const TEXT_TOKENS = ['--vaadin-text-color-secondary'] as const;

const BORDER_TOKENS = ['--vaadin-border-color-secondary'] as const;

// Series colours are written by the server as token references, such as var(--aura-blue-text).
const TOKEN_REFERENCE = /^var\(\s*(--[a-z0-9-]+)\s*\)$/i;

const SERIES_COLOR_KEYS = [
  'borderColor',
  'backgroundColor',
  'pointBackgroundColor',
  'pointBorderColor',
] as const;

type SeriesColorKey = (typeof SERIES_COLOR_KEYS)[number];

// Opacity of the area filled under a single-series line.
const FILL_ALPHA = 0.12;

// The Kanso accent, used only if a token is missing from the theme.
const SERIES_FALLBACK = '#4d699b';

/**
 * Reads a CSS colour through a canvas pixel, so a token that resolves to oklch() or color-mix() —
 * which is how Aura expresses every palette colour — becomes the sRGB value Chart.js parses. The
 * painted alpha is folded in, which keeps Aura's semi-transparent tokens semi-transparent.
 */
function toRgba(color: string, alpha: number): string {
  const canvas = document.createElement('canvas');
  canvas.width = 1;
  canvas.height = 1;
  const context = canvas.getContext('2d', { willReadFrequently: true });
  if (!context) {
    return color;
  }
  context.clearRect(0, 0, 1, 1);
  context.fillStyle = color;
  context.fillRect(0, 0, 1, 1);
  const [red, green, blue, painted] = context.getImageData(0, 0, 1, 1).data;
  return `rgba(${red}, ${green}, ${blue}, ${(alpha * painted) / 255})`;
}

/** Resolves the first of `names` that the theme defines to an sRGB colour, or returns the fallback. */
function resolveColor(names: readonly string[], fallback: string, alpha = 1): string {
  const root = getComputedStyle(document.documentElement);
  for (const name of names) {
    if (!root.getPropertyValue(name).trim()) {
      continue;
    }
    const probe = document.createElement('span');
    probe.style.display = 'none';
    probe.style.color = `var(${name})`;
    document.body.appendChild(probe);
    const resolved = getComputedStyle(probe).color;
    probe.remove();
    if (resolved) {
      return toRgba(resolved, alpha);
    }
  }
  return fallback;
}

/**
 * The token each dataset was written with. Keeping it lets a colour-scheme change resolve the
 * colour again from the token instead of from the colour painted for the previous scheme.
 */
const datasetTokens = new WeakMap<ChartDataset, Partial<Record<SeriesColorKey, string>>>();

function resolveDatasetColors(dataset: ChartDataset): void {
  let tokens = datasetTokens.get(dataset);
  if (!tokens) {
    tokens = {};
    for (const key of SERIES_COLOR_KEYS) {
      const value = dataset[key];
      const token = typeof value === 'string' ? TOKEN_REFERENCE.exec(value.trim())?.[1] : undefined;
      if (token) {
        tokens[key] = token;
      }
    }
    datasetTokens.set(dataset, tokens);
  }
  for (const key of SERIES_COLOR_KEYS) {
    const token = tokens[key];
    if (!token) {
      continue;
    }
    dataset[key] = resolveColor([token], SERIES_FALLBACK, key === 'backgroundColor' ? FILL_ALPHA : 1);
  }
}

// Chart.js reads dataset colours as it draws, which is after this hook, so the references are
// replaced before the first draw and again on every update, including the one after a
// colour-scheme change.
const auraSeriesColors: ChartPlugin = {
  id: 'gtfsynqAuraSeriesColors',
  beforeUpdate(chart: ChartLike): void {
    for (const dataset of chart.data.datasets) {
      resolveDatasetColors(dataset);
    }
  },
};

let seriesColorsRegistered = false;

function registerSeriesColors(chart: ChartConstructor): void {
  if (seriesColorsRegistered) {
    return;
  }
  chart.register(auraSeriesColors);
  seriesColorsRegistered = true;
}

function apply(): void {
  const chart = chartWindow.Chart;
  if (!chart) {
    return;
  }
  registerSeriesColors(chart);

  const defaults = chart.defaults;
  const text = resolveColor(TEXT_TOKENS, '#666666');
  const background = resolveColor(['--vaadin-background-color'], '#ffffff');
  const border = resolveColor(BORDER_TOKENS, 'rgba(0, 0, 0, 0.1)');

  defaults.color = text;
  defaults.borderColor = border;
  defaults.font.family = getComputedStyle(document.body).fontFamily;
  defaults.font.size = 11;
  defaults.layout.padding = { top: 4, right: 8, bottom: 0, left: 4 };

  defaults.scales.category.ticks.autoSkip = true;
  defaults.scales.category.ticks.maxRotation = 0;
  defaults.scales.category.ticks.minRotation = 0;
  defaults.scales.category.ticks.maxTicksLimit = 6;
  defaults.scales.category.grid = { ...defaults.scales.category.grid, color: border };
  defaults.scales.category.border = { ...defaults.scales.category.border, color: border };

  defaults.scales.linear.ticks.autoSkip = true;
  defaults.scales.linear.ticks.maxTicksLimit = 5;
  defaults.scales.linear.ticks.callback = (value) => formatTick(Number(value));
  defaults.scales.linear.grid = { ...defaults.scales.linear.grid, color: border };
  defaults.scales.linear.border = { ...defaults.scales.linear.border, color: border };

  defaults.plugins.legend.position = 'top';
  defaults.plugins.legend.align = 'end';
  defaults.plugins.legend.labels.usePointStyle = true;
  defaults.plugins.legend.labels.pointStyle = 'circle';
  defaults.plugins.legend.labels.boxWidth = 6;
  defaults.plugins.legend.labels.boxHeight = 6;
  defaults.plugins.legend.labels.padding = 14;
  defaults.plugins.legend.labels.color = text;
  defaults.plugins.legend.labels.font = { ...defaults.font, size: 11 };

  // Inverting the text and page backgrounds gives a dark tooltip in light mode and a light one in
  // dark mode, which keeps it readable without a second set of theme tokens.
  defaults.plugins.tooltip.mode = 'index';
  defaults.plugins.tooltip.intersect = false;
  defaults.plugins.tooltip.backgroundColor = text;
  defaults.plugins.tooltip.titleColor = background;
  defaults.plugins.tooltip.bodyColor = background;
  defaults.plugins.tooltip.borderColor = border;
  defaults.plugins.tooltip.borderWidth = 1;
  defaults.plugins.tooltip.cornerRadius = 8;
  defaults.plugins.tooltip.padding = 10;
  defaults.plugins.tooltip.displayColors = true;
  defaults.plugins.tooltip.boxWidth = 8;
  defaults.plugins.tooltip.boxHeight = 8;
  defaults.plugins.tooltip.callbacks.label = (context) => {
    const label = context.dataset.label ? `${context.dataset.label}: ` : '';
    return `${label}${formatTick(context.parsed.y)}`;
  };

  defaults.elements.line.tension = 0.3;
  defaults.elements.line.borderWidth = 2;
  defaults.elements.line.pointRadius = 0;
  defaults.elements.line.pointHoverRadius = 4;
}

/**
 * Formats an axis tick compactly without flattening the small rate values: 380000000 becomes
 * 380M, while 0.06 and 4.55 keep the precision a rate chart needs.
 */
function formatTick(value: number): string {
  const magnitude = Math.abs(value);
  if (magnitude === 0) {
    return '0';
  }
  if (magnitude >= 1_000_000_000) {
    return `${trim((value / 1_000_000_000).toFixed(1))}B`;
  }
  if (magnitude >= 1_000_000) {
    return `${trim((value / 1_000_000).toFixed(1))}M`;
  }
  if (magnitude >= 1_000) {
    return `${trim((value / 1_000).toFixed(1))}k`;
  }
  if (magnitude >= 10) {
    return value.toFixed(0);
  }
  if (magnitude >= 0.01) {
    return trim(value.toFixed(2));
  }
  return trim(value.toPrecision(2));
}

function trim(value: string): string {
  return value.includes('.') ? value.replace(/0+$/, '').replace(/\.$/, '') : value;
}

function watchColorScheme(): void {
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
    apply();
    const chart = chartWindow.Chart;
    if (!chart) {
      return;
    }
    document.querySelectorAll('canvas').forEach((canvas) => {
      // 'none' skips re-resolving the per-element options, which keeps the old scheme's line
      // colours; a plain update re-reads them from the tokens.
      chart.getChart(canvas)?.update();
    });
  });
}

watchColorScheme();

chartWindow.gtfsynqChartTheme = { apply };

export {};
