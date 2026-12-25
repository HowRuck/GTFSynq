package org.example.gtfsynq.ingest.config;

import am.ik.yavi.builder.ValidatorBuilder;
import am.ik.yavi.constraint.CharSequenceConstraint;
import am.ik.yavi.core.ConstraintViolations;
import am.ik.yavi.core.Validator;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/// Validates the ingest configuration at startup with [YAVI](https://github.com/making/yavi).
///
/// Config-mapping Bean Validation (via {@code quarkus-hibernate-validator}) is deliberately not used.
/// It installs a global SmallRye config validator that reflectively reads every config-mapping
/// interface method, and those interface methods are not registered for reflective invocation in
/// native images built with GraalVM 25.1+, so the application fails to start
/// (see [quarkusio/quarkus#57050](https://github.com/quarkusio/quarkus/issues/57050)).
/// YAVI is reflection-free and has no such integration.
///
/// **Revisit:** this is a workaround. Once quarkusio/quarkus#57050 is fixed and released it can be
/// reverted: restore the {@code @URL} / {@code @NotBlank} constraints on the config mappings, re-add
/// {@code quarkus-hibernate-validator} (and remove {@code am.ik.yavi:yavi}), then delete this class.
@ApplicationScoped
public class IngestConfigValidation {

    /// A single feed URL extracted from the config tree so YAVI can validate it in isolation.
    private record FeedUrl(String value) {}

    private static final Validator<FeedUrl> URL_VALIDATOR = ValidatorBuilder.<FeedUrl>of()
            .constraint(FeedUrl::value, "url", c -> c.notBlank().url())
            .build();

    private static final Validator<S3StorageProperties> STORAGE_VALIDATOR = ValidatorBuilder.<S3StorageProperties>of()
            .constraint(S3StorageProperties::bucket, "bucket", CharSequenceConstraint::notBlank)
            .build();

    private static final Set<String> ISO_COUNTRY_CODES = Set.of(Locale.getISOCountries());

    private final GtfsProperties gtfsProperties;
    private final S3StorageProperties storageProperties;

    public IngestConfigValidation(GtfsProperties gtfsProperties, S3StorageProperties storageProperties) {
        this.gtfsProperties = gtfsProperties;
        this.storageProperties = storageProperties;
    }

    void validate(@Observes StartupEvent event) {
        var problems = new ArrayList<String>();

        collect(problems, "gtfsynq.storage.s3.bucket", STORAGE_VALIDATOR.validate(storageProperties));

        gtfsProperties.sources().forEach((name, source) -> {
            var prefix = "gtfs.sources." + name;

            var country = source.country().filter(c -> !c.isBlank());
            if (country.isEmpty()) {
                problems.add(prefix + ".country: is required (ISO 3166-1 alpha-2 code, e.g. DE)");
            } else if (!ISO_COUNTRY_CODES.contains(country.get())) {
                problems.add(prefix + ".country: must be an ISO 3166-1 alpha-2 code, got '" + country.get() + "'");
            }

            // A source may legitimately configure only realtime feeds, or only a static feed.
            source.staticConfig()
                    .url()
                    .filter(url -> !url.isBlank())
                    .ifPresent(url ->
                            collect(problems, prefix + ".static-config.url", URL_VALIDATOR.validate(new FeedUrl(url))));

            if (source.staticConfig().url().filter(url -> !url.isBlank()).isPresent()
                    && source.staticConfig().pollIntervalSeconds() < 1) {
                problems.add(prefix + ".static-config.poll-interval-seconds: must be at least 1");
            }

            for (var entry : source.staticConfig().fileUrls().entrySet()) {
                collect(
                        problems,
                        prefix + ".static-config.file-urls." + entry.getKey(),
                        URL_VALIDATOR.validate(new FeedUrl(entry.getValue())));
            }

            for (var url : source.realtimeConfig().urls().orElse(List.of())) {
                collect(problems, prefix + ".realtime-config.urls", URL_VALIDATOR.validate(new FeedUrl(url)));
            }

            if (!source.realtimeConfig().urls().orElse(List.of()).isEmpty()
                    && source.realtimeConfig().pollIntervalSeconds() < 1) {
                problems.add(prefix + ".realtime-config.poll-interval-seconds: must be at least 1");
            }

            collectAuth(problems, prefix + ".static-config", source.staticConfig()::feedAuth);
            collectAuth(problems, prefix + ".realtime-config", source.realtimeConfig()::feedAuth);
        });

        if (!problems.isEmpty()) {
            throw new IllegalStateException("Invalid ingest configuration:\n - " + String.join("\n - ", problems));
        }
    }

    private static void collect(List<String> problems, String property, ConstraintViolations violations) {
        for (var violation : violations) {
            problems.add(violation.rename(ignored -> property).message());
        }
    }

    /// Reports an inconsistent auth configuration (a key without a header or query parameter
    /// name, a name without a key, or both names at once) as a startup problem.
    private static void collectAuth(List<String> problems, String property, Supplier<FeedAuth> auth) {
        try {
            auth.get();
        } catch (IllegalArgumentException e) {
            problems.add(property + ": " + e.getMessage());
        }
    }
}
