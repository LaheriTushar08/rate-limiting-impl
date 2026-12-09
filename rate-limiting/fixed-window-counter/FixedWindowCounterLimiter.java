import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Fixed Window Counter rate limiter implementation.
 *
 * <ul>
 *   <li>Time is partitioned into fixed-size intervals of {@code windowSeconds}.</li>
 *   <li>Each client has a counter for the current window.</li>
 *   <li>Once {@code count >= limit}, requests are rejected until the next window begins.</li>
 * </ul>
 *
 * Time complexity: O(1) per request. Space complexity: O(1) per client.
 */
public class FixedWindowCounterLimiter {

    public record RateLimitResult(
            boolean allowed,
            int limit,
            int remaining,
            double resetAfter,
            double retryAfter,
            String detailsJson
    ) {}

    private static final class WindowState {
        long windowId;
        int count;

        WindowState(long windowId, int count) {
            this.windowId = windowId;
            this.count = count;
        }
    }

    private final int limit;
    private final double windowSeconds;
    private final DoubleSupplier timeFn;
    private final Map<String, WindowState> windows = new HashMap<>();

    public FixedWindowCounterLimiter(int limit, double windowSeconds) {
        this(limit, windowSeconds, () -> System.currentTimeMillis() / 1000.0);
    }

    public FixedWindowCounterLimiter(int limit, double windowSeconds, DoubleSupplier timeFn) {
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
        long windowId = (long) Math.floor(now / windowSeconds);
        double windowEnd = (windowId + 1) * windowSeconds;
        double resetAfter = Math.max(0.0, windowEnd - now);

        WindowState state = windows.get(clientId);
        if (state == null || state.windowId != windowId) {
            state = new WindowState(windowId, 0);
            windows.put(clientId, state);
        }

        if (state.count < limit) {
            state.count++;
            String details = String.format(
                    "{\"window_id\":%d,\"window_count\":%d,\"window_seconds\":%.3f}",
                    windowId, state.count, windowSeconds
            );
            return new RateLimitResult(
                    true,
                    limit,
                    limit - state.count,
                    round3(resetAfter),
                    0.0,
                    details
            );
        }

        String details = String.format(
                "{\"window_id\":%d,\"window_count\":%d,\"window_seconds\":%.3f}",
                windowId, state.count, windowSeconds
        );
        return new RateLimitResult(
                false,
                limit,
                0,
                round3(resetAfter),
                round3(resetAfter),
                details
        );
    }

    public synchronized void reset(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            windows.clear();
        } else {
            windows.remove(clientId);
        }
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
