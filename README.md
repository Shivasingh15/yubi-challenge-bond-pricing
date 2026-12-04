# Yubi Engineering Challenge — Problem 1: High-Precision Bond Pricing Engine

A deterministic, high-throughput fixed-income pricing, yield-curve, risk analytics, and price-elasticity-of-demand engine built in **Java 21** with a **Spring Boot 3.3.4** REST & web workbench layer.

## Architecture & Execution Flow

```text
  Market Data + Term Sheet (JSON / Batch / Sample Catalog)
                         │
                         ▼
      ┌──────────────────────────────────────┐
      │   CashFlowScheduleGenerator          │  Regular, short/long stubs, step-up coupons,
      │   + HolidayCalendar & DayCount       │  amortizing schedules, Modified Following
      └──────────────────┬───────────────────┘
                         │  BigDecimal (DECIMAL128, HALF_EVEN)
                         ▼
      ┌──────────────────────────────────────┐
      │   BondPricingEngine (Stateless)      │  Accrued interest (cum/ex-div), Zero-Curve +
      │   Newton-Raphson -> Brent Fallback   │  Credit Spread, YTM, Duration, Convexity, DV01
      └──────┬───────────────────────┬───────┘
             │                       │
             ▼                       ▼
  ConcurrentBatchPricingEngine   PriceElasticityEngine
  (Lock-free chunked slices,     (Iso-elastic, Linear, Order-Book;
   SHA-256 parity, p50/p95/p99)   Arc/Point E_d & Clearing Yield)
```

### Repository Structure
```text
yubi-challenge-bond-pricing/
├── README.md          # Architectural flow and one-command run instructions
├── SUBMISSION.md      # Technical engineering write-up (<= 800 words)
├── Dockerfile         # Multi-stage deterministic Java 21 build & runtime
├── Makefile           # Local build, test, eval, and server shortcuts
├── pom.xml            # Strictly pinned Maven & Spring Boot 3.3.4 dependencies
├── src/               # Pure Java 21 core engine, CLI harness, Spring Boot API & UI
└── tests/             # JUnit 5 unit/API tests + jqwik property-based invariant proofs
```

## One-Command Execution Routine

### Option A: Docker (Recommended, Zero Host Setup)
```bash
docker build -t yubi-bond-pricing . && docker run --rm yubi-bond-pricing
```
This builds the application, runs the full JUnit 5 + `jqwik` invariant test suite during the build stage, and executes the end-to-end evaluation & 20,000-bond concurrency benchmark in under 3 minutes.

### Option B: Local Maven / Make
```bash
make run
```
Or directly with Maven + Java 21:
```bash
mvn -B clean package && java -Xms256m -Xmx512m -jar target/bond-pricing-engine-1.0.0.jar --mode=eval
```

## Running the REST API & Interactive Workbench UI

Start the Spring Boot server:
```bash
docker run --rm -p 8080:8080 yubi-bond-pricing --mode=server
```
Or locally:
```bash
java -jar target/bond-pricing-engine-1.0.0.jar --mode=server
```
- **Interactive UI:** `http://localhost:8080/`
- **Health Check:** `GET http://localhost:8080/actuator/health`
- **Sample Archetypes:** `GET http://localhost:8080/api/v1/samples`
- **Single Valuation:** `POST http://localhost:8080/api/v1/bonds/price`
- **Concurrent Batch Valuation:** `POST http://localhost:8080/api/v1/bonds/batch`
- **Demand Elasticity & Clearing:** `POST http://localhost:8080/api/v1/bonds/elasticity`

## Automated Test Suite

Run unit, edge-case, API integration, and `jqwik` property-based invariant tests:
```bash
mvn -B test
```
