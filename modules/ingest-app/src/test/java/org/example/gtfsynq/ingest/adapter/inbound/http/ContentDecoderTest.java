package org.example.gtfsynq.ingest.adapter.inbound.http;

import static org.assertj.core.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

class ContentDecoderTest {

    private static final byte[] PAYLOAD = "protobuf-payload".getBytes(StandardCharsets.UTF_8);

    @Test
    void passesThroughWhenNoEncodingApplies() throws IOException {
        InputStream raw = new ByteArrayInputStream(PAYLOAD);
        assertThat(ContentDecoder.wrap(raw, null)).isSameAs(raw);
        assertThat(ContentDecoder.wrap(raw, "")).isSameAs(raw);
        assertThat(ContentDecoder.wrap(raw, "  ")).isSameAs(raw);
        assertThat(ContentDecoder.wrap(raw, "identity")).isSameAs(raw);
        assertThat(ContentDecoder.wrap(raw, "Identity")).isSameAs(raw);
    }

    @Test
    void decompressesGzip() throws IOException {
        assertThat(read(wrap(gzip(PAYLOAD), "gzip"))).containsExactly(PAYLOAD);
        assertThat(read(wrap(gzip(PAYLOAD), "x-gzip"))).containsExactly(PAYLOAD);
        assertThat(read(wrap(gzip(PAYLOAD), " GZIP "))).containsExactly(PAYLOAD);
    }

    @Test
    void decompressesDeflateWithZlibWrapper() throws IOException {
        assertThat(read(wrap(deflate(PAYLOAD, false), "deflate"))).containsExactly(PAYLOAD);
    }

    @Test
    void decompressesRawDeflate() throws IOException {
        assertThat(read(wrap(deflate(PAYLOAD, true), "deflate"))).containsExactly(PAYLOAD);
    }

    @Test
    void rejectsUnsupportedEncodings() {
        assertThatThrownBy(() -> ContentDecoder.wrap(new ByteArrayInputStream(PAYLOAD), "br"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> ContentDecoder.wrap(new ByteArrayInputStream(PAYLOAD), "gzip, br"))
                .isInstanceOf(IOException.class);
    }

    @Test
    void rejectsCorruptBodies() {
        // GZIPInputStream reads the header eagerly and rejects a non-gzip body.
        assertThatThrownBy(() -> ContentDecoder.wrap(new ByteArrayInputStream(PAYLOAD), "gzip"))
                .isInstanceOf(IOException.class);
        // A zlib-looking header followed by garbage fails when the stream is read.
        var corrupt = new byte[] {(byte) 0x78, (byte) 0x9C, 1, 2, 3, 4};
        assertThatThrownBy(() -> read(wrap(corrupt, "deflate"))).isInstanceOf(IOException.class);
    }

    @Test
    void rejectsTruncatedDeflateHeader() {
        assertThatThrownBy(() -> ContentDecoder.wrap(new ByteArrayInputStream(new byte[] {0x78}), "deflate"))
                .isInstanceOf(IOException.class);
    }

    private static InputStream wrap(byte[] body, String encoding) throws IOException {
        return ContentDecoder.wrap(new ByteArrayInputStream(body), encoding);
    }

    private static byte[] read(InputStream in) throws IOException {
        try (in) {
            return in.readAllBytes();
        }
    }

    private static byte[] gzip(byte[] data) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var gz = new GZIPOutputStream(out)) {
            gz.write(data);
        }
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data, boolean raw) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var df = new DeflaterOutputStream(out, new Deflater(Deflater.DEFAULT_COMPRESSION, raw))) {
            df.write(data);
        }
        return out.toByteArray();
    }
}
