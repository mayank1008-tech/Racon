# Multi-Source Payment Reconciliation Agent — Phase 1 + Hop 1

A deterministic, batch payment-reconciliation pipeline for the Razorpay AI Buildathon
(Track 04: AI Finance Controller). This module implements **Phase 1 (Ingest & Normalize)**
and **Hop 1 of Phase 2 (Ledger → Gateway matching)** up to and including Hop 1 status
assignment. Hop 2, the AI review layer, and reporting/ground-truth phases are intentionally
out of scope for this build.

## What it does

Takes an internal ledger export and a payment-gateway export, normalizes both into a single
canonical schema, then runs a chained deterministic pipeline:

1. **Ingest & Normalize** — parse CSV/JSON, map columns to a canonical schema, convert money
   to integer paise, normalize statuses / methods / types.
2. **Pre-match validation** — duplicate / sign / date-sanity checks, key-coverage report,
   amount-frequency distribution (per source).
3. **Pool + indexing** — deterministic `LinkedHashMap` indexes, date-sorted list, amount
   frequency map.
4. **Refund linking** — link refund/chargeback rows to their parent capture within a source.
5. **Matching (Hop 1)** — a universal pre-filter, five candidate sources (exact order/payment/UTR,
   fuzzy amount+date, text similarity) tried in priority order, then a global-best-first greedy
   assignment.
6. **Reverse orphan detection** — subcategorize unclaimed gateway rows (duplicate charge / orphan
   refund / unidentifiable / missing-in-ledger).
7. **Validation** — six checks (gross amount, fee arithmetic ×5, date, refund-aware status,
   payment method, refund group) producing PASS / FAIL / UNAVAILABLE evidence.
8. **Status assignment** — three-tier `CLEAN_VERIFIED` / `CLEAN_UNVERIFIED` / `EXCEPTION`,
   plus `UNMATCHED`, with a full per-record audit trail and an honest exception list.

## Design guarantees

- **Determinism** — same inputs → byte-identical output. Only `LinkedHashMap` / `TreeMap`,
  fully-specified comparators with no unbroken ties, identity-based matching sets.
- **Integer paise everywhere** — money is `long` paise; no `double`/`BigDecimal` in arithmetic.
- **Null means absent** — never fabricated or defaulted.
- **SOLID / strategy pattern** — candidate sources and validation checks are pluggable via
  interfaces; the pipeline depends only on abstractions.
- **No hardcoded secrets** — the LLM schema mapper reads `RECON_LLM_API_KEY` and falls back to
  a deterministic manual mapper when it is absent (the default).

## Tech stack

Java 17 · Spring Boot 3.2 (batch, no web) · OpenCSV · Jackson · Apache POI · Apache Commons Text
(Jaro-Winkler) · JUnit 5 · Maven.

## Build & run

```bash
# Run the full test suite (31 tests: 7 unit areas + a ground-truth integration test)
mvn test

# Run the demo — loads the bundled synthetic CSVs and prints the Hop 1 report
mvn spring-boot:run
```

### Optional: enable live LLM schema mapping

No key is required; the manual mapper is the default. To wire an LLM later:

```bash
export RECON_LLM_API_KEY=sk-...     # never commit this
# then implement LlmSchemaMapper#callLlmForMapping(...)
```

## Demo dataset & expected result

The bundled synthetic dataset (`src/main/resources/data/`) has 10 ledger rows and 13 gateway
rows with known ground truth, covering clean matches, a payment retry (failed + captured), a
partial refund, a fee overcharge, a stale-ledger status conflict, a missing order, a duplicate
charge, a fuzzy (keyless) match, and a gateway orphan.

Running the demo prints:

```
 Match rate     : 70.00%  (clean 7 / 10)
 Status counts  : VERIFIED=7, UNVERIFIED=0, EXCEPTION=2, UNMATCHED=1
 Gateway orphans: 2
```

with an itemized exception list (fee overcharge, stale ledger, missing-in-gateway) and
subcategorized orphans (duplicate charge, missing-in-ledger).

## Package layout

```
com.recon
├── Application.java              Spring Boot entry point
├── config/                       ReconConfig (rates/tolerances) + bean wiring
├── model/ (+ enums/)             CanonicalRecord, SourcePool, Evidence, Hop1Result, ...
├── ingest/                       parsers, schema mapping, canonical factory (Phase 1.1–1.3)
├── preprocess/                   pre-match validation, pool builder, refund linker (1.4–1.6)
├── matching/ (+ candidates/)     filter, candidate sources, global assigner, orphans (2.1–2.2)
├── validation/ (+ checks/)       six checks, engine, status assigner (2.3–2.4)
├── pipeline/                     Hop1Pipeline orchestrator + report printer
└── util/                         money / date / Jaro-Winkler helpers
```
