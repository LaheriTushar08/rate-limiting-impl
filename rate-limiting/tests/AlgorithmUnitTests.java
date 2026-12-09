import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleSupplier;

/**
 * Deterministic unit & concurrency tests for all five rate-limiting algorithms.
 *
 * Run from the rate-limiting/ directory:
 *   mkdir -p out
 *   javac -d out token-bucket/TokenBucketLimiter.java \
 *                leaky-bucket/LeakyBucketLimiter.java \
 *                fixed-window-counter/FixedWindowCounterLimiter.java \
 *                sliding-window-log/SlidingWindowLogLimiter.java \
 *                sliding-window-counter/SlidingWindowCounterLimiter.java \
 *                tests/AlgorithmUnitTests.java
 *   java -cp out AlgorithmUnitTests
 */
public class AlgorithmUnitTests {

    private static final class FakeClock implements DoubleSupplier {
        private double now;

        FakeClock(double start) {
            this.now = start;
        }

        @Override
        public double getAsDouble() {
            return now;
        }

        void advance(double seconds) {
            this.now += seconds;
        }

        void set(double value) {
            this.now = value;
        }
    }

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        run("TokenBucket: burst, refill, cap, and client isolation", AlgorithmUnitTests::testTokenBucket);
        run("LeakyBucket: fill, overflow, and steady leak", AlgorithmUnitTests::testLeakyBucket);
        run("FixedWindowCounter: window reset and boundary burst", AlgorithmUnitTests::testFixedWindowCounter);
        run("SlidingWindowLog: exact rolling timestamp eviction", AlgorithmUnitTests::testSlidingWindowLog);
        run("SlidingWindowCounter: weighted boundary smoothing", AlgorithmUnitTests::testSlidingWindowCounter);
        run("Concurrency: thread-safety across all 5 algorithms", AlgorithmUnitTests::testConcurrency);

        System.out.printf("%nAll %d Java unit test suites PASSED!%n", passed);
    }

    private static void testTokenBucket() {
        FakeClock clock = new FakeClock(0.0);
        TokenBucketLimiter limiter = new TokenBucketLimiter(3, 1.0, clock);

        for (int expectedRemaining : new int[]{2, 1, 0}) {
            var res = limiter.allowRequest("alice");
            assertTrue(res.allowed(), "burst request should be allowed");
            assertEquals(expectedRemaining, res.remaining(), "remaining tokens");
        }

        var blocked = limiter.allowRequest("alice");
        assertFalse(blocked.allowed(), "4th request should be blocked");
        assertTrue(blocked.retryAfter() > 0.0, "retryAfter should be positive");

        // Advance 1s -> 1 token refills
        clock.advance(1.0);
        assertTrue(limiter.allowRequest("alice").allowed(), "should allow after 1s refill");
        assertFalse(limiter.allowRequest("alice").allowed(), "should block immediately after consuming refilled token");

        // Refill never exceeds capacity
        clock.advance(100.0);
        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.allowRequest("alice").allowed(), "capped burst request " + i);
        }
        assertFalse(limiter.allowRequest("alice").allowed(), "4th after cap should block");

        // Client isolation
        assertTrue(limiter.allowRequest("bob").allowed(), "bob should be unaffected by alice");
    }

    private static void testLeakyBucket() {
        FakeClock clock = new FakeClock(0.0);
        LeakyBucketLimiter limiter = new LeakyBucketLimiter(3, 1.0, clock);

        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.allowRequest("alice").allowed(), "fill request " + i);
        }

        var overflow = limiter.allowRequest("alice");
        assertFalse(overflow.allowed(), "4th request should overflow");
        assertApprox(1.0, overflow.retryAfter(), 0.01, "retryAfter should be ~1.0s");

        // 0.5s leaks 0.5 units -> still not enough room for 1.0 unit
        clock.advance(0.5);
        assertFalse(limiter.allowRequest("alice").allowed(), "should still block after 0.5s");

        // Another 0.5s -> total 1.0 leaked -> 1 request fits
        clock.advance(0.5);
        assertTrue(limiter.allowRequest("alice").allowed(), "should allow after 1.0s leak");
        assertFalse(limiter.allowRequest("alice").allowed(), "next should overflow again");
    }

    private static void testFixedWindowCounter() {
        FakeClock clock = new FakeClock(100.0); // Window 10: [100, 110)
        FixedWindowCounterLimiter limiter = new FixedWindowCounterLimiter(3, 10.0, clock);

        clock.advance(9.0); // t = 109.0
        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.allowRequest("alice").allowed(), "end-of-window request " + i);
        }
        assertFalse(limiter.allowRequest("alice").allowed(), "4th in window 10 should block");

        // Cross into window 11 (t = 110.1): full quota immediately resets
        clock.advance(1.1);
        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.allowRequest("alice").allowed(), "start-of-new-window request " + i);
        }
        assertFalse(limiter.allowRequest("alice").allowed(), "4th in window 11 should block");
    }

    private static void testSlidingWindowLog() {
        FakeClock clock = new FakeClock(0.0);
        SlidingWindowLogLimiter limiter = new SlidingWindowLogLimiter(3, 10.0, clock);

        // Requests at t=0, t=2, t=4
        assertTrue(limiter.allowRequest("alice").allowed(), "t=0");
        clock.advance(2.0);
        assertTrue(limiter.allowRequest("alice").allowed(), "t=2");
        clock.advance(2.0);
        assertTrue(limiter.allowRequest("alice").allowed(), "t=4");

        // At t=9, all 3 are still inside (-1, 9]
        clock.advance(5.0);
        var blocked = limiter.allowRequest("alice");
        assertFalse(blocked.allowed(), "t=9 should block");
        assertApprox(1.0, blocked.retryAfter(), 0.01, "retryAfter should be ~1.0s");

        // At t=10.0, t=0 expires -> 1 request allowed, next blocked
        clock.advance(1.0);
        assertTrue(limiter.allowRequest("alice").allowed(), "t=10 should allow 1");
        assertFalse(limiter.allowRequest("alice").allowed(), "t=10 second should block");
    }

    private static void testSlidingWindowCounter() {
        FakeClock clock = new FakeClock(100.0); // Window 10: [100, 110)
        SlidingWindowCounterLimiter limiter = new SlidingWindowCounterLimiter(4, 10.0, clock);

        for (int i = 0; i < 4; i++) {
            assertTrue(limiter.allowRequest("alice").allowed(), "window 10 request " + i);
        }
        assertFalse(limiter.allowRequest("alice").allowed(), "5th in window 10 should block");

        // 50% into window 11 (t = 115.0): prev_weight = 0.5 -> weighted prev = 2.0
        // Only 2 new requests fit before hitting limit 4
        clock.set(115.0);
        assertTrue(limiter.allowRequest("alice").allowed(), "window 11 req 1");
        assertTrue(limiter.allowRequest("alice").allowed(), "window 11 req 2");
        assertFalse(limiter.allowRequest("alice").allowed(), "window 11 req 3 should block");

        // Jump 2 windows ahead (t = 135.0): prev_count resets to 0
        clock.set(135.0);
        for (int i = 0; i < 4; i++) {
            assertTrue(limiter.allowRequest("alice").allowed(), "window 13 request " + i);
        }
        assertFalse(limiter.allowRequest("alice").allowed(), "5th in window 13 should block");
    }

    private static void testConcurrency() throws InterruptedException {
        TokenBucketLimiter tb = new TokenBucketLimiter(5, 0.0001);
        LeakyBucketLimiter lb = new LeakyBucketLimiter(5, 0.0001);
        FixedWindowCounterLimiter fw = new FixedWindowCounterLimiter(5, 60.0);
        SlidingWindowLogLimiter sl = new SlidingWindowLogLimiter(5, 60.0);
        SlidingWindowCounterLimiter sc = new SlidingWindowCounterLimiter(5, 60.0);

        assertConcurrentExactFive("TokenBucketLimiter", () -> tb.allowRequest("c").allowed());
        assertConcurrentExactFive("LeakyBucketLimiter", () -> lb.allowRequest("c").allowed());
        assertConcurrentExactFive("FixedWindowCounterLimiter", () -> fw.allowRequest("c").allowed());
        assertConcurrentExactFive("SlidingWindowLogLimiter", () -> sl.allowRequest("c").allowed());
        assertConcurrentExactFive("SlidingWindowCounterLimiter", () -> sc.allowRequest("c").allowed());
    }

    @FunctionalInterface
    private interface BooleanCall {
        boolean get();
    }

    private static void assertConcurrentExactFive(String name, BooleanCall call) throws InterruptedException {
        int threads = 25;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(threads);
        AtomicInteger allowed = new AtomicInteger();

        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                try {
                    startGate.await();
                    if (call.get()) {
                        allowed.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    doneGate.countDown();
                }
            });
            workers.add(t);
            t.start();
        }

        startGate.countDown();
        doneGate.await();

        assertEquals(5, allowed.get(), name + " allowed count under 25-thread contention");
    }

    @FunctionalInterface
    private interface TestRunnable {
        void run() throws Exception;
    }

    private static void run(String name, TestRunnable test) throws Exception {
        System.out.printf("  -> %-60s ", name);
        test.run();
        passed++;
        System.out.println("PASS");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("Expected true: " + msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError("Expected false: " + msg);
    }

    private static void assertEquals(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError(msg + " — expected " + expected + ", got " + actual);
        }
    }

    private static void assertApprox(double expected, double actual, double eps, String msg) {
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError(msg + " — expected ~" + expected + ", got " + actual);
        }
    }
}
