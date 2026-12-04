**Submission Header:** Problem 1 – High-Precision Bond Pricing Engine  
**Candidate Name:** Shiva Singh  
**Institution & Roll Identifier:** Vellore Institute of Technology (VIT Bhopal University) | 23BCG10041  
**GitHub Repository Link:** https://github.com/Shivasingh15/yubi-challenge-bond-pricing  
**Target Commit Hash:** Frozen `main` HEAD (self-reference prevents embedding final SHA; submitted via portal)  

---

### 1. Problem Definition
Institutional debt marketplaces require deterministic, microsecond-scale fixed-income valuation across heterogeneous term sheets, day-count conventions, yield curves, and investor demand responses. Standard pricers fail on stub periods, off-cycle amortizations, zero-coupon ICMA discounting, ex-dividend windows, floating-point drift, and primary-issuance clearing. This engine delivers convention-accurate, thread-safe valuation and demand elasticity analytics from a reproducible Java 21 core.

### 2. Solution Approach with Use Case
From an issuer or institutional desk perspective:
1. **Term-Sheet Definition:** Supply face value, coupon steps, amortization schedule (on-cycle or off-cycle), day-count, business-day roll, holiday calendar (preset or custom dates), stub dates, and ex-dividend days.
2. **Market Data Binding:** Provide exactly one basis: flat YTM, an interpolated/continuous zero curve with credit spread (bps), or a quoted clean/dirty price.
3. **Valuation & Risk Output:** Generate the schedule, accrued interest, clean/dirty price, implied YTM, Macaulay/Modified Duration, Convexity, and DV01.
4. **Demand Elasticity & Clearing:** Given an iso-elastic, linear, or order-book model and target issuance, compute point/arc elasticity ($E_d$) and market-clearing yield, explicitly flagging unreachable targets (`clearingAchieved = false`).

**Trade-off:** Separating the framework-free Java core (`core/`) from Spring Boot (`api/`) avoids web-container overhead in batch hot paths.

### 3. User Interface Design
Running `--mode=server` serves an accessible, light/dark-adaptive workbench (`index.html`) backed by `/api/v1/bonds/price`, `/api/v1/bonds/elasticity`, and `/api/v1/samples` (cycling through all 5 institutional archetypes into the form). For automated grading, `--mode=eval` runs headless verification in ~1.2 s.

### 4. System Architecture & Technical Approach
* **Conventions & Models (`core/convention`, `core/model`):** Java 21 `record`s and `sealed interface`s model 6 day-count conventions (`ACT/360`, `ACT/365F`, `ACT/ACT_ISDA`, `ACT/ACT_ICMA`, `30/360_US`, `30E/360`), `HolidayCalendar` rolls, and duplicate-free `YieldCurve`s.
* **Schedule Engine (`CashFlowScheduleGenerator`):** Backward/anchor generation preserves month-end dates, handles short/long stubs and multi-period ICMA rules, step-up coupons, and splits coupon accruals around off-cycle principal repayments.
* **Hybrid Precision Solver (`BondPricingEngine`):** Monetary amounts and accrued interest use `BigDecimal` (`DECIMAL128`, `HALF_EVEN`). YTM inversion runs primitive `double[]` **Newton-Raphson** with bracketed **Brent's Method** fallback and explicit post-loop residual verification (`<= 1e-7 * max(1, dirty)`).
* **Batch Concurrency (`ConcurrentBatchPricingEngine`):** Writes disjoint slices into pre-allocated arrays (threads capped at `min(2 * cores, 64)`) with full-field SHA-256 parity verification.

### 5. Invariants, Concurrency & Edge Conditions
* **Invariants:** Clean + Accrued = Dirty parity (`<= 2e-6`); strict price–yield monotonicity ($\partial P / \partial y < 0$); round-trip YTM inversion (`< 1e-4`); principal conservation ($\sum \text{principal}_i = \text{faceValue}$); sequential vs. parallel bit-for-bit equality across all outputs.
* **Tests:** 23 JUnit 5/API tests + 420 `jqwik` property trials covering 5Y zero-coupon ICMA, flat continuous curves, off-cycle amortizations, long ICMA stubs, month-end rolls, extreme yields (`-5%` to `+65%`), `1e9` notionals, conflicting inputs, unreachable issuance, and thread-cap enforcement.

### 6. Empirical Benchmarks & Performance Metrics
Measured on **Java 21.0.2, Intel64 Family 6 Model 154 (16 logical cores, `-Xms256m -Xmx512m`)** across 20,000 mixed-archetype bonds after 2,000-bond JVM warmup:
* **Host Single-Thread (1T):** `446.94 ms` | **44,749 bonds/sec** | `p50=15.60 us`, `p95=46.00 us`, `p99=84.60 us` | `sha256=362f3739e13b4336`.
* **Host Multi-Thread (16T):** `216.55 ms` | **92,358 bonds/sec** (**2.06x speedup**) | identical `sha256=362f3739e13b4336`.
* **Digest-Pinned Docker (`docker build` + `docker run`):** `29.68 s` total (all 23 tests + `1,496 ms` `--mode=eval`, `87,940 bonds/sec` 16T, **3.26x speedup**, identical `sha256=362f3739e13b4336`).

### 7. Trade-Off Analysis & Scalability Limits
* **Trade-off:** Stateless per-call schedule generation and `BigDecimal` accrual arithmetic prioritize thread safety and exact accounting over pure-`double` speed (`double` PV retains ~15-digit accuracy even at `1e9` notional).
* **10x Scale Bottlenecks & Remediation:** At 200k+ bonds/batch, per-batch `ExecutorService` creation inflates `p99` (`395 us` 16T vs `85 us` 1T) and repeated schedule allocation pressures GC. **Remediation:** reuse a physical-core-pinned worker pool and cache immutable `CashFlow` schedules keyed by term-sheet hash.

### 8. AI Assistance Audit Log (Mandatory)
* **Tools Utilized:** Antigravity AI assistant (Gemini) for scaffolding, tests, and review.
* **Diagnosed AI Bugs & Fixes:** (1) `CashFlowScheduleGenerator.generateZeroCouponSchedule` originally passed `[issue, maturity]` as a single ICMA reference period, collapsing a 5-year zero-coupon bond to 1 year (`909.09` vs `620.92`); fixed via `icmaBackwardYearFraction` annual notional periods. (2) `BondPricingEngine` routed 1-point continuous curves through `isFlat()` periodic discounting (`826.45` vs `818.73`); fixed by gating `!curve.continuousCompounding()` and adding regression tests.
