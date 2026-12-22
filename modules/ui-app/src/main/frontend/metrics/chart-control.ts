/*
 * Builds and destroys the Chart.js chart inside the vaadin-chartjs-wrapper's
 * chart div.
 *
 * The wrapper formats these two calls as JavaScript strings with the payload
 * embedded, which a strict Content Security Policy refuses to compile. The
 * server therefore overrides the wrapper's showChart and tryDestroyChart and
 * calls these exports through the ChartControlJs definition instead; the chart
 * itself is still built by the wrapper's own chartControlFunc.js, loaded as a
 * module next to this one. Building applies the Aura chart theme first, the
 * way the server used to with a separate call.
 *
 * The payload arrives as a JSON string because a definition parameter is sent
 * as a value, not embedded into JavaScript source.
 */

interface ChartThemeWindow extends Window {
  gtfsynqChartTheme?: { apply: () => void };
}

interface ChartjsWrapper {
  buildChart: (parentId: string, canvasId: string, payload: unknown) => void;
  tryDestroyChart: (canvasId: string) => void;
}

interface ChartjsWrapperWindow extends Window {
  xVaadinChartjsWrapper?: ChartjsWrapper;
}

const chartWindow = window as ChartThemeWindow & ChartjsWrapperWindow;

/// The wrapper's global, or a clear error when its chartControlFunc.js module did not load —
/// the same failure the wrapper's own string call would hit, but named.
function wrapper(): ChartjsWrapper {
  const instance = chartWindow.xVaadinChartjsWrapper;
  if (!instance) {
    throw new Error('chartControlFunc.js of the vaadin-chartjs-wrapper is not loaded');
  }
  return instance;
}

export function buildChart(parentId: string, canvasId: string, payloadJson: string): void {
  chartWindow.gtfsynqChartTheme?.apply();
  wrapper().buildChart(parentId, canvasId, JSON.parse(payloadJson));
}

export function tryDestroyChart(canvasId: string): void {
  wrapper().tryDestroyChart(canvasId);
}
