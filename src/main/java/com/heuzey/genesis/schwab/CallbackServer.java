package com.heuzey.genesis.schwab;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Catches Schwab's redirect on this Mac only. The certificate is made fresh for each login and
 * deleted at once, so the browser warns about it. That warning is expected.
 */
public final class CallbackServer implements AutoCloseable {

    private final HttpsServer server;
    private final CompletableFuture<String> code = new CompletableFuture<>();

    public CallbackServer(int port, String expectedState) throws Exception {
        server = HttpsServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(selfSigned()));
        server.createContext("/", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            String page = "Nothing to do here.";
            if (query != null && (query.contains("code=") || query.contains("error="))) {
                try {
                    code.complete(SchwabAuth.codeFrom("?" + query, expectedState));
                    page = "Genesis received the login. You can close this tab.";
                } catch (IOException e) {
                    // Keep waiting: a stray or forged request must not end the login.
                    page = "Genesis could not use this login answer. Check the terminal and try again.";
                }
            }
            byte[] body = page.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public CompletableFuture<String> code() {
        return code;
    }

    @Override
    public void close() {
        server.stop(1);
    }

    private static SSLContext selfSigned() throws Exception {
        Path dir = Files.createTempDirectory("genesis-login");
        Path file = dir.resolve("callback.p12");
        String password = SchwabAuth.newState();
        try {
            ProcessBuilder keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                    "-genkeypair", "-alias", "genesis", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
                    "-dname", "CN=127.0.0.1", "-ext", "SAN=ip:127.0.0.1", "-storetype", "PKCS12",
                    "-keystore", file.toString(), "-storepass:env", "GENESIS_STORE")
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            keytool.environment().put("GENESIS_STORE", password);
            Process p = keytool.start();
            if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
                throw new IOException("Could not create the local login certificate");
            }
            KeyStore store = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(file)) {
                store.load(in, password.toCharArray());
            }
            KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, password.toCharArray());
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keys.getKeyManagers(), null, null);
            return context;
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }
}
