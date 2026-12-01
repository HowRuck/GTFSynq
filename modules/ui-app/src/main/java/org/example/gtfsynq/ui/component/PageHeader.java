package org.example.gtfsynq.ui.component;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment;
import com.vaadin.flow.component.orderedlayout.FlexComponent.JustifyContentMode;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;

/** Right-aligned filter controls for a page; the navbar tab already names the page. */
public final class PageHeader {

    private PageHeader() {}

    public static HorizontalLayout create(Component... actions) {
        var controls = new HorizontalLayout(actions);
        controls.setPadding(false);
        controls.setWrap(true);
        controls.setWidthFull();
        controls.setAlignItems(Alignment.END);
        controls.setJustifyContentMode(JustifyContentMode.END);
        return controls;
    }
}
