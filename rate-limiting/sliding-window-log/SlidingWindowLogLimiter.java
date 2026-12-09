import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Sliding Window Log rate limiter implementation.
 *
 * <ul>
 *   <li>Stores the exact timestamp of every accepted request per client in a deque.</li>
 *   <li>On each request at {@code now}, timestamps older than {@code now - windowSeconds} are evicted.</li>
 *   <li>If the remaining log size is below {@code limit}, the request is allowed.</li>
 * </ul>
 *
 * Time complexity: O(k) worst-case, O(1) amortized. Space complexity: O(limit) per client.
 */
public class SlidingWindowLogLimiter {

    public record RateLimitResult(
            boolean allowed,
            int limit,
            int remaining,
            double resetAfter,
            double retryAfter,
            String detailsJson
    ) {}

    private final int limit;
    private final double windowSeconds;
    private final DoubleSupplier timeFn;
    private final Map<String, Deque<Double>> logs = new HashMap<>();

    public SlidingWindowLogLimiter(int limit, double windowSeconds) {
        this(limit, windowSeconds, () -> System.nanoTime() / 1_000_000_000.0);
    }

    public SlidingWindowLogLimiter(int limit, double windowSeconds, DoubleSupplier timeFn) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        if (windowSeconds <= 0) {
            throw new IllegalArgumentException("windowSeconds must be positive");
        }
        this.limit = limit;
        this.windowSeconds = windowSeconds;
        this.timeFn = timeFn;
    }

    public synchronized RateLimitResult allowRequest(String clientId) {
        double now = timeFn.getAsDouble();
        double cutoff = now - windowSeconds;

        Deque<Double> log = logs.computeIfAbsent(clientId, k -> new ArrayDeque<>());
        while (!log.isEmpty() && log.peekFirst() <= cutoff) {
            log.pollFirst();
        }

        if (log.size() < limit) {
            log.addLast(now);
            double oldestExpiresIn = Math.max(0.0, (log.peekFirst() + windowSeconds) - now);
            String details = String.format(
                    "{\"active_timestamps\":%d,\"window_seconds\":%.3f}",
                    log.size(), windowSeconds
            );
            return new RateLimitResult(
                    true,
                    limit,
                    limit - log.size(),
                    round3(oldestExpiresIn),
                    0.0,
                    details
            );
        }

        double retryAfter = Math.max(0.0, (log.peekFirst() + windowSeconds) - now);
        String details = String.format(
                "{\"active_timestamps\":%d,\"window_seconds\":%.3f}",
                log.size(), windowSeconds
        );
        return new RateLimitResult(
                false,
                limit,
                0,
                round3(retryAfter),
                round3(retryAfter),
                details
        );
    }

    public synchronized void reset(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            logs.clear();
        } else {
            logs.remove(clientId);
        }
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
