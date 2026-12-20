package org.example.gtfsynq.ingest.adapter.inbound.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

class ContentDecoderTest {

    private static final byte[] PAYLOAD = "protobuf-payload".getBytes(StandardCharsets.UTF_8);

    @Test
    void passesThroughWhenNoEncodingApplies() throws IOException {
        assertSame(PAYLOAD, ContentDecoder.decode(PAYLOAD, null));
        assertSame(PAYLOAD, ContentDecoder.decode(PAYLOAD, ""));
        assertSame(PAYLOAD, ContentDecoder.decode(PAYLOAD, "  "));
        assertSame(PAYLOAD, ContentDecoder.decode(PAYLOAD, "identity"));
        assertSame(PAYLOAD, ContentDecoder.decode(PAYLOAD, "Identity"));
    }

    @Test
    void decompressesGzip() throws IOException {
        assertArrayEquals(PAYLOAD, ContentDecoder.decode(gzip(PAYLOAD), "gzip"));
        assertArrayEquals(PAYLOAD, ContentDecoder.decode(gzip(PAYLOAD), "x-gzip"));
        assertArrayEquals(PAYLOAD, ContentDecoder.decode(gzip(PAYLOAD), " GZIP "));
    }

    @Test
    void decompressesDeflateWithZlibWrapper() throws IOException {
        assertArrayEquals(PAYLOAD, ContentDecoder.decode(deflate(PAYLOAD, false), "deflate"));
    }

    @Test
    void decompressesRawDeflate() throws IOException {
        assertArrayEquals(PAYLOAD, ContentDecoder.decode(deflate(PAYLOAD, true), "deflate"));
    }

    @Test
    void rejectsUnsupportedEncodings() {
        assertThrows(IOException.class, () -> ContentDecoder.decode(PAYLOAD, "br"));
        assertThrows(IOException.class, () -> ContentDecoder.decode(PAYLOAD, "gzip, br"));
    }

    @Test
    void rejectsCorruptBodies() {
        assertThrows(IOException.class, () -> ContentDecoder.decode(PAYLOAD, "gzip"));
        assertThrows(IOException.class, () -> ContentDecoder.decode(PAYLOAD, "deflate"));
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
