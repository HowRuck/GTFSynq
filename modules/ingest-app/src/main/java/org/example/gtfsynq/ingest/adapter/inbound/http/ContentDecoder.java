package org.example.gtfsynq.ingest.adapter.inbound.http;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipException;

/// Decodes a poll response body according to its `Content-Encoding` header.
///
/// The JDK HttpClient never decompresses responses, and the native parser reads raw protobuf
/// bytes, so decoding happens here before parsing. `gzip` (and `x-gzip`) and `deflate` are
/// supported; `deflate` is tried as a zlib wrapper first (RFC 9110) and retried as a raw
/// deflate stream, which some servers send despite the specification. `identity` and an
/// absent header pass the body through unchanged. Any other encoding fails with an
/// {@link IOException} rather than handing compressed bytes to the parser.
///
/// Decoding works on the buffered body, so a poll holds the compressed and the decoded payload
/// briefly at the same time — realtime payloads are small enough for that.
public final class ContentDecoder {

    private ContentDecoder() {}

    /// Returns the decoded body, or the body unchanged when no decoding applies.
    ///
    /// @param body the raw response body
    /// @param contentEncoding the response's Content-Encoding header value, or null
    /// @return the payload to parse
    /// @throws IOException when the body cannot be decoded or the encoding is unsupported
    public static byte[] decode(byte[] body, String contentEncoding) throws IOException {
        if (contentEncoding == null || contentEncoding.isBlank()) {
            return body;
        }
        var encoding = contentEncoding.trim().toLowerCase(Locale.ROOT);
        if (encoding.equals("identity")) {
            return body;
        }
        return switch (encoding) {
            case "gzip", "x-gzip" -> gunzip(body);
            case "deflate" -> inflate(body);
            default -> throw new IOException("unsupported Content-Encoding: " + contentEncoding);
        };
    }

    private static byte[] gunzip(byte[] body) throws IOException {
        try (var in = new GZIPInputStream(new ByteArrayInputStream(body))) {
            return in.readAllBytes();
        }
    }

    private static byte[] inflate(byte[] body) throws IOException {
        try {
            return inflateWith(body, new Inflater());
        } catch (ZipException _) {
            // Not a zlib wrapper: retry as a raw deflate stream.
            return inflateWith(body, new Inflater(true));
        }
    }

    private static byte[] inflateWith(byte[] body, Inflater inflater) throws IOException {
        try (var in = new InflaterInputStream(new ByteArrayInputStream(body), inflater)) {
            return in.readAllBytes();
        } finally {
            inflater.end();
        }
    }
}
