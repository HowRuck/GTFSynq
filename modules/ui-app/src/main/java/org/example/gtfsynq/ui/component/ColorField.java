package org.example.gtfsynq.ui.component;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.customfield.CustomField;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Input;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;
import in.virit.color.Color;
import in.virit.color.RgbColor;

/// A color input: the browser's native color picker beside a text field that accepts any CSS
/// color, the two kept in sync, plus an x that reverts the field to its standard value. The value
/// is the text field's content, so a named color or a functional notation survives until the
/// consumer parses it; {@link #hasValidValue()} states the precondition the theme generator asks
/// for.
public final class ColorField extends CustomField<String> {

    private final Input picker = new Input(ValueChangeMode.ON_CHANGE);

    private final TextField hex = new TextField();

    public ColorField(String label, String standardValue, String resetLabel) {
        setLabel(label);
        picker.setType("color");
        picker.setAriaLabel(label);
        picker.addClassName("theme-color-picker");
        hex.setAriaLabel(label);
        hex.setValueChangeMode(ValueChangeMode.EAGER);
        hex.addClassName("theme-color-hex");
        var reset = new Button(VaadinIcon.CLOSE.create(), event -> setValue(standardValue));
        reset.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
        reset.setAriaLabel(resetLabel);
        reset.setTooltipText(resetLabel);
        reset.addClassName("theme-color-reset");
        var inputs = new Div(picker, hex, reset);
        inputs.addClassName("theme-color-field");
        add(inputs);

        // The native picker always answers a lowercase #rrggbb; mirror it into the text field.
        // updateValue() is called by hand because the inputs sit inside a wrapper Div, which the
        // CustomField's automatic value tracking does not reach.
        picker.addValueChangeListener(event -> {
            if (event.isFromClient()) {
                hex.setValue(event.getValue());
                updateValue();
            }
        });
        // The text field accepts any CSS color; a parseable one is mirrored into the picker, an
        // unparseable one is marked invalid and left for the consumer to reject.
        hex.addValueChangeListener(event -> {
            if (!event.isFromClient()) {
                return;
            }
            var parsed = Color.tryParseCssColor(event.getValue());
            hex.setInvalid(parsed.isEmpty());
            parsed.ifPresent(color -> picker.setValue(hex(color.toRgbColor())));
            updateValue();
        });
        setValue(standardValue);
    }

    /// Whether the current value is a parseable, opaque CSS color.
    public boolean hasValidValue() {
        return Color.tryParseCssColor(getValue())
                .map(color -> color.toRgbColor().a() >= 1.0)
                .orElse(false);
    }

    @Override
    protected String generateModelValue() {
        return hex.getValue();
    }

    @Override
    protected void setPresentationValue(String value) {
        hex.setValue(value);
        Color.tryParseCssColor(value).ifPresent(color -> picker.setValue(hex(color.toRgbColor())));
    }

    private static String hex(RgbColor color) {
        return "#%02x%02x%02x".formatted(color.r(), color.g(), color.b());
    }
}
