package org.example.gtfsynq.ui.view;

import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.tabs.TabSheet;
import com.vaadin.flow.component.tabs.TabSheetVariant;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.Route;
import org.example.gtfsynq.ui.MainLayout;

/// Settings page: the common home for console settings, one tab per setting so future settings
/// drop in as new tabs next to Theme. The navbar carries a single Settings tab instead of one tab
/// per setting.
@Route(value = "settings", layout = MainLayout.class)
public class SettingsView extends VerticalLayout implements HasDynamicTitle {

    public SettingsView() {
        setSizeFull();
        addClassName("settings-page");

        var tabs = new TabSheet();
        tabs.setWidthFull();
        // Borderless, so the tab strip and the tab content sit directly on the page background at
        // the same inset as every other view, instead of inside a card that stretches the full
        // page height (styles.css zeroes the TabSheet padding and lets the band hug its tabs).
        tabs.addThemeVariants(TabSheetVariant.AURA_NO_BORDER);
        // Future settings add their tab here, next to Theme.
        tabs.add(getTranslation("settings.tab.theme"), new ThemePickerPanel());
        add(tabs);
    }

    @Override
    public String getPageTitle() {
        return getTranslation("document.title", getTranslation("page.settings.title"));
    }
}
