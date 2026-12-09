# Rate Limiting Algorithms — Java System Design Implementations

Hands-on **Java 21** implementations of the **5 classic rate-limiting algorithms**, each packaged as an independent, Dockerized HTTP microservice with standard rate-limit headers (`X-RateLimit-*`, `Retry-After`, `429 Too Many Requests`), thread-safe state management, deterministic Java unit/concurrency tests, and live Java `HttpClient` integration tests.

---

## Algorithms Implemented

| # | Algorithm | Service Folder | Port | Time | Space / Client | Key Characteristics |
|---|-----------|---------------|------|------|----------------|---------------------|
| 1 | **Token Bucket** | [`token-bucket/`](./token-bucket) | `8001` | O(1) | O(1) | Allows bursts up to capacity; refills at a steady rate. |
| 2 | **Leaky Bucket** | [`leaky-bucket/`](./leaky-bucket) | `8002` | O(1) | O(1) | Smooths traffic into a constant outflow rate; drops overflow. |
| 3 | **Fixed Window Counter** | [`fixed-window-counter/`](./fixed-window-counter) | `8003` | O(1) | O(1) | Simple per-window counter; susceptible to 2x boundary bursts. |
| 4 | **Sliding Window Log** | [`sliding-window-log/`](./sliding-window-log) | `8004` | O(k) amortized O(1) | O(limit) | Exact rolling window using timestamps; higher memory usage. |
| 5 | **Sliding Window Counter** | [`sliding-window-counter/`](./sliding-window-counter) | `8005` | O(1) | O(1) | Weighted hybrid of current + previous window; smooths boundary spikes. |

---

## Project Structure

```text
rate-limiting/
├── docker-compose.yml                      # Runs all 5 Java services side-by-side (ports 8001–8005)
├── token-bucket/                           # Independent Dockerized Java 21 service
│   ├── Dockerfile
│   ├── TokenBucketLimiter.java             # Core algorithm
│   └── Server.java                         # HTTP API + rate-limit headers
├── leaky-bucket/
├── fixed-window-counter/
├── sliding-window-log/
├── sliding-window-counter/
└── tests/
    ├── AlgorithmUnitTests.java             # Deterministic unit & concurrency tests (pure JDK)
    └── LiveServicesTest.java               # End-to-end HTTP tests against running containers
```

---

## Quick Start (GitHub Codespaces or Local Docker)

### 1. Start all 5 services

```bash
cd rate-limiting
docker compose up -d --build
```

Or build and run any single algorithm container on its own:

```bash
docker compose up --build token-bucket
# or directly with docker:
docker build -t rl-token-bucket ./token-bucket
docker run -p 8001:8000 -e CAPACITY=5 -e REFILL_RATE=1.0 rl-token-bucket
```

### 2. Run the Java test suites

**Unit & concurrency tests** (deterministic clock + 25-thread contention, no Docker required):

```bash
mkdir -p out
javac -d out \
  token-bucket/TokenBucketLimiter.java \
  leaky-bucket/LeakyBucketLimiter.java \
  fixed-window-counter/FixedWindowCounterLimiter.java \
  sliding-window-log/SlidingWindowLogLimiter.java \
  sliding-window-counter/SlidingWindowCounterLimiter.java \
  tests/AlgorithmUnitTests.java
java -cp out AlgorithmUnitTests
```

**Live end-to-end integration tests** (hits all 5 running Docker containers using JDK `HttpClient`):

```bash
java tests/LiveServicesTest.java
```

### 3. Manual testing with `curl`

Every service exposes the same endpoints:
- `GET /api/resource` — Rate-limited endpoint (pass `-H "X-Client-ID: alice"` to simulate clients)
- `GET /health` — Health check
- `POST /admin/reset` — Reset in-memory limiter state

Send a burst of 7 requests to any service (default limit is `5`):

```bash
for i in {1..7}; do
  echo "--- Request $i ---"
  curl -i -s -H "X-Client-ID: alice" http://localhost:8001/api/resource
  echo ""
done
```

Swap the port to compare algorithms:
- `8001` → Token Bucket
- `8002` → Leaky Bucket
- `8003` → Fixed Window Counter
- `8004` → Sliding Window Log
- `8005` → Sliding Window Counter

### 4. Stop and clean up

```bash
docker compose down
```
