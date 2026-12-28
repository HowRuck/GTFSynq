package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.data.renderer.CompiledLitTemplate;
import com.vaadin.flow.js.JsDefinition;
import com.vaadin.flow.js.JsExpression;
import com.vaadin.flow.js.JsSnippets;

/// Declared Lit templates for the live trip grid.
///
/// A template passed to {@code LitRenderer.of()} as a string is compiled in the browser, which
/// the console's strict Content Security Policy blocks. Declaring the template here puts it into
/// the frontend bundle instead. A method argument is sent once when the renderer is set up, so
/// the constant button label is an argument ({@code $0}) rather than a per-row property, and it
/// needs no HTML-attribute escaping; functions added with {@code withFunction} are members of
/// {@code functions} in the template.
@JsDefinition
public interface LiveTripTemplates extends JsSnippets {

    @JsExpression("""
        return html`<vaadin-button theme="tertiary small" class="live-trip-open" aria-label=${$0} title=${$0} @click=${functions.openTrip}><vaadin-icon src="lucide/arrow-right.svg"></vaadin-icon></vaadin-button>`;\
        """)
    CompiledLitTemplate openTripButton(String label);
}
