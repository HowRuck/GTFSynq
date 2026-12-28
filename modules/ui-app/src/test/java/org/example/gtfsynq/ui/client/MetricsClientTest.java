package org.example.gtfsynq.ui.client;

import static org.assertj.core.api.Assertions.*;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.example.gtfsynq.ui.data.MetricWindow;
import org.junit.jupiter.api.Test;

class MetricsClientTest {

    @Test
    void parsesEverySeriesAndDerivesItsName() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"outcome":"success"},"values":[[1700000000,"1.5"],[1700000060,"2"]]},
              {"metric":{"__name__":"up"},"values":[[1700000000,"1"]]}
            ]}}
            """);

        assertThat(series.size()).isEqualTo(2);
        assertThat(series.get(0).name()).isEqualTo("success");
        assertThat(series.get(0).points().size()).isEqualTo(2);
        assertThat(series.get(0).points().get(1).timestamp()).isEqualTo(Instant.ofEpochSecond(1700000060));
        assertThat(series.get(0).points().get(1).value()).isEqualTo(2.0);
        assertThat(series.get(1).name()).isEqualTo("up");
    }

    @Test
    void skipsValuesThatAreNotNumbers() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"result":"valid"},"values":[[1700000000,"NaN"],[1700000060,"3"]]}
            ]}}
            """);

        assertThat(series.get(0).points().size()).isEqualTo(1);
        assertThat(series.get(0).points().get(0).value()).isEqualTo(3.0);
    }

    @Test
    void reportsAQueryError() {
        var failure = catchThrowableOfType(
                MetricsException.class, () -> MetricsClient.parse("{\"status\":\"error\",\"error\":\"bad query\"}"));
        assertThat(failure).isNotNull();

        assertThat(failure.getMessage().contains("bad query")).isTrue();
    }

    @Test
    void namesASeriesAfterItsTypeLabel() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"type":"stop_times"},"values":[[1700000000,"12"]]}
            ]}}
            """);

        assertThat(series.get(0).name()).isEqualTo("stop_times");
    }

    @Test
    void namesASeriesAfterItsStageLabel() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"stage":"after_stream"},"values":[[1700000000,"12"]]}
            ]}}
            """);

        assertThat(series.get(0).name()).isEqualTo("after_stream");
    }

    @Test
    void parsesAnInstantReply() {
        var series = MetricsClient.parseInstant("""
            {"status":"success","data":{"resultType":"vector","result":[
              {"metric":{"stage":"raw"},"value":[1700000000,"1200"]},
              {"metric":{"stage":"after_stream"},"value":[1700000000,"1104"]}
            ]}}
            """);

        assertThat(series.size()).isEqualTo(2);
        assertThat(series.get(0).name()).isEqualTo("raw");
        assertThat(series.get(0).points().size()).isEqualTo(1);
        assertThat(series.get(0).points().get(0).timestamp()).isEqualTo(Instant.ofEpochSecond(1700000000));
        assertThat(series.get(0).points().get(0).value()).isEqualTo(1200.0);
        assertThat(series.get(1).name()).isEqualTo("after_stream");
        assertThat(series.get(1).points().get(0).value()).isEqualTo(1104.0);
    }

    @Test
    void asksForTheInstantItWasGiven() {
        var uri = MetricsClient.instantUri("http://localhost:8428/", "sum(up)", Instant.ofEpochSecond(1700003600));

        assertThat(uri.getPath())
                .as("a trailing slash on the configured URL is not doubled")
                .isEqualTo("/api/v1/query");
        assertThat(URLDecoder.decode(uri.getQuery().split("&")[0].substring("query=".length()), StandardCharsets.UTF_8))
                .isEqualTo("sum(up)");
        assertThat(uri.getQuery().contains("time=1700003600"))
                .as("the query is evaluated at the instant it was given")
                .isTrue();
    }

    @Test
    void asksForTheWindowItWasGiven() {
        var window = new MetricWindow(Instant.ofEpochSecond(1700000000), Instant.ofEpochSecond(1700003600));

        var uri = MetricsClient.rangeUri("http://localhost:8428/", "sum(up)", window);

        assertThat(uri.getPath())
                .as("a trailing slash on the configured URL is not doubled")
                .isEqualTo("/api/v1/query_range");
        assertThat(URLDecoder.decode(uri.getQuery().split("&")[0].substring("query=".length()), StandardCharsets.UTF_8))
                .isEqualTo("sum(up)");
        assertThat(uri.getQuery().contains("start=1700000000"))
                .as("the query covers the window's start")
                .isTrue();
        assertThat(uri.getQuery().contains("end=1700003600"))
                .as("and ends at its end")
                .isTrue();
        assertThat(uri.getQuery().contains("step=" + window.step().toSeconds()))
                .as("the step comes from the window")
                .isTrue();
    }

    @Test
    void namesASeriesWithoutGroupingLabelsAfterItsMetric() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"__name__":"kafka_consumergroup_lag"},"values":[[1700000000,"4"]]}
            ]}}
            """);

        assertThat(series.get(0).name()).isEqualTo("kafka_consumergroup_lag");
    }

    @Test
    void namesDatabaseSeriesAfterTheirQualifiedTableOrDatabaseLabels() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"table_fqn":"public.static_stops","relname":"static_stops"},"values":[[1700000000,"4"]]},
              {"metric":{"datname":"gtfsynq"},"values":[[1700000000,"12"]]}
            ]}}
            """);

        assertThat(series.get(0).name()).isEqualTo("public.static_stops");
        assertThat(series.get(1).name()).isEqualTo("gtfsynq");
    }
}
