package org.example.gtfsynq.ui.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPOutputStream;

/// Gzip + base64 codec for push payloads sent through Vaadin's SSE channel.
///
/// Vaadin's push protocol serialises every property update as a JSON string inside the SSE
/// event, so binary data cannot be sent raw — it must be text-encoded. Gzip compresses the
/// marker JSON (which is highly repetitive: shared labels, similar coordinates, structured
/// tuples) by typically 70-85%, and base64 adds back 33%. The net wire reduction is ~60-75%
/// compared to raw JSON.
///
/// The compressed form is detectable on the client by the base64 prefix {@code H4sI}, which
/// is the encoding of the gzip magic bytes {@code 0x1f 0x8b}. Payloads that do not start with
/// this prefix are treated as raw JSON, so the client handles both formats during rollout.
///
/// Compression runs off the UI thread, where the JSON is built, so the UI thread only ever
/// handles the already-compressed string.
public final class PayloadCodec {

    /// Base64 prefix of the gzip magic bytes {@code 0x1f 0x8b}. Used by the client to detect
    /// compressed payloads.
    public static final String GZIP_BASE64_PREFIX = "H4sI";

    /// Below this JSON length, gzip + base64 produces a larger payload than the raw JSON
    /// (gzip header ~20 bytes + base64 +33% outweigh the compression saving). Small payloads
    /// are sent uncompressed.
    private static final int COMPRESSION_THRESHOLD = 1024;

    private PayloadCodec() {}

    /// Compresses and base64-encodes a JSON payload, or returns it unchanged when it is small
    /// enough that compression would not help.
    ///
    /// @param json the raw JSON payload
    /// @return base64-encoded gzip data (prefixed with {@code H4sI}), or the original JSON
    public static String encode(String json) {
        if (json == null || json.length() < COMPRESSION_THRESHOLD) {
            return json;
        }
        try {
            var buffer = new ByteArrayOutputStream(json.length() / 4);
            try (var gzip = new GZIPOutputStream(buffer)) {
                gzip.write(json.getBytes(StandardCharsets.UTF_8));
            }
            return Base64.getEncoder().encodeToString(buffer.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to compress push payload", e);
        }
    }

    /// Whether an encoded payload is gzip-compressed (detectable by the base64 prefix).
    public static boolean isCompressed(String payload) {
        return payload != null && payload.startsWith(GZIP_BASE64_PREFIX);
    }
}
