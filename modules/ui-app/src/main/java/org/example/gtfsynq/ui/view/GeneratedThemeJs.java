package org.example.gtfsynq.ui.view;

import com.vaadin.flow.js.JsDefinition;
import com.vaadin.flow.js.JsDefinitionImport;
import com.vaadin.flow.js.JsModuleInvokers;

/// The generated-theme injection of the settings page, declared in
/// {@code settings/generated-theme.ts}. A method without {@code @JsExpression} calls the
/// module export of the same name, so no JavaScript string crosses to the
/// browser and the strict Content Security Policy runs the call.
@JsDefinition
@JsDefinitionImport(from = "./settings/generated-theme.ts")
public interface GeneratedThemeJs extends JsModuleInvokers {

    void applyGeneratedTheme(String css);
}
