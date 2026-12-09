import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Leaky Bucket rate limiter implementation (metering / water-level variant).
 *
 * <ul>
 *   <li>Each client has a bucket of fixed {@code capacity}.</li>
 *   <li>Incoming requests add 1 unit of water to the bucket.</li>
 *   <li>Water leaks out continuously at {@code leakRate} requests per second.</li>
 *   <li>If adding a request would overflow {@code capacity}, it is rejected.</li>
 * </ul>
 *
 * Time complexity: O(1) per request. Space complexity: O(1) per client.
 */
public class LeakyBucketLimiter {

    public record RateLimitResult(
            boolean allowed,
            int limit,
            int remaining,
            double resetAfter,
            double retryAfter,
            String detailsJson
    ) {}

    private static final class BucketState {
        double water;
        double lastLeak;

        BucketState(double water, double lastLeak) {
            this.water = water;
            this.lastLeak = lastLeak;
        }
    }

    private final int capacity;
    private final double leakRate;
    private final DoubleSupplier timeFn;
    private final Map<String, BucketState> buckets = new HashMap<>();

    public LeakyBucketLimiter(int capacity, double leakRate) {
        this(capacity, leakRate, () -> System.nanoTime() / 1_000_000_000.0);
    }

    public LeakyBucketLimiter(int capacity, double leakRate, DoubleSupplier timeFn) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        if (leakRate <= 0) {
            throw new IllegalArgumentException("leakRate must be positive");
        }
        this.capacity = capacity;
        this.leakRate = leakRate;
        this.timeFn = timeFn;
    }

    public synchronized RateLimitResult allowRequest(String clientId) {
        double now = timeFn.getAsDouble();
        BucketState state = buckets.get(clientId);

        if (state == null) {
            state = new BucketState(0.0, now);
            buckets.put(clientId, state);
        } else {
            double elapsed = Math.max(0.0, now - state.lastLeak);
            state.water = Math.max(0.0, state.water - elapsed * leakRate);
            state.lastLeak = now;
        }

        if (state.water + 1.0 <= capacity + 1e-9) {
            state.water += 1.0;
            int remaining = Math.max(0, (int) (capacity - state.water));
            double timeToEmpty = state.water / leakRate;
            String details = String.format(
                    "{\"water_level\":%.3f,\"capacity\":%d,\"leak_rate_per_sec\":%.3f}",
                    state.water, capacity, leakRate
            );
            return new RateLimitResult(
                    true,
                    capacity,
                    remaining,
                    round3(timeToEmpty),
                    0.0,
                    details
            );
        }

        double overflow = (state.water + 1.0) - capacity;
        double retryAfter = overflow / leakRate;
        String details = String.format(
                "{\"water_level\":%.3f,\"capacity\":%d,\"leak_rate_per_sec\":%.3f}",
                state.water, capacity, leakRate
        );
        return new RateLimitResult(
                false,
                capacity,
                0,
                round3(retryAfter),
                round3(retryAfter),
                details
        );
    }

    public synchronized void reset(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            buckets.clear();
        } else {
            buckets.remove(clientId);
        }
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
