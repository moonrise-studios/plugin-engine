package gg.moonrise.engine.telemetry;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;

/**
 * Posts reports with {@link HttpURLConnection}, which unlike {@code java.net.http.HttpClient} needs no threads of its
 * own. On a virtual thread, interrupting the thread aborts the request.
 */
final class HttpTransport implements Transport {

    private static final String PATH = "/v1/reports";
    private static final int GZIP_THRESHOLD = 1024;
    private static final int MAX_MESSAGE_BYTES = 512;
    private static final Pattern LOOPBACK_V4 = Pattern.compile("127(\\.(25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}");
    private static final Pattern WRITE_KEY = Pattern.compile("[\\x21-\\x7E]{1,512}");

    private final URL url;
    private final boolean loopback;
    private final String writeKey;
    private final int timeoutMillis;

    HttpTransport(URI endpoint, String writeKey, int timeoutMillis) {
        if (!WRITE_KEY.matcher(writeKey).matches()) {
            // Do not repeat the key, exceptions end up in public logs.
            throw new IllegalArgumentException("The telemetry write key must be 1 to 512 visible ASCII characters");
        }
        this.writeKey = writeKey;
        this.timeoutMillis = timeoutMillis;
        this.loopback = isLoopback(endpoint.getHost());
        this.url = reportUrl(endpoint, loopback);
    }

    @Override
    public Response send(byte[] body) throws IOException {
        // Loopback traffic may be plain HTTP, so it must not reach a configured proxy.
        HttpURLConnection connection = (HttpURLConnection) (loopback ? url.openConnection(Proxy.NO_PROXY) : url.openConnection());
        try {
            if (connection instanceof HttpsURLConnection https) secure(https);
            connection.setRequestMethod("POST");
            // A redirect would hand the key to another address.
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setDoOutput(true);
            connection.setConnectTimeout(timeoutMillis);
            connection.setReadTimeout(timeoutMillis);
            connection.setRequestProperty("Authorization", "Bearer " + writeKey);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("User-Agent", "plugin-engine-telemetry");

            byte[] payload = body;
            if (body.length >= GZIP_THRESHOLD) {
                payload = gzip(body);
                connection.setRequestProperty("Content-Encoding", "gzip");
            }
            // Also makes the JDK check that a pooled connection is still open. Do not ask the collector to close the
            // connection instead, the JDK pools it anyway and the next report could end up on a dead one.
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(payload);
            }

            int status = connection.getResponseCode();
            if (status < 0) throw new IOException("The response is not valid HTTP");
            return new Response(status, connection.getHeaderField("Retry-After"), errorMessage(connection));
        } finally {
            connection.disconnect();
        }
    }

    private String errorMessage(HttpURLConnection connection) {
        try (InputStream error = connection.getErrorStream()) {
            if (error == null) return "";

            // One read is enough for a hint and cannot be stretched by a slow server.
            byte[] buffer = new byte[MAX_MESSAGE_BYTES];
            int length = Math.max(0, error.read(buffer));
            return new String(buffer, 0, length, StandardCharsets.UTF_8)
                    .replace(writeKey, "[write key]")
                    .replaceAll("\\p{Cntrl}+", " ")
                    .strip();
        } catch (IOException e) {
            // The status alone decides what happens next.
            return "";
        }
    }

    /**
     * Ignores relaxed JVM-wide TLS defaults that another plugin may have installed.
     */
    private static void secure(HttpsURLConnection connection) throws IOException {
        try {
            connection.setSSLSocketFactory(SSLContext.getDefault().getSocketFactory());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("TLS is not available", e);
        }
        // Only asked after the built-in host name check failed.
        connection.setHostnameVerifier((host, session) -> false);
    }

    private static byte[] gzip(byte[] body) throws IOException {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream(body.length / 2);
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(body);
        }
        return compressed.toByteArray();
    }

    private static URL reportUrl(URI endpoint, boolean loopback) {
        String scheme = endpoint.getScheme() == null ? "" : endpoint.getScheme().toLowerCase(Locale.ROOT);
        if (endpoint.getHost() == null || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null) {
            throw new IllegalArgumentException(
                    "The telemetry endpoint must be a base URL such as https://telemetry.example.com");
        }
        if (!scheme.equals("https") && !(scheme.equals("http") && loopback)) {
            throw new IllegalArgumentException("The telemetry endpoint must use https, http is for loopback only");
        }

        String path = endpoint.getRawPath() == null ? "" : endpoint.getRawPath().replaceAll("/+$", "");
        if (!path.endsWith(PATH)) path += PATH;
        try {
            return URI.create(scheme + "://" + endpoint.getRawAuthority() + path).toURL();
        } catch (IOException e) {
            throw new IllegalArgumentException("The telemetry endpoint is not a valid URL", e);
        }
    }

    private static boolean isLoopback(String host) {
        return host != null && (host.equalsIgnoreCase("localhost") || host.equals("[::1]")
                || LOOPBACK_V4.matcher(host).matches());
    }
}
