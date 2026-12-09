import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * End-to-end Java integration test runner for all 5 Dockerized rate-limiter services.
 * Uses only the standard JDK 21 HttpClient (no external dependencies).
 *
 * Usage:
 *   docker compose up -d --build
 *   java tests/LiveServicesTest.java
 */
public class LiveServicesTest {

    private record ServiceTarget(String name, String baseUrl, long recoveryWaitMs) {}

    private record ServiceResult(
            String name,
            int burst200,
            int burst429,
            boolean isolated,
            double recoveredAfterSec,
            String retryAfterHeader
    ) {}

    private static final List<ServiceTarget> SERVICES = List.of(
            new ServiceTarget("token-bucket", "http://localhost:8001", 1200),
            new ServiceTarget("leaky-bucket", "http://localhost:8002", 1200),
            new ServiceTarget("fixed-window-counter", "http://localhost:8003", 5200),
            new ServiceTarget("sliding-window-log", "http://localhost:8004", 5200),
            new ServiceTarget("sliding-window-counter", "http://localhost:8005", 5200)
    );

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public static void main(String[] args) {
        System.out.println("Running live Java integration tests against all 5 Docker services...\n");
        List<ServiceResult> results = new ArrayList<>();
        boolean failed = false;

        for (ServiceTarget svc : SERVICES) {
            System.out.printf("  -> Testing %-24s (%s) ... ", svc.name(), svc.baseUrl());
            try {
                ServiceResult res = verifyService(svc);
                results.add(res);
                System.out.println("PASS");
            } catch (Exception e) {
                failed = true;
                System.out.println("FAIL (" + e.getMessage() + ")");
            }
        }

        System.out.println("\n" + "=".repeat(86));
        System.out.printf("%-24s | %-9s | %-9s | %-8s | %-10s | %-11s%n",
                "Algorithm", "Burst 200", "Burst 429", "Isolated", "Recovered", "Retry-After");
        System.out.println("-".repeat(86));
        for (ServiceResult r : results) {
            System.out.printf("%-24s | %-9d | %-9d | %-8s | %-10s | %-11s%n",
                    r.name(),
                    r.burst200(),
                    r.burst429(),
                    r.isolated(),
                    String.format("%.1fs", r.recoveredAfterSec()),
                    r.retryAfterHeader() + "s");
        }
        System.out.println("=".repeat(86));

        if (failed) {
            System.err.println("\nSome services failed. Make sure containers are running via: docker compose up -d --build");
            System.exit(1);
        }

        System.out.println("\nAll 5 Java rate-limiting services passed end-to-end verification!");
    }

    private static ServiceResult verifyService(ServiceTarget svc) throws Exception {
        waitForHealth(svc);

        // 1. Reset state cleanly
        HttpResponse<String> resetResp = send(svc.baseUrl() + "/admin/reset", "POST", null);
        if (resetResp.statusCode() != 200) {
            throw new IllegalStateException("reset failed with HTTP " + resetResp.statusCode());
        }

        // 2. Burst of 8 requests from client-A (configured limit/capacity = 5)
        int okCount = 0;
        int throttledCount = 0;
        String retryAfter = "-";

        for (int i = 0; i < 8; i++) {
            HttpResponse<String> resp = send(svc.baseUrl() + "/api/resource", "GET", "client-A");
            if (resp.headers().firstValue("X-RateLimit-Limit").isEmpty()) {
                throw new IllegalStateException("missing X-RateLimit-Limit header");
            }
            if (resp.headers().firstValue("X-RateLimit-Remaining").isEmpty()) {
                throw new IllegalStateException("missing X-RateLimit-Remaining header");
            }
            if (resp.statusCode() == 200) {
                okCount++;
            } else if (resp.statusCode() == 429) {
                throttledCount++;
                retryAfter = resp.headers().firstValue("Retry-After")
                        .orElseThrow(() -> new IllegalStateException("missing Retry-After header on 429"));
            } else {
                throw new IllegalStateException("unexpected status " + resp.statusCode());
            }
        }

        if (okCount != 5 || throttledCount != 3) {
            throw new IllegalStateException(
                    "expected 5x200 and 3x429, got " + okCount + "x200 and " + throttledCount + "x429");
        }

        // 3. Client isolation: client-B should be allowed immediately
        HttpResponse<String> clientB = send(svc.baseUrl() + "/api/resource", "GET", "client-B");
        if (clientB.statusCode() != 200) {
            throw new IllegalStateException("client-B was not isolated (status " + clientB.statusCode() + ")");
        }

        // 4. Wait for refill/window recovery
        Thread.sleep(svc.recoveryWaitMs());
        HttpResponse<String> recovered = send(svc.baseUrl() + "/api/resource", "GET", "client-A");
        if (recovered.statusCode() != 200) {
            throw new IllegalStateException(
                    "client-A did not recover after " + svc.recoveryWaitMs() + "ms (status " + recovered.statusCode() + ")");
        }

        return new ServiceResult(
                svc.name(),
                okCount,
                throttledCount,
                true,
                svc.recoveryWaitMs() / 1000.0,
                retryAfter
        );
    }

    private static void waitForHealth(ServiceTarget svc) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpResponse<String> resp = send(svc.baseUrl() + "/health", "GET", null);
                if (resp.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
                // Retry until container is ready
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("service did not become healthy within 20s");
    }

    private static HttpResponse<String> send(String url, String method, String clientId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(5));

        if ("POST".equalsIgnoreCase(method)) {
            builder.POST(HttpRequest.BodyPublishers.noBody());
        } else {
            builder.GET();
        }

        if (clientId != null) {
            builder.header("X-Client-ID", clientId);
        }

        return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
