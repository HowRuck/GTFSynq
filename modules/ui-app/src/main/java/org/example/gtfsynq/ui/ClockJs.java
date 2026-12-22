package org.example.gtfsynq.ui;

import com.vaadin.flow.dom.Element;
import com.vaadin.flow.js.JsDefinition;
import com.vaadin.flow.js.JsDefinitionImport;
import com.vaadin.flow.js.JsModuleInvokers;

/// The header clock, declared in {@code clock.ts}. A method without
/// {@code @JsExpression} calls the module export of the same name, so no
/// JavaScript string crosses to the browser and the strict Content Security
/// Policy runs the call.
@JsDefinition
@JsDefinitionImport(from = "./clock.ts")
public interface ClockJs extends JsModuleInvokers {

    void startClock(Element clock);
}
