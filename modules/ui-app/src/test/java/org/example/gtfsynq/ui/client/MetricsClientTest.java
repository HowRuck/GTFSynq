package org.example.gtfsynq.ui.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

        assertEquals(2, series.size());
        assertEquals("success", series.get(0).name());
        assertEquals(2, series.get(0).points().size());
        assertEquals(
                Instant.ofEpochSecond(1700000060), series.get(0).points().get(1).timestamp());
        assertEquals(2.0, series.get(0).points().get(1).value());
        assertEquals("up", series.get(1).name());
    }

    @Test
    void skipsValuesThatAreNotNumbers() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"result":"valid"},"values":[[1700000000,"NaN"],[1700000060,"3"]]}
            ]}}
            """);

        assertEquals(1, series.get(0).points().size());
        assertEquals(3.0, series.get(0).points().get(0).value());
    }

    @Test
    void reportsAQueryError() {
        var failure = assertThrows(
                MetricsException.class, () -> MetricsClient.parse("{\"status\":\"error\",\"error\":\"bad query\"}"));

        assertTrue(failure.getMessage().contains("bad query"));
    }

    @Test
    void namesASeriesAfterItsTypeLabel() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"type":"stop_times"},"values":[[1700000000,"12"]]}
            ]}}
            """);

        assertEquals("stop_times", series.get(0).name());
    }

    @Test
    void namesASeriesAfterItsStageLabel() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"stage":"after_stream"},"values":[[1700000000,"12"]]}
            ]}}
            """);

        assertEquals("after_stream", series.get(0).name());
    }

    @Test
    void parsesAnInstantReply() {
        var series = MetricsClient.parseInstant("""
            {"status":"success","data":{"resultType":"vector","result":[
              {"metric":{"stage":"raw"},"value":[1700000000,"1200"]},
              {"metric":{"stage":"after_stream"},"value":[1700000000,"1104"]}
            ]}}
            """);

        assertEquals(2, series.size());
        assertEquals("raw", series.get(0).name());
        assertEquals(1, series.get(0).points().size());
        assertEquals(
                Instant.ofEpochSecond(1700000000), series.get(0).points().get(0).timestamp());
        assertEquals(1200.0, series.get(0).points().get(0).value());
        assertEquals("after_stream", series.get(1).name());
        assertEquals(1104.0, series.get(1).points().get(0).value());
    }

    @Test
    void asksForTheInstantItWasGiven() {
        var uri = MetricsClient.instantUri("http://localhost:8428/", "sum(up)", Instant.ofEpochSecond(1700003600));

        assertEquals("/api/v1/query", uri.getPath(), "a trailing slash on the configured URL is not doubled");
        assertEquals(
                "sum(up)",
                URLDecoder.decode(uri.getQuery().split("&")[0].substring("query=".length()), StandardCharsets.UTF_8));
        assertTrue(uri.getQuery().contains("time=1700003600"), "the query is evaluated at the instant it was given");
    }

    @Test
    void asksForTheWindowItWasGiven() {
        var window = new MetricWindow(Instant.ofEpochSecond(1700000000), Instant.ofEpochSecond(1700003600));

        var uri = MetricsClient.rangeUri("http://localhost:8428/", "sum(up)", window);

        assertEquals("/api/v1/query_range", uri.getPath(), "a trailing slash on the configured URL is not doubled");
        assertEquals(
                "sum(up)",
                URLDecoder.decode(uri.getQuery().split("&")[0].substring("query=".length()), StandardCharsets.UTF_8));
        assertTrue(uri.getQuery().contains("start=1700000000"), "the query covers the window's start");
        assertTrue(uri.getQuery().contains("end=1700003600"), "and ends at its end");
        assertTrue(uri.getQuery().contains("step=" + window.step().toSeconds()), "the step comes from the window");
    }

    @Test
    void namesASeriesWithoutGroupingLabelsAfterItsMetric() {
        var series = MetricsClient.parse("""
            {"status":"success","data":{"resultType":"matrix","result":[
              {"metric":{"__name__":"kafka_consumergroup_lag"},"values":[[1700000000,"4"]]}
            ]}}
            """);

        assertEquals("kafka_consumergroup_lag", series.get(0).name());
    }
}
