package gg.moonrise.engine.telemetry;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Another plugin has relaxed the JVM-wide TLS defaults. The client must still check the certificate and the host name.
 */
class HttpTransportTlsTest {

    private static final char[] PASSWORD = "changeit".toCharArray();

    @TempDir
    Path directory;

    private final AtomicInteger requests = new AtomicInteger();
    private SSLContext originalContext;
    private SSLSocketFactory originalFactory;
    private HostnameVerifier originalVerifier;

    @BeforeEach
    void rememberDefaults() throws Exception {
        originalContext = SSLContext.getDefault();
        originalFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
        originalVerifier = HttpsURLConnection.getDefaultHostnameVerifier();
    }

    @AfterEach
    void restoreDefaults() {
        SSLContext.setDefault(originalContext);
        HttpsURLConnection.setDefaultSSLSocketFactory(originalFactory);
        HttpsURLConnection.setDefaultHostnameVerifier(originalVerifier);
    }

    @Test
    void acceptsATrustedCertificate() throws Exception {
        SSLContext context = certificate("ip:127.0.0.1");
        SSLContext.setDefault(context);
        assertEquals(204, send(context));
    }

    @Test
    void refusesAnUntrustedCertificate() throws Exception {
        SSLContext context = certificate("ip:127.0.0.1");
        relaxDefaults(context);
        assertThrows(IOException.class, () -> send(context));
        assertEquals(0, requests.get());
    }

    @Test
    void refusesACertificateOfAnotherHost() throws Exception {
        SSLContext context = certificate("dns:other.example.com");
        SSLContext.setDefault(context);
        relaxDefaults(context);
        assertThrows(IOException.class, () -> send(context));
        assertEquals(0, requests.get());
    }

    private static void relaxDefaults(SSLContext context) {
        HttpsURLConnection.setDefaultSSLSocketFactory(context.getSocketFactory());
        HttpsURLConnection.setDefaultHostnameVerifier((host, session) -> true);
    }

    private int send(SSLContext context) throws IOException {
        HttpsServer server = HttpsServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(204, -1);
            }
        });
        server.start();
        try {
            URI endpoint = URI.create("https://127.0.0.1:" + server.getAddress().getPort());
            return new HttpTransport(endpoint, "test", 5000).send(new byte[]{'{', '}'}).status();
        } finally {
            server.stop(0);
        }
    }

    /** Returns a context that presents, and trusts, a new self-signed certificate. */
    private SSLContext certificate(String subject) throws Exception {
        Path file = directory.resolve("certificate.p12");
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "test", "-keyalg", "EC", "-dname", "CN=test", "-ext", "SAN=" + subject,
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", new String(PASSWORD))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertEquals(0, keytool.waitFor());

        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, PASSWORD);
        }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, PASSWORD);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }
}
