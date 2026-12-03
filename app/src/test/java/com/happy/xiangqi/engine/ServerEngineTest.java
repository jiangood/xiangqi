package com.happy.xiangqi.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Exercises the server response parser against a local HTTP stub, so the protocol the Android
 * client speaks is pinned the same way the UCI parser is.
 *
 * <p>The stub is a plain {@link ServerSocket} rather than {@code com.sun.net.httpserver}: the
 * unit tests compile against Android's {@code android.jar}, which does not ship the JDK's
 * {@code jdk.httpserver} module.
 */
public class ServerEngineTest {

    private static final String START =
            "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1";

    private StubServer server;

    @After
    public void stopServer() {
        if (server != null) {
            server.close();
            server = null;
        }
    }

    @Test
    public void readsBestMoveScoreAndCandidates() throws Exception {
        Position pos = new Position();
        assertTrue(pos.setFen(START));
        int move = pos.legalMoves()[0];
        String uci = uci(move);

        String body = "{\"engine\":\"服务端 Pikafish test\",\"depth\":19,\"nodes\":123456,"
                + "\"timeMs\":321,\"bestmove\":\"" + uci + "\",\"noLegalMoves\":false,"
                + "\"lines\":[{\"multipv\":1,\"depth\":19,\"scoreCp\":27,\"mateIn\":null,"
                + "\"pv\":[\"" + uci + "\"]}]}";
        String endpoint = serve(200, body);

        Analysis analysis = ServerEngine.analyse(endpoint, START, 19, 1);

        assertTrue(analysis.fromServer);
        assertFalse(analysis.noLegalMoves);
        assertNotNull(analysis.best);
        assertEquals(uci, analysis.best.uci);
        assertEquals(move, analysis.best.move);
        assertEquals(Integer.valueOf(27), analysis.best.scoreCp);
        assertEquals(1, analysis.candidates.size());
        assertEquals(19, analysis.depth);
        assertEquals(123456, analysis.nodes);
        assertEquals(321, analysis.elapsedMs);
        assertTrue(analysis.engineName.contains("服务端"));
        assertFalse(analysis.best.chinese.isEmpty());
    }

    @Test
    public void sendsFenAndDepth() throws Exception {
        Position pos = new Position();
        pos.setFen(START);
        String uci = uci(pos.legalMoves()[0]);
        String body = "{\"engine\":\"x\",\"bestmove\":\"" + uci + "\",\"lines\":[]}";

        String[] seen = new String[1];
        server = new StubServer(200, body, seen);
        ServerEngine.analyse(server.endpoint(), START, 12, 1);
        server.await();

        assertTrue(seen[0].contains("\"fen\""));
        assertTrue(seen[0].contains(START));
        assertTrue(seen[0].contains("\"depth\":12"));
    }

    @Test
    public void rejectsIllegalBestMoveSoCallerFallsBack() throws Exception {
        String body = "{\"bestmove\":\"a0b1\",\"lines\":[]}";
        try {
            ServerEngine.parse(START, new JSONObject(body), 10);
            fail("an illegal move must not become an Analysis");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("不合法"));
        }
    }

    @Test
    public void reportsNoLegalMovesWithoutInventingOne() throws Exception {
        String body = "{\"noLegalMoves\":true,\"bestmove\":\"(none)\",\"lines\":[]}";
        Analysis analysis = ServerEngine.parse(START, new JSONObject(body), 10);
        assertNull(analysis.best);
        assertTrue(analysis.noLegalMoves);
        assertTrue(analysis.candidates.isEmpty());
        assertEquals(10L, analysis.serverRoundTripMs);
    }

    @Test
    public void emptyAnswerIsAnError() throws Exception {
        try {
            ServerEngine.parse(START, new JSONObject("{\"lines\":[]}"), 10);
            fail("an answer with no move and no noLegalMoves flag is unusable");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("没有返回"));
        }
    }

    @Test
    public void httpErrorIsRejected() throws Exception {
        String endpoint = serve(503, "{\"error\":\"engine down\"}");
        try {
            ServerEngine.analyse(endpoint, START, 16, 1);
            fail("HTTP 503 must throw so the router can fall back");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("HTTP 503"));
        }
    }

    @Test
    public void aBareHostAndPortGetsTheAnalysePath() {
        assertEquals("http://192.168.1.10:8765/analyse",
                ServerEngine.resolveEndpoint("192.168.1.10:8765"));
        assertEquals("http://192.168.1.10:8765/analyse",
                ServerEngine.resolveEndpoint("  http://192.168.1.10:8765/  "));
        assertEquals("https://example.com/analyse",
                ServerEngine.resolveEndpoint("https://example.com"));
    }

    @Test
    public void aFullUrlIsLeftAlone() {
        assertEquals("http://192.168.1.10:8765/analyse",
                ServerEngine.resolveEndpoint("http://192.168.1.10:8765/analyse"));
        assertEquals("https://example.com/xiangqi/analyse",
                ServerEngine.resolveEndpoint("https://example.com/xiangqi/analyse"));
    }

    @Test
    public void sendsServerThreadCountWhenConfigured() throws Exception {
        Position pos = new Position();
        pos.setFen(START);
        String uci = uci(pos.legalMoves()[0]);
        String body = "{\"engine\":\"x\",\"bestmove\":\"" + uci + "\",\"lines\":[]}";

        String[] seen = new String[1];
        server = new StubServer(200, body, seen);
        ServerEngine.analyse(server.endpoint(), START, 12, 1, 3);
        server.await();

        assertTrue(seen[0].contains("\"threads\":3"));
    }

    @Test
    public void omitsThreadsWhenAuto() throws Exception {
        Position pos = new Position();
        pos.setFen(START);
        String uci = uci(pos.legalMoves()[0]);
        String body = "{\"engine\":\"x\",\"bestmove\":\"" + uci + "\",\"lines\":[]}";

        String[] seen = new String[1];
        server = new StubServer(200, body, seen);
        ServerEngine.analyse(server.endpoint(), START, 12, 1, 0);
        server.await();

        assertFalse(seen[0].contains("\"threads\""));
    }

    @Test
    public void warmupUsesTheSameBaseAsAnalyse() {
        assertEquals("http://192.168.1.10:8765/warmup",
                ServerEngine.resolveWarmup("192.168.1.10:8765"));
        assertEquals("http://192.168.1.10:8765/warmup",
                ServerEngine.resolveWarmup("  http://192.168.1.10:8765/  "));
        assertEquals("http://192.168.1.10:8765/warmup",
                ServerEngine.resolveWarmup("http://192.168.1.10:8765/analyse"));
        assertEquals("https://example.com/xiangqi/warmup",
                ServerEngine.resolveWarmup("https://example.com/xiangqi/analyse"));
    }

    @Test
    public void warmUpAcceptsAReadyServer() throws Exception {
        server = new StubServer(200, "{\"ok\":true,\"state\":\"ready\"}", null);
        ServerEngine.warmUp(server.baseEndpoint());
    }

    @Test
    public void warmUpSendsTheServerThreadCount() throws Exception {
        String[] seen = new String[1];
        server = new StubServer(200, "{\"ok\":true,\"state\":\"ready\"}", seen);
        ServerEngine.warmUp(server.baseEndpoint(), 5);
        server.await();
        assertTrue(seen[0].contains("\"threads\":5"));
    }

    @Test
    public void warmUpFailureIsReported() throws Exception {
        server = new StubServer(503, "{\"error\":\"cannot start\"}", null);
        try {
            ServerEngine.warmUp(server.baseEndpoint());
            fail("HTTP 503 must throw so the caller can log it");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("HTTP 503"));
        }
    }

    @Test
    public void aBareAddressWorksEndToEnd() throws Exception {
        Position pos = new Position();
        pos.setFen(START);
        String uci = uci(pos.legalMoves()[0]);
        String body = "{\"engine\":\"x\",\"bestmove\":\"" + uci + "\",\"lines\":[]}";
        server = new StubServer(200, body, null);

        Analysis analysis = ServerEngine.analyse(server.baseEndpoint(), START, 12, 1);

        assertEquals(uci, analysis.best.uci);
        assertTrue(analysis.fromServer);
    }

    /**
     * The settings dialog's test button runs a real search on the opening position, so it fails
     * for the same reasons a capture would (bad URL, blocked network, broken engine) and passes
     * only when the whole path works.
     */
    @Test
    public void probeSearchesTheOpeningPosition() throws Exception {
        Position pos = new Position();
        pos.setFen(START);
        String uci = uci(pos.legalMoves()[0]);
        String body = "{\"engine\":\"Pikafish probe\",\"depth\":12,\"bestmove\":\"" + uci
                + "\",\"lines\":[]}";
        String[] seen = new String[1];
        server = new StubServer(200, body, seen);

        Analysis analysis = ServerEngine.probe(server.baseEndpoint(), 2);

        server.await();
        assertTrue(seen[0].contains("\"fen\":\"" + START + "\""));
        assertTrue(seen[0].contains("\"depth\":" + ServerEngine.PROBE_DEPTH));
        assertTrue(seen[0].contains("\"threads\":2"));
        assertEquals(uci, analysis.best.uci);
    }

    /** A typo must reach the dialog as a message, not as a silent "connected". */
    @Test
    public void probeReportsAMalformedAddress() {
        try {
            ServerEngine.probe("http://[127.0.0.1]:9/analyse", 0);
            fail("a bracketed IPv4 address cannot be opened and must be reported");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("服务端引擎不可用"));
        }
    }

    private String serve(int status, String body) throws IOException {
        server = new StubServer(status, body, null);
        return server.endpoint();
    }

    private static String uci(int move) {
        int from = Move.from(move);
        int to = Move.to(move);
        return "" + (char) ('a' + from % 9) + (9 - from / 9)
                + (char) ('a' + to % 9) + (9 - to / 9);
    }

    /** One-request HTTP stub; only what HttpURLConnection needs to see a status and a body. */
    private static final class StubServer {

        private static final Pattern CONTENT_LENGTH =
                Pattern.compile("(?i)content-length:\\s*(\\d+)");

        private final ServerSocket socket;
        private final Thread thread;

        StubServer(int status, String body, String[] seen) throws IOException {
            socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> handle(status, body, seen), "server-stub");
            thread.setDaemon(true);
            thread.start();
        }

        String endpoint() {
            return "http://127.0.0.1:" + socket.getLocalPort() + "/analyse";
        }

        /** Scheme and path omitted, the way the settings field is usually filled in. */
        String baseEndpoint() {
            return "127.0.0.1:" + socket.getLocalPort();
        }

        void await() throws InterruptedException {
            thread.join(5_000);
        }

        void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            try {
                thread.join(1_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void handle(int status, String body, String[] seen) {
            try (Socket client = socket.accept()) {
                String request = readRequest(client.getInputStream());
                if (seen != null) {
                    seen[0] = request;
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                String head = "HTTP/1.1 " + status + " Stub\r\n"
                        + "Content-Type: application/json; charset=utf-8\r\n"
                        + "Content-Length: " + bytes.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                try (OutputStream out = client.getOutputStream()) {
                    out.write(head.getBytes(StandardCharsets.ISO_8859_1));
                    out.write(bytes);
                    out.flush();
                }
            } catch (IOException ignored) {
                // The test closes the socket early on failure; that is not itself a test failure.
            }
        }

        private static String readRequest(InputStream in) throws IOException {
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int matched = 0;
            while (matched < 4) {
                int b = in.read();
                if (b < 0) {
                    break;
                }
                head.write(b);
                if (b == '\r') {
                    matched = matched == 2 ? 3 : 1;
                } else if (b == '\n') {
                    matched = matched == 1 ? 2 : (matched == 3 ? 4 : 0);
                } else {
                    matched = 0;
                }
            }
            String headers = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
            int length = 0;
            Matcher matcher = CONTENT_LENGTH.matcher(headers);
            if (matcher.find()) {
                length = Integer.parseInt(matcher.group(1));
            }
            byte[] body = new byte[length];
            int offset = 0;
            while (offset < length) {
                int n = in.read(body, offset, length - offset);
                if (n < 0) {
                    break;
                }
                offset += n;
            }
            return new String(body, 0, offset, StandardCharsets.UTF_8);
        }
    }
}
