package org.example.gtfsynq.ingest.adapter.outbound.kafka;

import jakarta.enterprise.context.ApplicationScoped;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.ingest.config.GtfsProperties;
import org.example.gtfsynq.shared.protocol.StaticFeedIngested;

/// Kafka producer for GTFS static feed ingestion events
///
/// Only the storage location and integrity metadata travel over Kafka; downstream
/// consumers fetch and validate the archive themselves. Events also carry the feed's
/// configured country, resolved from the source config by feed id when the event does
/// not already have one.
@ApplicationScoped
@Slf4j
public class GtfsStaticFeedKafkaProducer {

    /// Kafka producer for sending messages
    private final KafkaProducer<String, byte[]> kafka;

    /// Kafka topic static feed ingestion events are published to
    private final String topic;

    private final GtfsProperties gtfsProperties;

    public GtfsStaticFeedKafkaProducer(
            KafkaProducer<String, byte[]> kafka,
            @ConfigProperty(name = "gtfsynq.kafka.static-feeds-topic", defaultValue = "gtfs-static-feeds") String topic,
            GtfsProperties gtfsProperties) {
        this.kafka = kafka;
        this.topic = topic;
        this.gtfsProperties = gtfsProperties;
    }

    /// Publishes a static feed ingestion event, keyed by feed id so that events of one
    /// feed stay ordered in a single partition.
    ///
    /// @param event the ingestion event to publish
    public void send(StaticFeedIngested event) {
        var eventToSend = event;
        if (!eventToSend.hasCountry()) {
            var source = gtfsProperties.sources().get(eventToSend.getFeedId());
            if (source != null) {
                var country = source.country().filter(c -> !c.isBlank());
                if (country.isPresent()) {
                    eventToSend =
                            eventToSend.toBuilder().setCountry(country.get()).build();
                }
            }
        }
        // KafkaProducer#send(String, K, V) was removed in Kafka 4.
        kafka.send(new ProducerRecord<>(topic, eventToSend.getFeedId(), eventToSend.toByteArray()));

        log.debug("Published static feed ingestion event for {} to topic {}", eventToSend.getFeedId(), topic);
    }
}
