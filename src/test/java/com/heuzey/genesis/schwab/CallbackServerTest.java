package com.heuzey.genesis.schwab;

import org.junit.jupiter.api.Test;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.URI;
import java.security.cert.X509Certificate;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class CallbackServerTest {

    @Test
    void ignoresForgedAnswersAndAcceptsTheRealOne() throws Exception {
        try (CallbackServer server = new CallbackServer(0, "good")) {
            get(server.port(), "/favicon.ico");
            get(server.port(), "/?code=forged&state=bad");
            assertFalse(server.code().isDone());
            get(server.port(), "/?code=C0.real%40&session=1&state=good");
            assertEquals("C0.real@", server.code().get(5, TimeUnit.SECONDS));
        }
    }

    private static void get(int port, String path) throws Exception {
        // Plays the browser after its certificate warning has been accepted.
        SSLContext trusting = SSLContext.getInstance("TLS");
        trusting.init(null, new TrustManager[]{new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String type) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String type) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }}, null);
        HttpsURLConnection c = (HttpsURLConnection) URI.create("https://127.0.0.1:" + port + path).toURL().openConnection();
        c.setSSLSocketFactory(trusting.getSocketFactory());
        assertEquals(200, c.getResponseCode());
    }
}
