package org.example.gtfsynq.ui;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.applayout.AppLayout;
import com.vaadin.flow.component.applayout.DrawerToggle;
import com.vaadin.flow.component.badge.Badge;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.contextmenu.ContextMenu;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.Scroller;
import com.vaadin.flow.component.sidenav.SideNav;
import com.vaadin.flow.component.sidenav.SideNavItem;
import com.vaadin.flow.router.RouterLink;
import com.vaadin.flow.server.VaadinSession;
import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import io.github.dr0idbot.vlucide.LucideIcon;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Locale;
import org.example.gtfsynq.ui.client.BackendSelection;
import org.example.gtfsynq.ui.client.MetricsClient;
import org.example.gtfsynq.ui.component.metrics.HeaderUsage;
import org.example.gtfsynq.ui.view.BoardView;
import org.example.gtfsynq.ui.view.FeedsView;
import org.example.gtfsynq.ui.view.LiveUpdatesView;
import org.example.gtfsynq.ui.view.MetricsView;
import org.example.gtfsynq.ui.view.OverviewView;
import org.example.gtfsynq.ui.view.RoutesView;
import org.example.gtfsynq.ui.view.SettingsView;
import org.example.gtfsynq.ui.view.StopsView;
import org.example.gtfsynq.ui.view.TripsView;

/// Top navigation and router shell shared by all views.
///
/// Navigation lives in the drawer: a toggle in the navbar opens a {@link SideNav} whose items
/// highlight the current route automatically, and the drawer overlays the content on narrow
/// screens, where nine navbar tabs would not fit. The navbar keeps the brand and the status
/// controls (usage, language, clock).
public class MainLayout extends AppLayout {

    private static final List<Locale> LANGUAGES = List.of(Locale.ENGLISH, Locale.GERMAN, Locale.FRENCH);

    @Inject
    public MainLayout(MetricsClient metrics, BackendSelection backendSelection) {
        // Keep the navbar full-width so opening the drawer does not move the toggle sideways.
        setPrimarySection(Section.NAVBAR);

        var toggle = new DrawerToggle();
        toggle.setAriaLabel(getTranslation("nav.toggle"));

        // The toggle icon follows the drawer state: a hamburger while the drawer is closed, a
        // chevron pointing back while it is open. The binding writes client-side toggles into the
        // signal, and the effect redraws the icon on every change, including the initial sync.
        var drawerOpened = new ValueSignal<>(false);
        bindDrawerOpened(drawerOpened, drawerOpened::set);
        Signal.effect(
                toggle,
                () -> toggle.setIcon(drawerOpened.get() ? LucideIcon.CHEVRON_LEFT.create() : LucideIcon.MENU.create()));

        var brandName = new RouterLink(getTranslation("app.name"), OverviewView.class);
        brandName.addClassName("app-brand");
        var brand = new HorizontalLayout(brandName, new Badge(getTranslation("app.badge")));
        brand.setPadding(false);
        brand.setAlignItems(Alignment.CENTER);

        // The spacer takes the free space so the status controls stay at the far right.
        var spacer = new Span();

        var navbar = new HorizontalLayout(
                toggle,
                brand,
                spacer,
                new HeaderUsage(metrics),
                backendSwitcher(backendSelection),
                languageSwitcher(),
                clock());
        navbar.addClassName("app-navbar");
        navbar.setPadding(false);
        navbar.setWidthFull();
        navbar.setAlignItems(Alignment.CENTER);
        navbar.expand(spacer);

        addToNavbar(navbar);
        addToDrawer(new Scroller(sideNav()));
    }

    /// The drawer navigation: one item per view, each with its icon. SideNav highlights the item
    /// matching the current URL by itself, so no navigation listener is needed.
    private SideNav sideNav() {
        var nav = new SideNav();
        nav.addClassName("app-sidenav");
        addItem(nav, "nav.overview", OverviewView.class, LucideIcon.LAYOUT_DASHBOARD);
        addItem(nav, "nav.feeds", FeedsView.class, LucideIcon.RSS);
        addItem(nav, "nav.routes", RoutesView.class, LucideIcon.ROAD);
        addItem(nav, "nav.stops", StopsView.class, LucideIcon.MAP_PIN);
        addItem(nav, "nav.board", BoardView.class, LucideIcon.CALENDAR_CLOCK);
        addItem(nav, "nav.trips", TripsView.class, LucideIcon.TRAIN);
        addItem(nav, "nav.live", LiveUpdatesView.class, LucideIcon.RADIO);
        addItem(nav, "nav.metrics", MetricsView.class, LucideIcon.CHART_LINE);
        addItem(nav, "nav.settings", SettingsView.class, LucideIcon.SETTINGS);
        return nav;
    }

    private void addItem(SideNav nav, String labelKey, Class<? extends Component> view, LucideIcon icon) {
        nav.addItem(new SideNavItem(getTranslation(labelKey), view, icon.create()));
    }

    /// Lets the user override the browser's language. The trigger is an icon-only button so it stays
    /// quiet next to the navigation; the context menu lists the bundled languages and marks the one
    /// in use. The choice is stored on the session and the page is reloaded so every label built by
    /// the current UI is rebuilt in the new locale.
    private Component languageSwitcher() {
        var button = new Button();
        button.setIcon(LucideIcon.GLOBE.create());
        button.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
        button.addClassName("app-language");
        button.setAriaLabel(getTranslation("language.label"));
        button.setTooltipText(getTranslation("language.label"));

        var menu = new ContextMenu(button);
        menu.setOpenOnClick(true);

        var current = VaadinSession.getCurrent().getLocale();
        for (var locale : LANGUAGES) {
            var item = menu.addItem(locale.getDisplayLanguage(locale), event -> {
                if (locale.equals(VaadinSession.getCurrent().getLocale())) {
                    return;
                }
                VaadinSession.getCurrent().setLocale(locale);
                UI.getCurrent().getPage().reload();
            });
            item.setCheckable(true);
            item.setChecked(locale.equals(current));
        }
        return button;
    }

    /// Lets the user switch the query backend api-app answers from (A/B test,
    /// docs/clickhouse-evaluation.md). Same quiet pattern as the language switcher: an icon-only
    /// button whose context menu lists the backends and marks the one in use. The choice is stored
    /// on the session and the page is reloaded so every view re-queries through the new backend.
    private Component backendSwitcher(BackendSelection backendSelection) {
        var button = new Button();
        button.setIcon(LucideIcon.DATABASE.create());
        button.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
        button.addClassName("app-backend");
        button.setAriaLabel(getTranslation("backend.label"));
        button.setTooltipText(getTranslation("backend.label"));

        var menu = new ContextMenu(button);
        menu.setOpenOnClick(true);

        var current = backendSelection.current();
        for (var backend : List.of("postgres", "clickhouse")) {
            var item = menu.addItem(getTranslation("backend." + backend), event -> {
                if (backend.equals(backendSelection.current())) {
                    return;
                }
                backendSelection.select(backend);
                UI.getCurrent().getPage().reload();
            });
            item.setCheckable(true);
            item.setChecked(backend.equals(current));
        }
        return button;
    }

    /// A wall clock that ticks in the browser: formatting there avoids a server round trip every
    /// second and shows the user's own time zone, matching the timestamps in the tables. The
    /// ticking lives in {@code clock.ts} and is started through {@link ClockJs}, so no JavaScript
    /// string crosses to the browser and the strict Content Security Policy runs it.
    private static Span clock() {
        var clock = new Span();
        clock.addClassName("app-clock");
        // A timer role tells assistive technology this text changes on its own; it is not content
        // the user is expected to read in sequence.
        clock.getElement().setAttribute("role", "timer");
        clock.getElement().setAttribute("aria-live", "off");
        clock.addAttachListener(
                event -> event.getUI().getPage().executeModuleJs(ClockJs.class).startClock(clock.getElement()));
        return clock;
    }
}
