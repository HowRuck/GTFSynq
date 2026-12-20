package org.example.gtfsynq.ingest.adapter.inbound.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
        assertSame(raw, ContentDecoder.wrap(raw, null));
        assertSame(raw, ContentDecoder.wrap(raw, ""));
        assertSame(raw, ContentDecoder.wrap(raw, "  "));
        assertSame(raw, ContentDecoder.wrap(raw, "identity"));
        assertSame(raw, ContentDecoder.wrap(raw, "Identity"));
    }

    @Test
    void decompressesGzip() throws IOException {
        assertArrayEquals(PAYLOAD, read(wrap(gzip(PAYLOAD), "gzip")));
        assertArrayEquals(PAYLOAD, read(wrap(gzip(PAYLOAD), "x-gzip")));
        assertArrayEquals(PAYLOAD, read(wrap(gzip(PAYLOAD), " GZIP ")));
    }

    @Test
    void decompressesDeflateWithZlibWrapper() throws IOException {
        assertArrayEquals(PAYLOAD, read(wrap(deflate(PAYLOAD, false), "deflate")));
    }

    @Test
    void decompressesRawDeflate() throws IOException {
        assertArrayEquals(PAYLOAD, read(wrap(deflate(PAYLOAD, true), "deflate")));
    }

    @Test
    void rejectsUnsupportedEncodings() {
        assertThrows(IOException.class, () -> ContentDecoder.wrap(new ByteArrayInputStream(PAYLOAD), "br"));
        assertThrows(IOException.class, () -> ContentDecoder.wrap(new ByteArrayInputStream(PAYLOAD), "gzip, br"));
    }

    @Test
    void rejectsCorruptBodies() {
        // GZIPInputStream reads the header eagerly and rejects a non-gzip body.
        assertThrows(IOException.class, () -> ContentDecoder.wrap(new ByteArrayInputStream(PAYLOAD), "gzip"));
        // A zlib-looking header followed by garbage fails when the stream is read.
        var corrupt = new byte[] {(byte) 0x78, (byte) 0x9C, 1, 2, 3, 4};
        assertThrows(IOException.class, () -> read(wrap(corrupt, "deflate")));
    }

    @Test
    void rejectsTruncatedDeflateHeader() {
        assertThrows(
                IOException.class, () -> ContentDecoder.wrap(new ByteArrayInputStream(new byte[] {0x78}), "deflate"));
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
