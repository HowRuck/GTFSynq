package org.example.gtfsynq.ui.component;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.badge.Badge;
import com.vaadin.flow.component.badge.BadgeVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment;
import com.vaadin.flow.component.orderedlayout.FlexComponent.JustifyContentMode;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.progressbar.ProgressBar;
import com.vaadin.flow.dom.DomEvent;
import org.example.gtfsynq.shared.protocol.query.Route;
import org.example.gtfsynq.shared.protocol.query.StaticFeed;
import org.example.gtfsynq.ui.component.grid.ValidationSamplesGrid;
import org.example.gtfsynq.ui.format.UiFormat;
import org.example.gtfsynq.ui.support.Translations;

/// Small presentational building blocks used inside grid cells and cards.
public final class UiComponents {

    /// Longest source URL shown in the feeds table before it is shortened.
    public static final int SOURCE_URL_WIDTH = 48;

    /// Longest object key shown in the feeds table before it is shortened.
    public static final int OBJECT_KEY_WIDTH = 40;

    private UiComponents() {}

    public static Component routeColor(Route route) {
        if (!route.hasColor() || route.getColor().isBlank()) {
            return new Span(UiFormat.NOT_AVAILABLE);
        }
        var color = route.getColor().startsWith("#") ? route.getColor() : "#" + route.getColor();
        var swatch = new Span();
        swatch.addClassName("route-color-swatch");
        swatch.getStyle().set("background-color", color);
        swatch.getElement().setAttribute("aria-hidden", "true");

        var cell = new HorizontalLayout(swatch, new Span(color));
        cell.setPadding(false);
        cell.setSpacing(false);
        cell.setAlignItems(Alignment.CENTER);
        cell.addClassName("route-color");
        cell.getElement().setAttribute("title", color);
        return cell;
    }

    /// Last poll outcome of a feed as a badge, coloured by how healthy it is. Feeds that were never
    /// polled show "N/A", and "Not Modified" stays in the quiet default colour.
    public static Component pollStatus(Component context, StaticFeed feed) {
        if (!feed.hasPollStatus()) {
            return new Span(UiFormat.NOT_AVAILABLE);
        }
        var status = feed.getPollStatus();
        var badge = new Badge(Translations.of(context, "feed.pollStatus." + status.name()));
        badge.addThemeVariants(BadgeVariant.SMALL);
        switch (status) {
            case POLL_STATUS_OK -> badge.addThemeVariants(BadgeVariant.SUCCESS);
            case POLL_STATUS_RATE_LIMITED -> badge.addThemeVariants(BadgeVariant.WARNING);
            case POLL_STATUS_HTTP_ERROR, POLL_STATUS_ERROR -> badge.addThemeVariants(BadgeVariant.ERROR);
            default -> {
                // Not modified is the quiet default colour: nothing new, nothing wrong.
            }
        }
        return badge;
    }

    /// Latest ingestion run of a static feed: a primary badge with the stage while the run is in
    /// progress, an error badge with the outcome when the run failed, a warning badge with the
    /// skipped-row and warning counts when the run was accepted with findings, and an empty cell
    /// otherwise. Badges of runs with retained validation samples open a dialog listing them.
    /// Feeds with no recorded run show nothing, and clean successful outcomes stay quiet - the
    /// loaded revision already speaks for them.
    public static Component ingestionStatus(Component context, StaticFeed feed) {
        if (!feed.hasIngestionStage()) {
            return new Span("");
        }
        if (!feed.hasIngestionFinishedAt()) {
            var badge = new Badge(Translations.of(
                    context, "feed.ingestion.stage." + feed.getIngestionStage().name()));
            badge.addThemeVariants(BadgeVariant.SMALL);
            badge.getElement()
                    .setAttribute(
                            "title",
                            context.getTranslation(
                                    "feed.ingestion.started", UiFormat.dateTime(feed.getIngestionStartedAt())));
            return badge;
        }
        var outcome = feed.hasIngestionOutcome() ? feed.getIngestionOutcome() : "";
        return switch (outcome) {
            case "invalid", "checksum_mismatch", "fetch_failed", "failed", "error", "interrupted" -> {
                var badge = new Badge(Translations.of(context, "feed.ingestion.outcome." + outcome));
                badge.addThemeVariants(BadgeVariant.SMALL, BadgeVariant.ERROR);
                yield withValidationDetail(context, badge, feed);
            }
            default -> {
                var skipped = feed.hasValidationSkippedRows() ? feed.getValidationSkippedRows() : 0;
                var warnings = feed.hasValidationWarnings() ? feed.getValidationWarnings() : 0;
                if (skipped == 0 && warnings == 0) {
                    yield new Span("");
                }
                // Parameterised: the counts vary per row, so this is not cached.
                var badge = new Badge(ingestionFindingsLabel(context, skipped, warnings));
                badge.addThemeVariants(BadgeVariant.SMALL, BadgeVariant.WARNING);
                yield withValidationDetail(context, badge, feed);
            }
        };
    }

    /// Badge text for an accepted run with findings: the skipped-row count, the advisory warning
    /// count, or both.
    private static String ingestionFindingsLabel(Component context, long skipped, long warnings) {
        if (skipped > 0 && warnings > 0) {
            return context.getTranslation("feed.ingestion.skipped.and.warnings", skipped, warnings);
        }
        if (warnings > 0) {
            return context.getTranslation("feed.ingestion.warnings", warnings);
        }
        return context.getTranslation("feed.ingestion.skipped", skipped);
    }

    /// Makes a badge open the validation detail dialog when the run retained samples; badges
    /// without samples stay plain. Badge has no click API, so the listeners sit on the element,
    /// with button semantics so the dialog also opens from the keyboard.
    private static Component withValidationDetail(Component context, Badge badge, StaticFeed feed) {
        if (feed.getValidationSamplesCount() == 0) {
            return badge;
        }
        badge.addClassName("clickable");
        badge.getElement().setAttribute("title", Translations.of(context, "feed.ingestion.detail.hint"));
        badge.getElement().setAttribute("role", "button");
        badge.getElement().setAttribute("tabindex", "0");
        badge.getElement()
                .addEventListener("click", _ -> validationDialog(context, feed).open());
        badge.getElement()
                .addEventListener("keydown", event -> openOnActivationKey(event, context, feed))
                .addEventData("event.key")
                // Space would scroll the page instead of activating; suppress that in the browser.
                .addEventData("event.key === ' ' && event.preventDefault()");
        return badge;
    }

    /// Opens the dialog on Enter or Space, the keys a button activates with.
    private static void openOnActivationKey(DomEvent event, Component context, StaticFeed feed) {
        var key = event.getEventData().get("event.key").stringValue();
        if ("Enter".equals(key) || " ".equals(key)) {
            validationDialog(context, feed).open();
        }
    }

    /// Dialog listing the retained validation samples of a feed's latest ingestion run, one row
    /// per sample in a grid. Sized to fit the six columns comfortably on a desktop viewport and
    /// capped in height so a run with many retained samples scrolls instead of growing past the
    /// screen.
    static Dialog validationDialog(Component context, StaticFeed feed) {
        var dialog = new Dialog();
        dialog.setHeaderTitle(context.getTranslation("feed.validation.title", feed.getFeedId()));
        dialog.add(new ValidationSamplesGrid(feed.getValidationSamplesList()));
        dialog.setWidth("min(92vw, 110em)");
        dialog.setMaxHeight("85vh");
        return dialog;
    }

    public static Component sourceLink(StaticFeed feed) {
        if (!feed.hasSourceUrl() || feed.getSourceUrl().isBlank()) {
            return new Span(UiFormat.NOT_AVAILABLE);
        }
        var link = new Anchor(feed.getSourceUrl(), UiFormat.elide(feed.getSourceUrl(), SOURCE_URL_WIDTH));
        link.setTitle(feed.getSourceUrl());
        link.setTarget("_blank");
        return link;
    }

    /// Text cell shortened to {@code maxLength} characters, with the full value as a tooltip.
    public static Component truncated(String value, int maxLength) {
        var span = new Span(UiFormat.elide(value, maxLength));
        span.setTitle(UiFormat.text(value));
        return span;
    }

    /// ETag cell: shortened to keep the column narrow, with the full value available as a tooltip.
    public static Component etag(String value) {
        var span = new Span(UiFormat.elideId(value));
        span.setTitle(UiFormat.text(value));
        return span;
    }

    /// Formats a nullable string for a cell.
    public static String nullable(String value) {
        return UiFormat.text(value);
    }

    /// Width of the indeterminate bar in the shared loading indicator.
    private static final String LOADING_BAR_WIDTH = "10rem";

    /// The one loading indicator every panel shows while it waits for data: an indeterminate
    /// progress bar next to the translated label, centered and announced politely. Panels pass
    /// their own label key so the sentence names what is loading; the look stays identical
    /// everywhere (the stylesheet colors it through the {@code loading-indicator} class).
    public static HorizontalLayout loadingIndicator(Component context, String labelKey) {
        var progress = new ProgressBar();
        progress.setIndeterminate(true);
        progress.setWidth(LOADING_BAR_WIDTH);
        var layout = new HorizontalLayout(progress, new Span(context.getTranslation(labelKey)));
        layout.setPadding(false);
        layout.setWidthFull();
        layout.setAlignItems(Alignment.CENTER);
        layout.setJustifyContentMode(JustifyContentMode.CENTER);
        layout.getElement().setAttribute("aria-live", "polite");
        layout.addClassName("loading-indicator");
        return layout;
    }
}
