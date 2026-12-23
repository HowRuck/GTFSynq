package org.example.gtfsynq.ui.i18n;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.i18n.I18NProvider;
import com.vaadin.quarkus.annotation.VaadinServiceEnabled;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import org.junit.jupiter.api.Test;

@QuarkusTest
class UiI18nProviderTest {

    @Inject
    @VaadinServiceEnabled
    I18NProvider provider;

    @Test
    void providesEnglishGermanAndFrench() {
        assertThat(provider.getProvidedLocales()).isEqualTo(List.of(Locale.ENGLISH, Locale.GERMAN, Locale.FRENCH));
    }

    @Test
    void resolvesEnglish() {
        assertThat(provider.getTranslation("nav.feeds", Locale.ENGLISH)).isEqualTo("Feeds");
        assertThat(provider.getTranslation("document.title", Locale.ENGLISH, "Stops"))
                .isEqualTo("Stops · GTFSynq");
    }

    @Test
    void resolvesGerman() {
        assertThat(provider.getTranslation("nav.feeds", Locale.GERMAN)).isEqualTo("Feeds");
        assertThat(provider.getTranslation("document.title", Locale.GERMAN, "Haltestellen"))
                .isEqualTo("Haltestellen · GTFSynq");
        assertThat(provider.getTranslation("nav.feeds", Locale.GERMANY)).isEqualTo("Feeds");
    }

    @Test
    void resolvesFrench() {
        assertThat(provider.getTranslation("nav.feeds", Locale.FRENCH)).isEqualTo("Flux");
        assertThat(provider.getTranslation("document.title", Locale.FRENCH, "Arrêts"))
                .isEqualTo("Arrêts · GTFSynq");
        assertThat(provider.getTranslation("nav.feeds", Locale.FRANCE)).isEqualTo("Flux");
    }

    @Test
    void translatedBundlesCoverEveryBaseKey() throws IOException {
        var baseKeys = load("translations.properties").stringPropertyNames();
        assertThat(load("translations_de.properties").stringPropertyNames()).isEqualTo(baseKeys);
        assertThat(load("translations_fr.properties").stringPropertyNames()).isEqualTo(baseKeys);
    }

    private static Properties load(String file) throws IOException {
        var resource = "vaadin-i18n/" + file;
        try (var stream = UiI18nProviderTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(stream).as(resource).isNotNull();
            var properties = new Properties();
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return properties;
        }
    }
}
