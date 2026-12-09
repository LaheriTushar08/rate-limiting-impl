import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Sliding Window Counter rate limiter implementation.
 *
 * <ul>
 *   <li>Tracks only two counters per client: current window count and previous window count.</li>
 *   <li>Estimates the rolling window count as:
 *       {@code prevCount * (1 - elapsedInWindow / windowSeconds) + currentCount}.</li>
 *   <li>Smooths fixed-window boundary bursts while maintaining O(1) memory per client.</li>
 * </ul>
 *
 * Time complexity: O(1) per request. Space complexity: O(1) per client.
 */
public class SlidingWindowCounterLimiter {

    public record RateLimitResult(
            boolean allowed,
            int limit,
            int remaining,
            double resetAfter,
            double retryAfter,
            String detailsJson
    ) {}

    private static final class CounterState {
        long currentWindowId;
        int currentCount;
        int prevCount;

        CounterState(long currentWindowId) {
            this.currentWindowId = currentWindowId;
        }
    }

    private final int limit;
    private final double windowSeconds;
    private final DoubleSupplier timeFn;
    private final Map<String, CounterState> states = new HashMap<>();

    public SlidingWindowCounterLimiter(int limit, double windowSeconds) {
        this(limit, windowSeconds, () -> System.currentTimeMillis() / 1000.0);
    }

    public SlidingWindowCounterLimiter(int limit, double windowSeconds, DoubleSupplier timeFn) {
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
        double elapsedInWindow = now - (windowId * windowSeconds);
        double prevWeight = 1.0 - (elapsedInWindow / windowSeconds);
        double windowReset = Math.max(0.0, (windowId + 1) * windowSeconds - now);

        CounterState state = states.get(clientId);
        if (state == null) {
            state = new CounterState(windowId);
            states.put(clientId, state);
        } else if (windowId > state.currentWindowId) {
            if (windowId == state.currentWindowId + 1) {
                state.prevCount = state.currentCount;
            } else {
                state.prevCount = 0;
            }
            state.currentWindowId = windowId;
            state.currentCount = 0;
        }

        double estimated = (state.prevCount * prevWeight) + state.currentCount;

        if (estimated + 1.0 <= limit + 1e-9) {
            state.currentCount++;
            double newEstimated = estimated + 1.0;
            int remaining = Math.max(0, (int) (limit - newEstimated));
            String details = String.format(
                    "{\"window_id\":%d,\"current_count\":%d,\"prev_count\":%d,\"prev_weight\":%.3f,\"estimated_count\":%.3f}",
                    windowId, state.currentCount, state.prevCount, prevWeight, newEstimated
            );
            return new RateLimitResult(
                    true,
                    limit,
                    remaining,
                    round3(windowReset),
                    0.0,
                    details
            );
        }

        double retryAfter;
        if (state.prevCount > 0 && state.currentCount + 1 <= limit) {
            double targetWeight = (double) (limit - state.currentCount - 1) / state.prevCount;
            double neededElapsed = (1.0 - targetWeight) * windowSeconds;
            retryAfter = Math.max(0.0, Math.min(windowReset, neededElapsed - elapsedInWindow));
        } else {
            retryAfter = windowReset;
        }

        String details = String.format(
                "{\"window_id\":%d,\"current_count\":%d,\"prev_count\":%d,\"prev_weight\":%.3f,\"estimated_count\":%.3f}",
                windowId, state.currentCount, state.prevCount, prevWeight, estimated
        );
        return new RateLimitResult(
                false,
                limit,
                0,
                round3(windowReset),
                round3(retryAfter),
                details
        );
    }

    public synchronized void reset(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            states.clear();
        } else {
            states.remove(clientId);
        }
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
