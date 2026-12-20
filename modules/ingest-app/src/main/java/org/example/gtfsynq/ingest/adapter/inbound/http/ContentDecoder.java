package org.example.gtfsynq.ingest.adapter.inbound.http;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/// Wraps a poll response stream with on-the-fly decompression according to its
/// `Content-Encoding` header, so the parser reads decompressed bytes straight from the socket
/// at constant memory.
///
/// The JDK HttpClient never decompresses responses, so the wrap happens here. `gzip` (and
/// `x-gzip`) and `deflate` are supported; `identity` and an absent header return the stream
/// unchanged. Any other encoding fails with an {@link IOException} rather than handing
/// compressed bytes to the parser.
///
/// `deflate` is ambiguous in practice: RFC 9110 means a zlib wrapper, but some servers send a
/// raw deflate stream. The first two bytes are peeked to tell them apart — a zlib stream starts
/// with a deflate CMF (low nibble 8) and a FLG whose check bits make the big-endian CMF/FLG
/// value a multiple of 31. A raw stream whose first bytes happen to mimic that header is
/// misdetected; unlike a buffered decode, a streaming wrap cannot retry after a failed read.
public final class ContentDecoder {

    /// The `Accept-Encoding` value that advertises every encoding this decoder supports, the
    /// default of `gtfsynq.http.accept-encoding` for the realtime polls and the static downloads
    /// alike. Origins that refuse requests without the header — Samtrafiken answers 406 Not
    /// Acceptable — are served by it, and an origin that compresses anyway is decoded on the fly.
    public static final String ACCEPT_ENCODING_DEFAULT = "gzip, deflate, identity";

    private ContentDecoder() {}

    /// Returns a stream that yields the decoded payload, or the body stream unchanged when no
    /// decoding applies. The returned stream must be closed by the caller; closing it closes
    /// the underlying body stream.
    ///
    /// @param body the raw response body stream
    /// @param contentEncoding the response's Content-Encoding header value, or null
    /// @return the stream to parse
    /// @throws IOException when the encoding is unsupported or the stream header is corrupt
    public static InputStream wrap(InputStream body, String contentEncoding) throws IOException {
        if (contentEncoding == null || contentEncoding.isBlank()) {
            return body;
        }
        var encoding = contentEncoding.trim().toLowerCase(Locale.ROOT);
        if (encoding.equals("identity")) {
            return body;
        }
        return switch (encoding) {
            case "gzip", "x-gzip" -> new GZIPInputStream(body);
            case "deflate" -> inflate(body);
            default -> throw new IOException("unsupported Content-Encoding: " + contentEncoding);
        };
    }

    private static InputStream inflate(InputStream body) throws IOException {
        var peek = new PushbackInputStream(body, 2);
        var header = peek.readNBytes(2);
        if (header.length < 2) {
            throw new IOException("truncated deflate stream");
        }
        peek.unread(header);

        var cmf = header[0] & 0xFF;
        var flg = header[1] & 0xFF;
        var zlibWrapper = (cmf & 0x0F) == 8 && ((cmf << 8) | flg) % 31 == 0;

        return new ReleasingInflaterInputStream(peek, zlibWrapper ? new Inflater() : new Inflater(true));
    }

    /// An InflaterInputStream that also releases the native inflater on close. The JDK only
    /// ends inflaters it created itself; an externally supplied one would leak native memory.
    private static final class ReleasingInflaterInputStream extends FilterInputStream {

        private final Inflater inflater;

        private ReleasingInflaterInputStream(InputStream in, Inflater inflater) {
            super(new InflaterInputStream(in, inflater));
            this.inflater = inflater;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                inflater.end();
            }
        }
    }
}
