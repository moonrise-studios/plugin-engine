package gg.moonrise.engine.telemetry;

import gg.moonrise.engine.telemetry.support.LocalCollector;
import gg.moonrise.engine.telemetry.support.LocalCollector.Request;
import gg.moonrise.engine.telemetry.support.LocalCollector.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpTransportTest {

    private static final String KEY = "test-key-123";

    private LocalCollector collector;

    @BeforeEach
    void startCollector() throws IOException {
        collector = new LocalCollector();
    }

    @AfterEach
    void stopCollector() {
        collector.close();
    }

    @Test
    void sendsSmallBodiesPlain() throws IOException {
        byte[] body = "{\"a\":\"é\"}".getBytes(StandardCharsets.UTF_8);

        assertEquals(204, transport(collector.endpoint()).send(body).status());

        Request request = collector.requests.getFirst();
        assertEquals("POST", request.method());
        assertEquals("/v1/reports", request.path());
        assertEquals("Bearer " + KEY, request.header("Authorization"));
        assertEquals("application/json", request.header("Content-Type"));
        assertNull(request.header("Content-Encoding"));
        assertArrayEquals(body, request.body());
    }

    @Test
    void compressesLargeBodies() throws IOException {
        byte[] body = "x".repeat(65_536).getBytes(StandardCharsets.UTF_8);

        transport(collector.endpoint()).send(body);

        Request request = collector.requests.getFirst();
        assertEquals("gzip", request.header("Content-Encoding"));
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(request.body()))) {
            assertArrayEquals(body, gzip.readAllBytes());
        }
    }

    @Test
    void doesNotFollowRedirects() throws IOException {
        try (LocalCollector other = new LocalCollector()) {
            for (int status : new int[]{301, 302, 303, 307, 308}) {
                collector.responses.add(new Response(status, Map.of("Location", other.endpoint() + "/v1/reports"), ""));
                assertEquals(status, transport(collector.endpoint()).send(new byte[]{'{', '}'}).status());
            }
            assertEquals(5, collector.requests.size());
            assertEquals(0, other.requests.size());
        }
    }

    @Test
    void reportsErrorsWithoutTheKey() throws IOException {
        collector.responses.add(new Response(403, Map.of("Retry-After", "7"),
                "{\"error\":\n\"" + KEY + "\"}" + "x".repeat(2000)));

        Transport.Response response = transport(collector.endpoint()).send(new byte[]{'{', '}'});

        assertEquals(403, response.status());
        assertEquals("7", response.retryAfter());
        assertTrue(response.message().startsWith("{\"error\": \"[write key]\"}"), response.message());
        assertFalse(response.message().contains(KEY));
        assertFalse(response.message().contains("\n"));
        assertEquals(1, collector.requests.size());
    }

    @Test
    void doesNotAnswerAnAuthenticationChallenge() throws IOException {
        collector.responses.add(new Response(401, Map.of("WWW-Authenticate", "Basic realm=\"x\""), "{}"));

        assertEquals(401, transport(collector.endpoint()).send(new byte[]{'{', '}'}).status());
        assertEquals(1, collector.requests.size());
    }

    @Test
    void sendsManyReportsInARow() throws IOException {
        HttpTransport transport = transport(collector.endpoint());
        for (int i = 0; i < 2000; i++) assertEquals(204, transport.send(new byte[]{'{', '}'}).status());
        assertEquals(2000, collector.requests.size());
    }

    @Test
    void keepsAPathPrefix() throws IOException {
        transport(collector.endpoint() + "/telemetry/").send(new byte[0]);
        transport(collector.endpoint() + "/v1/reports").send(new byte[0]);

        assertEquals("/telemetry/v1/reports", collector.requests.get(0).path());
        assertEquals("/v1/reports", collector.requests.get(1).path());
    }

    @Test
    @Timeout(20)
    void interruptAbortsARunningRequest() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            CompletableFuture<Exception> failure = new CompletableFuture<>();
            Thread thread = Thread.ofVirtual().start(() -> {
                try {
                    new HttpTransport(URI.create("http://127.0.0.1:" + silent.getLocalPort()), KEY, 60_000).send(new byte[0]);
                    failure.complete(null);
                } catch (IOException e) {
                    failure.complete(e);
                }
            });
            try (Socket accepted = silent.accept()) {
                accepted.getInputStream().read();
                thread.interrupt();
                assertInstanceOf(IOException.class, failure.get(5, TimeUnit.SECONDS));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://telemetry.example.com", "http://127.example.com", "http://127.0.0.1.example.com", "http://127.0.0.256",
            "http://localhost.example.com", "http://0.0.0.0", "ftp://localhost", "telemetry.example.com", "/v1/reports",
            "https://user:password@telemetry.example.com", "https://telemetry.example.com?key=1",
            "https://telemetry.example.com#x"
    })
    void refusesUnsafeEndpoints(String endpoint) {
        assertThrows(IllegalArgumentException.class, () -> transport(endpoint));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://telemetry.example.com", "HTTPS://telemetry.example.com:8443/base", "http://localhost:8080",
            "http://127.0.0.1:8080", "http://127.1.2.3", "http://[::1]:8080"
    })
    void acceptsSafeEndpoints(String endpoint) {
        transport(endpoint);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "secret key", "secret\r\nX-Injected: 1", "sécret"})
    void refusesUnusableKeysWithoutRepeatingThem(String key) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new HttpTransport(URI.create("https://telemetry.example.com"), key, 1000));
        assertFalse(e.getMessage().contains("cret"));
    }

    private static HttpTransport transport(String endpoint) {
        return new HttpTransport(URI.create(endpoint), KEY, 5000);
    }
}
