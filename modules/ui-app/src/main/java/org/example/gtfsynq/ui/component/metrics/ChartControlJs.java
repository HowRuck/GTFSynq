package org.example.gtfsynq.ui.component.metrics;

import com.vaadin.flow.js.JsDefinition;
import com.vaadin.flow.js.JsDefinitionImport;
import com.vaadin.flow.js.JsModuleInvokers;

/// Builds and destroys the Chart.js chart, declared in {@code metrics/chart-control.ts}.
/// The vaadin-chartjs-wrapper formats these calls as JavaScript strings with the
/// payload embedded, which the strict Content Security Policy refuses, so
/// {@link MetricsChart} overrides the wrapper's methods and calls these exports
/// instead. A method without {@code @JsExpression} calls the module export of
/// the same name.
@JsDefinition
@JsDefinitionImport(from = "./metrics/chart-control.ts")
public interface ChartControlJs extends JsModuleInvokers {

    void buildChart(String parentId, String canvasId, String payloadJson);

    void tryDestroyChart(String canvasId);
}
