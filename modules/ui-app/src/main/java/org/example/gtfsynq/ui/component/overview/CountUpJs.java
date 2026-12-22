package org.example.gtfsynq.ui.component.overview;

import com.vaadin.flow.dom.Element;
import com.vaadin.flow.js.JsDefinition;
import com.vaadin.flow.js.JsDefinitionImport;
import com.vaadin.flow.js.JsModuleInvokers;

/// The stat card's count-up animation, declared in {@code overview/count-up.ts}. A method
/// without {@code @JsExpression} calls the module export of the same name, so no
/// JavaScript string crosses to the browser and the strict Content Security
/// Policy runs the call. The element parameter owns the call: it waits while the
/// card is detached or hidden.
@JsDefinition
@JsDefinitionImport(from = "./overview/count-up.ts")
public interface CountUpJs extends JsModuleInvokers {

    void countUp(Element amount, double from, double to, String finalText);
}
