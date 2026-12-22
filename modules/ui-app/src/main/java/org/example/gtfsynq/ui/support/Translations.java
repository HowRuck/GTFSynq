package org.example.gtfsynq.ui.support;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// Caches non-parameterised translations so per-row grid renderers do not hit the I18N provider
/// on every cell.
///
/// Grid value providers and component renderers run once per visible row on every render. Calls
/// like {@code getTranslation("feed.pollStatus.OK")} resolve the locale, look up the bundle and
/// format the message each time, which adds up across dozens of rows and several columns. The
/// set of translation keys used per-row is small and fixed (feed kinds, poll statuses, route
/// types, trip statuses), so caching by {@code (locale, key)} eliminates the repeated lookups.
///
/// The cache is keyed by locale so a language switch in the navbar does not serve stale
/// translations. Parameterised translations ({@code getTranslation(key, args)}) are not cached
/// here because the arguments vary per row; those still go through the I18N provider, which
/// caches the bundle lookup internally.
///
/// One-time calls (column headers, constructor-resolved labels) should keep using
/// {@link Component#getTranslation(String)} directly — they run once and caching adds nothing.
public final class Translations {

    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    private Translations() {}

    /// Returns the translation for {@code key} in the component's locale, cached after the
    /// first lookup. Use this in per-row renderers and value providers; use
    /// {@link Component#getTranslation(String)} directly for one-time calls.
    ///
    /// Falls back to a direct (uncached) call when no UI is available — during unit tests or
    /// before the component is attached, where caching would pin the wrong locale.
    public static String of(Component component, String key) {
        var ui = component.getUI().orElse(UI.getCurrent());
        if (ui == null) {
            return component.getTranslation(key);
        }
        var cacheKey = ui.getLocale().toLanguageTag() + ":" + key;
        return CACHE.computeIfAbsent(cacheKey, k -> component.getTranslation(key));
    }

    /// Clears the cache. Called when the session locale changes so the next lookup re-resolves
    /// against the new locale's bundle. The locale-keyed cache makes this safe to skip in
    /// practice, but it is available for tests and explicit invalidation.
    public static void clear() {
        CACHE.clear();
    }
}
