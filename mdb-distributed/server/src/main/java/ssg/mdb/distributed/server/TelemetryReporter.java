package ssg.mdb.distributed.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import ssg.mdb.stat.api.StatsRegistry;
import ssg.mdb.stat.api.StatsSnapshot;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Serves a simple JSON stats endpoint on {@code /stats} using the built-in
 * {@link com.sun.net.httpserver.HttpServer}.
 *
 * <p>Example response:
 * <pre>{"timestamp":1234567890000,"counters":{"server.opsTotal":42,...}}</pre>
 */
public final class TelemetryReporter {

    private final int statsPort;
    private final StatsRegistry registry;
    private HttpServer httpServer;

    public TelemetryReporter(int statsPort, StatsRegistry registry) {
        this.statsPort = statsPort;
        this.registry = registry;
    }

    public void start() throws IOException {
        httpServer = HttpServer.create(new InetSocketAddress(statsPort), 0);
        httpServer.createContext("/stats", new StatsHttpHandler(registry));
        httpServer.createContext("/health", exchange -> {
            byte[] body = "OK".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(body); }
        });
        httpServer.start();
        System.out.println("[TelemetryReporter] Stats endpoint: http://localhost:" + statsPort + "/stats");
    }

    public void stop() {
        if (httpServer != null) httpServer.stop(0);
    }

    public int boundPort() { return statsPort; }

    // ── inner handler ────────────────────────────────────────────────────────

    private static final class StatsHttpHandler implements HttpHandler {
        private final StatsRegistry registry;

        StatsHttpHandler(StatsRegistry registry) { this.registry = registry; }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            StatsSnapshot snap = registry.snapshot();
            StringBuilder sb = new StringBuilder();
            sb.append("{\"timestamp\":").append(snap.capturedAtMs()).append(",\"counters\":{");
            boolean first = true;
            for (Map.Entry<String, Long> e : snap.counters().entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append('"').append(e.getKey()).append("\":").append(e.getValue());
            }
            sb.append("}}");

            byte[] body = sb.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(body); }
        }
    }
}
