import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/**
 * HTTP microservice wrapping the Sliding Window Counter rate limiter.
 */
public class Server {

    private static final String ALGORITHM = "sliding-window-counter";

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8000"));
        int limit = Integer.parseInt(System.getenv().getOrDefault("LIMIT", "5"));
        double windowSeconds = Double.parseDouble(System.getenv().getOrDefault("WINDOW_SECONDS", "5.0"));

        SlidingWindowCounterLimiter limiter = new SlidingWindowCounterLimiter(limit, windowSeconds);

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        server.createContext("/", exchange -> {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, "{\"error\":\"method_not_allowed\"}");
                return;
            }
            String body = String.format(
                    "{\"service\":\"%s\",\"config\":{\"limit\":%d,\"window_seconds\":%.3f},\"endpoints\":[\"GET /api/resource\",\"GET /health\",\"POST /admin/reset\"]}",
                    ALGORITHM, limit, windowSeconds
            );
            sendJson(exchange, 200, body);
        });

        server.createContext("/health", exchange ->
                sendJson(exchange, 200, String.format("{\"status\":\"ok\",\"algorithm\":\"%s\"}", ALGORITHM))
        );

        server.createContext("/api/resource", exchange -> {
            String clientId = extractClientId(exchange);
            SlidingWindowCounterLimiter.RateLimitResult result = limiter.allowRequest(clientId);

            exchange.getResponseHeaders().set("X-RateLimit-Algorithm", ALGORITHM);
            exchange.getResponseHeaders().set("X-RateLimit-Limit", String.valueOf(result.limit()));
            exchange.getResponseHeaders().set("X-RateLimit-Remaining", String.valueOf(result.remaining()));
            exchange.getResponseHeaders().set("X-RateLimit-Reset", String.valueOf(result.resetAfter()));

            if (!result.allowed()) {
                long retrySec = Math.max(1L, (long) Math.ceil(result.retryAfter()));
                exchange.getResponseHeaders().set("Retry-After", String.valueOf(retrySec));
                String body = String.format(
                        "{\"status\":\"rate_limited\",\"algorithm\":\"%s\",\"client_id\":\"%s\",\"retry_after_seconds\":%.3f,\"details\":%s}",
                        ALGORITHM, escape(clientId), result.retryAfter(), result.detailsJson()
                );
                sendJson(exchange, 429, body);
                return;
            }

            String body = String.format(
                    "{\"status\":\"allowed\",\"algorithm\":\"%s\",\"client_id\":\"%s\",\"remaining\":%d,\"details\":%s}",
                    ALGORITHM, escape(clientId), result.remaining(), result.detailsJson()
            );
            sendJson(exchange, 200, body);
        });

        server.createContext("/admin/reset", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, "{\"error\":\"method_not_allowed\"}");
                return;
            }
            limiter.reset(null);
            sendJson(exchange, 200, String.format("{\"status\":\"reset\",\"algorithm\":\"%s\"}", ALGORITHM));
        });

        server.start();
        System.out.printf("[%s] listening on port %d (limit=%d, windowSeconds=%.2fs)%n",
                ALGORITHM, port, limit, windowSeconds);
    }

    private static String extractClientId(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("X-Client-ID");
        if (header != null && !header.isBlank()) {
            return header.trim();
        }
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
