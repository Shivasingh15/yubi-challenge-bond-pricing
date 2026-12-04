**Submission Header:** Problem 1 – High-Precision Bond Pricing Engine  
**Candidate Name:** Shiva Singh  
**Institution & Roll Identifier:** Vellore Institute of Technology (VIT Bhopal University) | 23BCG10041  
**GitHub Repository Link:** https://github.com/Shivasingh15/yubi-challenge-bond-pricing  
**Target Commit Hash:** Frozen `main` HEAD (see coordinator submission SHA)  

---

### 1. Problem Definition
Institutional debt marketplaces require deterministic, microsecond-scale fixed-income valuation across heterogeneous term sheets, day-count conventions, yield curves, and investor demand responses. Standard textbook pricers fail on stub periods, amortizing principal schedules, ex-dividend windows, floating-point drift, and primary-issuance price-elasticity clearing. This engine delivers convention-accurate, thread-safe pricing and demand elasticity analytics from a reproducible Java 21 core.

### 2. Solution Approach with Use Case
From an issuer or institutional desk perspective:
1. **Term-Sheet Definition:** Supply face value, coupon steps, amortization schedule, day-count, business-day roll, holiday calendar, stub dates, and ex-dividend days.
2. **Market Data Binding:** Provide flat YTM, an interpolated zero curve with credit spread (bps), or a quoted clean/dirty price.
3. **Valuation & Risk Output:** Generate the cash-flow schedule, accrued interest, clean/dirty price, implied YTM, Macaulay/Modified Duration, Convexity, and DV01.
4. **Demand Elasticity & Clearing:** Given an iso-elastic, linear, or order-book demand model and target issuance, compute point/arc elasticity ($E_d$), clearing yield, and marginal funding cost.

**Trade-off:** Keeping the pure Java core (`core/`) separate from Spring Boot (`api/`) eliminates web-container overhead in batch hot paths.

### 3. User Interface Design
Running `--mode=server` serves an accessible, light/dark-adaptive single-page workbench (`index.html`) backed by `/api/v1/bonds/price` and `/api/v1/bonds/elasticity`. Users configure term sheets and elasticity coefficients, inspect sticky-header cash-flow schedules, and review yield-shock demand ladders live. For automated grading, `--mode=eval` runs headless end-to-end verification in ~1 second.

### 4. System Architecture & Technical Approach
* **Domain & Conventions (`core/convention`, `core/model`):** Java 21 `record`s and `sealed interface`s model `DayCountConvention` (`ACT/360`, `ACT/365F`, `ACT/ACT_ISDA`, `ACT/ACT_ICMA`, `30/360_US`, `30E/360`) and `HolidayCalendar` rolls (`UNADJUSTED`, `FOLLOWING`, `MODIFIED_FOLLOWING`, `PRECEDING`).
* **Schedule Engine (`CashFlowScheduleGenerator`):** Backward/anchor date generation handles short/long stubs, ICMA notional reference periods, step-up coupons, and sinking-fund principal schedules.
* **Hybrid Precision Solver (`BondPricingEngine`):** Monetary amounts and accrued interest use `BigDecimal` (`DECIMAL128`, `HALF_EVEN`) to eliminate penny drift. YTM inversion converts cash flows to primitive `double[]` and runs **Newton-Raphson** with analytical derivatives, automatically falling back to bracketed **Brent's Method** if derivatives flatten or diverge.
* **Batch Concurrency (`ConcurrentBatchPricingEngine`):** Partitions portfolios into disjoint slices across worker threads, writing directly into pre-allocated arrays without locks or contention, preserving input order and computing a SHA-256 parity digest.

### 5. Invariants, Concurrency & Edge Conditions
* **Non-Negotiable Invariants:** (1) Clean + Accrued = Dirty parity (`<= 2e-6`); (2) Strict price–yield monotonicity ($\partial P / \partial y < 0$); (3) Round-trip YTM inversion accuracy (`< 1e-4`); (4) Principal conservation ($\sum \text{principal}_i = \text{faceValue}$); (5) Bit-for-bit single- vs. multi-thread SHA-256 determinism.
* **Edge & Adversarial Tests:** Covered via JUnit 5 and 420 randomized `jqwik` property trials across leap-year Feb 29 boundaries, `30/360` EOM rules, short stubs, ex-dividend negative accrued interest, rolled weekend payment dates, and distressed deep-discount yields (`> 50%` YTM).

### 6. Empirical Benchmarks & Performance Metrics
Measured on **Java 21.0.2 (Windows 11 x64, `-Xms256m -Xmx512m`)** using 20,000 mixed-archetype bonds after 2,000-bond JVM warmup:
* **Single-Thread (1T):** `473.86 ms` total | **42,206 bonds/sec** | `p50 = 16.90 us`, `p95 = 46.60 us`, `p99 = 77.80 us` | `sha256 = f6f51444373826de`.
* **Multi-Thread (16T):** `175.95 ms` total | **113,670 bonds/sec** (**2.69x speedup**) | `p50 = 32.80 us`, `p95 = 82.50 us`, `p99 = 333.20 us` | identical `sha256 = f6f51444373826de`.
* **End-to-End `--mode=eval` Runtime:** `1,074 ms` (vs. 180,000 ms limit). Automated JUnit 5 + `jqwik` suite: 12 unit/integration tests + 420 property checks passing in ~9 s.

### 7. Trade-Off Analysis & Scalability Limits
* **Trade-off:** Recomputing schedules per `price()` call keeps `BondPricingEngine` purely stateless, while `BigDecimal` schedule math trades ~2x CPU vs. pure `double` for exact accounting parity.
* **10x Scale Bottlenecks & Remediation:** At 200k+ bonds/batch, (a) creating a fresh `ExecutorService` per batch inflates tail latency (`p99 = 333 us` on 16T vs `78 us` on 1T), and (b) regenerating identical `LocalDate` schedules allocates heap pressure. **Remediation:** reuse a physical-core-pinned worker pool, cache immutable `CashFlow` schedules keyed by term-sheet hash, and adopt primitive off-heap/arena buffers for streaming tick repricing.

### 8. AI Assistance Audit Log (Mandatory)
* **Tools Utilized:** Antigravity AI coding assistant (Gemini) for scaffolding, test generation, and code review.
* **Diagnosed AI Bug & Fix:** In `BondPricingEngine.computeAccruedInterest`, the initial AI-generated implementation passed `settlementDate` directly into `dayCount.yearFraction(periodStart, settlementDate, ...)`, assuming `settlementDate <= periodEnd` whenever `paymentDate > settlementDate`. When a coupon's `unadjustedEnd` fell on Saturday and `FOLLOWING` rolled `paymentDate` to Monday, settling on Sunday triggered `IllegalArgumentException: End date cannot precede start date`. **Fix:** Clamped `accrualAsOf = settlement.isAfter(periodEnd) ? periodEnd : settlement` and added a regression test in `BondPricingAndElasticityTest`.
