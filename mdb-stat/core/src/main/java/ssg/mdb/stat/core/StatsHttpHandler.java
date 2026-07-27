package ssg.mdb.stat.core;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import ssg.mdb.stat.api.StatsRegistry;
import ssg.mdb.stat.api.StatsSnapshot;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Simple HTTP handler that exposes statistics over HTTP.
 *
 * <ul>
 *   <li>{@code GET /stats} — returns a JSON object of all current counter values (200 OK).</li>
 *   <li>{@code GET /stats/reset} — resets all counters and returns 200 OK.</li>
 *   <li>All other paths/methods — 404 Not Found.</li>
 * </ul>
 *
 * <p>Register with an {@link com.sun.net.httpserver.HttpServer}:
 * <pre>{@code
 *   HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
 *   server.createContext("/stats", new StatsHttpHandler(registry));
 *   server.start();
 * }</pre>
 */
public final class StatsHttpHandler implements HttpHandler {

    private final StatsRegistry registry;

    public StatsHttpHandler(StatsRegistry registry) {
        if (registry == null) throw new IllegalArgumentException("registry must not be null");
        this.registry = registry;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();

        if (!"GET".equalsIgnoreCase(method)) {
            sendResponse(exchange, 404, "Not Found");
            return;
        }

        if ("/stats/reset".equals(path)) {
            registry.reset();
            sendResponse(exchange, 200, "{\"status\":\"reset\"}");
        } else if ("/stats".equals(path)) {
            StatsSnapshot snap = registry.snapshot();
            String json = toJson(snap.counters());
            sendResponse(exchange, 200, json);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private static void sendResponse(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String toJson(Map<String, Long> counters) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Long> entry : counters.entrySet()) {
            if (!first) sb.append(",");
            sb.append("\"").append(entry.getKey()).append("\":").append(entry.getValue());
            first = false;
        }
        sb.append("}");
        return sb.toString();
    }
}
