import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Token Bucket rate limiter implementation.
 *
 * <ul>
 *   <li>Each client has a bucket with a maximum {@code capacity} of tokens.</li>
 *   <li>Tokens refill continuously at {@code refillRate} tokens per second, capped at {@code capacity}.</li>
 *   <li>Each request consumes 1 token; if fewer than 1 token is available, it is rejected.</li>
 * </ul>
 *
 * Time complexity: O(1) per request. Space complexity: O(1) per client.
 */
public class TokenBucketLimiter {

    public record RateLimitResult(
            boolean allowed,
            int limit,
            int remaining,
            double resetAfter,
            double retryAfter,
            String detailsJson
    ) {}

    private static final class BucketState {
        double tokens;
        double lastRefill;

        BucketState(double tokens, double lastRefill) {
            this.tokens = tokens;
            this.lastRefill = lastRefill;
        }
    }

    private final int capacity;
    private final double refillRate;
    private final DoubleSupplier timeFn;
    private final Map<String, BucketState> buckets = new HashMap<>();

    public TokenBucketLimiter(int capacity, double refillRate) {
        this(capacity, refillRate, () -> System.nanoTime() / 1_000_000_000.0);
    }

    public TokenBucketLimiter(int capacity, double refillRate, DoubleSupplier timeFn) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        if (refillRate <= 0) {
            throw new IllegalArgumentException("refillRate must be positive");
        }
        this.capacity = capacity;
        this.refillRate = refillRate;
        this.timeFn = timeFn;
    }

    public synchronized RateLimitResult allowRequest(String clientId) {
        double now = timeFn.getAsDouble();
        BucketState state = buckets.get(clientId);

        if (state == null) {
            state = new BucketState(capacity, now);
            buckets.put(clientId, state);
        } else {
            double elapsed = Math.max(0.0, now - state.lastRefill);
            state.tokens = Math.min(capacity, state.tokens + elapsed * refillRate);
            state.lastRefill = now;
        }

        if (state.tokens >= 1.0) {
            state.tokens -= 1.0;
            double timeToFull = (capacity - state.tokens) / refillRate;
            String details = String.format(
                    "{\"tokens_available\":%.3f,\"capacity\":%d,\"refill_rate_per_sec\":%.3f}",
                    state.tokens, capacity, refillRate
            );
            return new RateLimitResult(
                    true,
                    capacity,
                    (int) state.tokens,
                    round3(timeToFull),
                    0.0,
                    details
            );
        }

        double retryAfter = (1.0 - state.tokens) / refillRate;
        String details = String.format(
                "{\"tokens_available\":%.3f,\"capacity\":%d,\"refill_rate_per_sec\":%.3f}",
                state.tokens, capacity, refillRate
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
