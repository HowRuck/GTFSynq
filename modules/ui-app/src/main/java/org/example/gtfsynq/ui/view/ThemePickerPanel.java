package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import java.util.List;
import org.example.gtfsynq.ui.MainLayout;
import org.example.gtfsynq.ui.component.ColorField;
import org.example.gtfsynq.ui.support.ThemeGenerator;
import org.example.gtfsynq.ui.support.ThemeGenerator.Options;

/// Theme picker: three color fields and an Apply button. Apply generates the WCAG 2.2 AA-checked
/// theme — accent variants, themed backgrounds and the slight accent gradient, all always on —
/// injects its CSS straight into this browser tab so the whole console re-themes on the spot, and
/// fills the background pickers with the colors the theme was generated from. A page reload returns
/// to the standard theme.
///
/// The two background fields are linked while editing: picking a new background in either fills it
/// onto both, and the generator derives the per-scheme variants. Each field's x reverts it to its
/// standard value.
@Route(value = "theme", layout = MainLayout.class)
public class ThemePickerView extends VerticalLayout implements HasDynamicTitle {

    /// The console's own Kanso palette: the standard the x buttons revert to.
    private static final String STANDARD_ACCENT = "#4d699b";

    private static final String STANDARD_LIGHT_BACKGROUND = "#f2f1ef";

    private static final String STANDARD_DARK_BACKGROUND = "#14171d";

    /// Replaces the injected style element, so repeated applies update instead of stacking.
    private static final String APPLY_JS = """
        let style = document.getElementById('gtfsynq-generated-theme');
        if (!style) {
            style = document.createElement('style');
            style.id = 'gtfsynq-generated-theme';
            document.head.appendChild(style);
        }
        style.textContent = $0;
        """;

    private final ColorField accent =
            new ColorField(getTranslation("theme.field.accent"), STANDARD_ACCENT, getTranslation("theme.field.reset"));

    private final ColorField lightBackground = new ColorField(
            getTranslation("theme.field.lightBackground"),
            STANDARD_LIGHT_BACKGROUND,
            getTranslation("theme.field.reset"));

    private final ColorField darkBackground = new ColorField(
            getTranslation("theme.field.darkBackground"),
            STANDARD_DARK_BACKGROUND,
            getTranslation("theme.field.reset"));

    public ThemePickerView() {
        setSizeFull();
        addClassName("theme-picker");

        var form = new FormLayout();
        form.add(accent, lightBackground, darkBackground);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1), new FormLayout.ResponsiveStep("36rem", 3));
        form.setWidthFull();

        var apply = new Button(getTranslation("theme.apply"), VaadinIcon.CHECK.create());
        apply.addThemeVariants(ButtonVariant.PRIMARY);
        apply.addClickListener(event -> applyTheme());

        add(form, apply);

        // Picking a new background in either field fills it onto both; the x buttons revert per
        // field and are server-side sets, so they do not propagate.
        lightBackground.addValueChangeListener(event -> {
            if (event.isFromClient()) {
                fillOnto(lightBackground, darkBackground);
            }
        });
        darkBackground.addValueChangeListener(event -> {
            if (event.isFromClient()) {
                fillOnto(darkBackground, lightBackground);
            }
        });
    }

    /// Fills the source field's color onto the target, unless it already holds it — the equality
    /// guard is what keeps the two listeners from ping-ponging.
    private static void fillOnto(ColorField source, ColorField target) {
        if (!target.getValue().equals(source.getValue())) {
            target.setValue(source.getValue());
        }
    }

    /// Generates the theme and injects its CSS into this tab. Invalid fields are marked and nothing
    /// is applied, so a half-typed hex never re-themes the console with a broken value.
    private void applyTheme() {
        var fields = List.of(accent, lightBackground, darkBackground);
        for (var field : fields) {
            var valid = field.hasValidValue();
            field.setInvalid(!valid);
            field.setErrorMessage(valid ? "" : getTranslation("theme.field.invalid"));
        }
        if (!fields.stream().allMatch(ColorField::hasValidValue)) {
            return;
        }
        var theme = ThemeGenerator.generate(
                accent.getValue(), lightBackground.getValue(), darkBackground.getValue(), Options.DEFAULT);
        getElement().executeJs(APPLY_JS, theme.css());
        // Fill the pickers with the background colors the theme was generated from, so the fields
        // show the applied theme rather than the raw input. These are server-side sets, so the
        // edit-time linking below does not fire on them.
        lightBackground.setValue(theme.backgroundLight());
        darkBackground.setValue(theme.backgroundDark());
        var failing = theme.checks().stream().filter(check -> !check.passes()).count();
        Notification.show(
                failing == 0 ? getTranslation("theme.applied") : getTranslation("theme.applied.issues", failing),
                4000,
                Notification.Position.BOTTOM_END);
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.theme.title"));
    }
}
