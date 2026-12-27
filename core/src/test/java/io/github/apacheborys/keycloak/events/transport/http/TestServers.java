package io.github.apacheborys.keycloak.events.transport.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/** Local servers for the transport tests, on the loopback address. */
final class TestServers {

    static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final char[] PASSWORD = "test-only".toCharArray();

    /** What a test server received. */
    record Received(String method, String uri, Map<String, List<String>> headers, String body) {
        String header(String name) {
            return headers.entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase(name))
                    .map(e -> e.getValue().get(0))
                    .findFirst()
                    .orElse(null);
        }
    }

    /** The answer a test server gives: status and headers. */
    record Answer(int status, Map<String, String> headers) {
        static Answer of(int status) {
            return new Answer(status, Map.of());
        }
    }

    /** An HTTP or HTTPS server that records each request and answers as told. */
    static final class Recorder implements AutoCloseable {
        final List<Received> received = new CopyOnWriteArrayList<>();
        private final HttpServer server;

        Recorder(boolean https, Function<Received, Answer> answer) throws Exception {
            server =
                    https
                            ? HttpsServer.create(new InetSocketAddress(LOOPBACK, 0), 0)
                            : HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
            if (https) {
                ((HttpsServer) server).setHttpsConfigurator(new HttpsConfigurator(serverContext()));
            }
            server.createContext("/", exchange -> handle(exchange, answer));
            server.start();
        }

        private void handle(HttpExchange exchange, Function<Received, Answer> answer)
                throws IOException {
            Received r;
            try (InputStream in = exchange.getRequestBody()) {
                r =
                        new Received(
                                exchange.getRequestMethod(),
                                exchange.getRequestURI().toString(),
                                Map.copyOf(exchange.getRequestHeaders()),
                                new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            received.add(r);
            Answer a = answer.apply(r);
            a.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
            byte[] body = "a body the transport must not keep".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(a.status(), body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }

        int port() {
            return server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    /** Accepts connections and writes fixed bytes after a delay, then closes. */
    static final class Raw implements AutoCloseable {
        private final ServerSocket socket;
        private final Thread thread;

        Raw(byte[] reply, long delayMs) throws IOException {
            socket = new ServerSocket(0, 10, LOOPBACK);
            thread =
                    new Thread(
                            () -> {
                                while (!socket.isClosed()) {
                                    try (Socket s = socket.accept()) {
                                        readRequest(s.getInputStream());
                                        Thread.sleep(delayMs);
                                        s.getOutputStream().write(reply);
                                        s.getOutputStream().flush();
                                    } catch (IOException | InterruptedException e) {
                                        return;
                                    }
                                }
                            });
            thread.setDaemon(true);
            thread.start();
        }

        /** Reads the request head and body, so the reply never races the client's write. */
        private static void readRequest(InputStream in) throws IOException {
            StringBuilder head = new StringBuilder();
            int b;
            while ((b = in.read()) != -1) {
                head.append((char) b);
                if (head.length() >= 4 && head.lastIndexOf("\r\n\r\n") == head.length() - 4) {
                    break;
                }
            }
            for (String line : head.toString().split("\r\n")) {
                if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                    in.readNBytes(Integer.parseInt(line.substring(15).trim()));
                }
            }
        }

        int port() {
            return socket.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            socket.close();
            thread.interrupt();
        }
    }

    static KeyStore keyStore() throws IOException, GeneralSecurityException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = TestServers.class.getResourceAsStream("/http/hooks-test.p12")) {
            store.load(in, PASSWORD);
        }
        return store;
    }

    private static SSLContext serverContext() throws IOException, GeneralSecurityException {
        KeyManagerFactory keys =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore(), PASSWORD);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        return context;
    }

    /** A client socket factory that trusts the test certificate for {@code hooks.test}. */
    static SSLSocketFactory trustingClient() throws IOException, GeneralSecurityException {
        TrustManagerFactory trust =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keyStore());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context.getSocketFactory();
    }

    private TestServers() {}
}
