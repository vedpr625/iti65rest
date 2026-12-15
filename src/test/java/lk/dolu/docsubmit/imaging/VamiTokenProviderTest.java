package lk.dolu.docsubmit.imaging;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class VamiTokenProviderTest {

    private HttpServer server(AtomicInteger hits, int expiresIn, int status) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/token", ex -> {
            int n = hits.incrementAndGet();
            byte[] b = ("{\"access_token\":\"tok" + n + "\",\"expires_in\":" + expiresIn + "}").getBytes();
            ex.sendResponseHeaders(status, b.length); ex.getResponseBody().write(b); ex.close();
        });
        s.start(); return s;
    }

    @Test
    void reusesTokenUntilCloseToExpiry() throws Exception {
        AtomicInteger hits = new AtomicInteger(); HttpServer s = server(hits, 300, 200);
        try {
            VamiTokenProvider p = new VamiTokenProvider("http://127.0.0.1:" + s.getAddress().getPort() + "/token", "c", "s", "");
            assertEquals("tok1", p.bearer()); assertEquals("tok1", p.bearer());
            assertEquals(1, hits.get());
        } finally { s.stop(0); }
    }

    @Test
    void renewsWhenTokenIsAboutToExpire() throws Exception {
        AtomicInteger hits = new AtomicInteger(); HttpServer s = server(hits, 10, 200);   // shorter than the 30 s renew margin
        try {
            VamiTokenProvider p = new VamiTokenProvider("http://127.0.0.1:" + s.getAddress().getPort() + "/token", "c", "s", "");
            assertEquals("tok1", p.bearer()); assertEquals("tok2", p.bearer());
        } finally { s.stop(0); }
    }

    @Test
    void fallsBackToStaticTokenOrNone() {
        assertEquals("fixed", new VamiTokenProvider("", "", "", "fixed").bearer());
        assertNull(new VamiTokenProvider("", "", "", "").bearer());
    }

    @Test
    void identityProviderFailureDoesNotThrow() throws Exception {
        AtomicInteger hits = new AtomicInteger(); HttpServer s = server(hits, 300, 503);
        try {
            VamiTokenProvider p = new VamiTokenProvider("http://127.0.0.1:" + s.getAddress().getPort() + "/token", "c", "s", "");
            assertNull(p.bearer());
        } finally { s.stop(0); }
    }
}
