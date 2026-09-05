# Multi-Source Payment Reconciliation Agent
## Complete As-Built Architecture

**Document status:** as-built. Every mechanism described here exists in the tree at
`src/main/java/com/recon` and was read from source while writing. Where the code and its own
comments disagree, that is recorded as drift in §5.8 rather than silently smoothed over.

**Scope:** the whole system, top to bottom — ingest, matching, validation, AI review,
reporting, HTTP API, browser UI, configuration, measured accuracy, and the failures the
engine does *not* catch.

**Supersedes:** `Architecture.pdf` ("COMPLETE SYSTEM FLOW — FINAL REVISION"), a
pre-implementation design spec. That document described Phases 1–4 before they were built and
stops at the pipeline boundary. It has no coverage of the Spring composition root, the REST
layer, the DTO layer, the browser client, the console runner, the evaluation harness's actual
results, the utility layer, or any measured number. Section §5.9 tabulates every point where
the built system diverges from that spec, and why.

---

## Contents

**Part 0 — Orientation**
0.1 What the system does · 0.2 The shape of the problem: two hops, not one ·
0.3 Design axioms · 0.4 Runtime topology · 0.5 Technology inventory ·
0.6 Repository map · 0.7 How to read this document

**Part 1 — Phase 1: Ingest and Normalise**
1.0 The boundary · 1.1 `RawTableParser` · 1.2 `SchemaMapper` · 1.3 The mapping format ·
1.4 `CanonicalField` and `CanonicalRecord` · 1.5 `CanonicalRecordFactory` · 1.6 `MoneyUtils` ·
1.7 `FeeMath` · 1.8 `DateUtils` · 1.9 `JaroWinkler` · 1.10 `PreMatchValidator` ·
1.11 `RefundLinker` · 1.12 `PreprocessService` · 1.13 `PoolBuilder` and `SourcePool`

**Part 2 — Phase 2: The Two-Hop Deterministic Pipeline**
2.0 The chain model
*Hop 1 — ledger → gateway, 1:1:* 2.1 Candidate generation · 2.2 `CandidateFilter` ·
2.3 `GlobalAssigner` · 2.4 `OrphanDetector` · 2.5 The six Hop 1 checks · 2.6 The evidence model ·
2.7 `StatusAssigner` · 2.8 `Hop1Pipeline`
*Hop 2 — batch → bank credit, Many:1:* 2.9 `SettlementGrouper` · 2.10 Hop 2 candidate sources ·
2.11 `Hop2CandidateFilter` · 2.12 `Hop2GlobalAssigner` · 2.13 The four Hop 2 checks ·
2.14 `Hop2StatusAssigner` · 2.15 Bank-side orphans · 2.16 `Hop2Pipeline` ·
2.17 `CombinedStatusAssigner` · 2.18 Determinism inventory

**Part 3 — Phase 3: The AI Review Layer**
3.0 The boundary · 3.1 `ExceptionCaseAssembler` · 3.2 `FinancialImpactCalculator` ·
3.3 `AiPromptBuilder` · 3.4 The closed vocabularies · 3.5 `GeminiLlmClient` ·
3.6 Security posture of the AI leg · 3.7 `AiReviewService` · 3.8 `AiReviewPrinter` ·
3.9 What Phase 3 deliberately does not do

**Part 4 — Phase 4: Orchestration, Reporting, API, UI, and Measured Accuracy**
4.1 `ReconEngine` · 4.2 `ReconRun` · 4.3 Console mode · 4.4 The HTTP layer ·
4.5 The browser client · 4.6 Ground truth and the evaluation harness ·
**4.7 The measured run** · **4.8 The honest exception list**

**Part 5 — Cross-cutting Concerns**
5.1 Configuration reference · 5.2 Complete exception, evidence and flag catalogue ·
5.3 Spring wiring · 5.4 Degradation matrix · 5.5 Performance characteristics ·
5.6 Security posture · 5.7 Testing posture · 5.8 Known limitations and documentation drift ·
5.9 Delta versus the original design spec · 5.10 Production roadmap

**Appendices**
A File inventory · B Running it · C Reconciling your own three feeds · D Glossary

> **If you only read three sections:** §0.2 for why there are two hops, §4.7 for what the
> system actually scored, and §4.8 for the eight cases it got wrong and why.

---

# PART 0 — ORIENTATION

## 0.1 What the system does

Three financial feeds describe the same money from three vantage points and never agree:

| Feed | Who writes it | What it claims |
|---|---|---|
| **Ledger** | the merchant's own books | "we took ₹X from customer C on day D" |
| **Gateway** | the payment processor | "we captured ₹X, kept ₹f in fees, and put the rest in batch S" |
| **Bank statement** | the settling bank | "₹Y landed in your account on day E, reference UTR" |

Reconciliation is the act of proving that a row in the first feed is the same money as a row
in the second, that the second's arithmetic is honest, and that the second's promised payout
actually arrived in the third. Where the proof fails, the system must say *precisely* how it
failed, in a vocabulary a finance operator can act on — not "mismatch", but
`FEE_OVERCHARGE`, `SETTLEMENT_PARTIAL_MISMATCH`, `UTR_IDENTITY_MISMATCH`.

The agent closes that loop end to end on a batch of records, reports its match rate, and
publishes the exceptions it could **not** resolve, with a measured precision and recall
against a labelled ground truth.

## 0.2 The shape of the problem: two hops, not one

The naive framing is "match three files". That is wrong, and the wrongness is structural.

**Hop 1 — Ledger → Gateway — is 1:1 at transaction grain.** One ledger row corresponds to at
most one gateway capture. The questions are: is this the same payment, and did the gateway's
fee arithmetic hold?

**Hop 2 — Gateway → Bank — is Many:1 at payout grain.** A bank credit is *never* one
transaction. It is the net proceeds of a whole settlement batch: forty captures, minus their
MDR, minus GST on that MDR, minus TDS, minus any refunds netted out in the same cycle, paid
as one line with one UTR. Matching a bank credit against individual gateway rows is a
category error — the amounts cannot be equal, because one is a sum of nets and the other is a
gross.

So the pipeline must **change its unit of analysis between the hops**. Hop 2 does not
reconcile records; it reconciles `SettlementGroup`s that Hop 1's output was first folded into.
Everything downstream — statuses, evidence, exceptions, financial impact — carries that
grain change with it, which is why there are two parallel status enums (`Hop1Status`,
`Hop2Status`) and a third (`CombinedStatus`) whose only job is to resolve them into one
answer per record.

```
    LEDGER              GATEWAY                        BANK
    (JSON)               (CSV)                        (XLSX)
      │                    │                             │
      │  1:1, per txn      │  Many:1, per payout batch   │
      └────── HOP 1 ───────┤                             │
                           ├───── group by settlement_id │
                           │                             │
                           └────────── HOP 2 ────────────┘
```

## 0.3 Design axioms

These are not aspirations; each is enforced by a specific mechanism named in the right-hand
column, and each has a section in this document.

| # | Axiom | Enforced by |
|---|---|---|
| 1 | **Money is an integer count of paise.** No `double` touches a monetary value, ever. | `MoneyUtils`, `long` fields throughout `CanonicalRecord` (§1.8) |
| 2 | **Absence is a first-class answer.** "We could not check" is not "it passed". | three-tier `EvidenceCategory` PASS/FAIL/UNAVAILABLE (§2.6) |
| 3 | **Never fabricate a field.** A column the source does not have stays `null`. | `CanonicalRecordFactory`, `SchemaMapping` (§1.6) |
| 4 | **Every verdict shows its work.** No status is emitted without the `Evidence` list that produced it. | `Hop1Result` / `Hop2Result` carry evidence; UI renders it (§2.6, §4.5) |
| 5 | **The same input produces the same output, byte for byte.** | ordered collections everywhere, fully-specified comparators, injected reference date (§2.20) |
| 6 | **The LLM cannot change a number.** It may explain, never compute or overrule. | Phase 3 has no write path into Phase 2 results (§3.1) |
| 7 | **Two records are the same record only if they are the same object.** | `CanonicalRecord` / `SettlementGroup` keep identity equality; `IdentityHashMap` throughout (§2.20) |
| 8 | **Accuracy is measured, not claimed.** | `GroundTruth` + `ExceptionEvaluator`, four-outcome confusion matrix (§4.6) |
| 9 | **Degrade, never crash.** Every optional leg has a defined "off" behaviour that leaves the deterministic result intact. | degradation matrix (§5.4) |
| 10 | **The screen computes nothing.** Not one figure in the browser is derived client-side. | `app.js` header doctrine (§4.5) |

## 0.4 Runtime topology

One JAR, two entry modes, one engine. `recon.console` decides which.

```
                        ┌──────────────────────────────────────────┐
                        │           Application (main)             │
                        └───────────────────┬──────────────────────┘
                                            │
              recon.console=true            │        recon.console=false (default)
        ┌───────────────────────────────────┴────────────────────────────────┐
        ▼                                                                    ▼
┌──────────────────┐                                        ┌────────────────────────────┐
│   DemoRunner     │                                        │  Tomcat :8080              │
│ CommandLineRunner│                                        │  ReconController  (/api/*) │
│ prints 4 report  │                                        │  static/  (index.html, js) │
│ sections, exits  │                                        └──────────────┬─────────────┘
└────────┬─────────┘                                                       │
         │                                                                 │
         └──────────────────────────┬──────────────────────────────────────┘
                                    ▼
                       ┌────────────────────────┐
                       │      ReconEngine       │  ← the only place the phases are sequenced
                       └───────────┬────────────┘
                                   │
   ┌────────────┬──────────────────┼──────────────────┬───────────────┐
   ▼            ▼                  ▼                  ▼               ▼
Preprocess   Hop1Pipeline    Hop2Pipeline      AiReviewService  ExceptionEvaluator
(Phase 1)    (Phase 2a)      (Phase 2b)        (Phase 3)        (Phase 4 accuracy)
```

`ReconEngine` is deliberately the single sequencing point. The console runner and the HTTP
controller both call `engine.run(...)` and differ only in how they obtain the three file paths
and what they do with the returned `ReconRun`. There is no second implementation of the
pipeline order, so console output and API output cannot drift apart — a property that was
verified by running both on the same feed and diffing the numbers (§4.7).

## 0.5 Technology inventory

| Concern | Choice | Version | Why this one |
|---|---|---|---|
| Language | Java | 17 | records, sealed-ish enums, `switch` expressions |
| Framework | Spring Boot | 3.2.5 | DI + embedded Tomcat + `CommandLineRunner` in one starter |
| Web | `spring-boot-starter-web` | 3.2.5 | REST + static resource serving |
| JSON | Jackson `databind` + `jsr310` | Boot-managed | feed parsing, LLM payloads, DTO serialisation, `LocalDate` support |
| CSV | OpenCSV | 5.9 | quoted-field and embedded-comma handling |
| XLSX | Apache POI `poi-ooxml` | 5.2.5 | the bank statement is a real spreadsheet |
| PDF | PDFBox | 3.0.2 | `PdfParser` exists; **not wired into the format router** (§5.8) |
| String similarity | Apache `commons-text` | 1.11.0 | Jaro–Winkler for the weakest matcher tier |
| LLM | Gemini Interactions API | `gemini-3.1-flash-lite` | free-tier quota is per-model; see §3.5 |
| Build | Maven, `finalName=recon` | — | offline-capable (`mvn -o`) |
| Frontend | vanilla HTML/CSS/JS | — | zero build step; 631 lines of JS, no framework, no bundler |

There is **no database**. A run lives in `ReconRunStore`, an in-memory map. This is a
deliberate scope decision for a batch agent, revisited in §5.10.

## 0.6 Repository map

`src/main` is 19,977 lines across 32 packages.

```
com.recon
├── Application.java                    Spring entry point, mode switch
├── ai/                                 PHASE 3 — advisory layer
│   ├── AiReviewService, AiPromptBuilder, AiReviewPrinter
│   ├── ExceptionCaseAssembler, FinancialImpactCalculator
│   ├── LlmClient (interface), GeminiLlmClient
│   └── model/                          ExceptionCase, AiExplanation, AiReviewReport, …
├── config/
│   ├── ReconConfig                     18 tunables + defaults() + rate card
│   └── ReconBeansConfig                the composition root — 27 @Bean methods
├── demo/DemoRunner                     console mode
├── engine/
│   ├── ReconEngine                     phase sequencing, timing
│   └── ReconRun                        one run's complete output
├── eval/                               PHASE 4 — accuracy measurement
│   ├── GroundTruth (25 labels), ExceptionEvaluator
│   ├── EvaluationReport, EvaluationPrinter
├── ingest/                             PHASE 1
│   ├── RawTableParser + Csv/Json/Xlsx/Pdf parsers
│   ├── SchemaMapper + ManualSchemaMapper + LlmSchemaMapper (unwired)
│   ├── SchemaMapping, ColumnMapping, TransformType, ValueNormalizer
│   ├── CanonicalField, CanonicalRecordFactory, RawTable, SourceRegistrar
├── matching/
│   ├── PoolBuilder, SourcePool
│   ├── hop1/  CandidateGenerator, CandidateFilter, GlobalAssigner, OrphanDetector
│   │   └── candidates/ ExactKeySource, FuzzyAmountDateSource, TextSimilaritySource
│   └── hop2/ SettlementGrouper, Hop2CandidateGenerator, Hop2CandidateFilter,
│       │      Hop2GlobalAssigner
│       └── candidates/ SettlementIdNarrationSource, SettlementUtrSource,
│                       FuzzySettlementSource
├── model/                              CanonicalRecord, Evidence, CandidatePair, …
│   ├── enums/                          EvidenceType (48), PairingMethod, PreMatchFlag, …
│   ├── hop1/ + hop1/enums/             Hop1Result, Hop1Status, Hop1Exception, OrphanType
│   └── hop2/ + hop2/enums/             SettlementGroup, Hop2Result, CombinedStatus, …
├── pipeline/
│   ├── hop1/ Hop1Pipeline, Hop1Report, ReportPrinter
│   └── hop2/ Hop2Pipeline, Hop2Report, Hop2ReportPrinter
├── preprocess/ PreprocessService, PreMatchValidator, RefundLinker, PreparedSource,
│               PreMatchReport, RefundLinkage
├── util/ MoneyUtils, DateUtils, FeeMath, JaroWinkler
├── validation/
│   ├── hop1/ ValidationEngine, StatusAssigner + checks/ (6)
│   └── hop2/ Hop2ValidationEngine, Hop2StatusAssigner, CombinedStatusAssigner + checks/ (4)
└── web/
    ├── ReconController (8 endpoints), ReconRunStore, ReconDtoMapper
    └── dto/ SummaryDto, ExceptionRowDto, CaseDetailDto, RecordDto
```

`com.recon.validation` and `com.recon.pipeline` are namespace-only — neither holds a `.java`
file directly.

Resources:

```
src/main/resources
├── application.yml                     64 lines
├── data/  ledger.json (3830 lines) · gateway.csv · bank_statement.xlsx
├── mappings/ demo_ledger · demo_gateway · demo_bank  (.mapping.json)
└── static/ index.html (257) · app.js (631) · styles.css (498)
```

## 0.7 How to read this document

Parts 1–4 follow the four phases in execution order. Each phase section states its
**boundary** (what it may and may not do) before describing mechanism, because most of the
interesting decisions in this system are prohibitions rather than features. Part 5 covers what
cuts across phases: configuration, the complete exception catalogue, security, performance,
measured limits, and what would have to change for production. Appendices are operational.

Class names link to their file. Line references are given where a specific behaviour would
otherwise be hard to find.

---

# PART 1 — PHASE 1: INGEST AND NORMALISE

## 1.0 The boundary

Phase 1's contract: **turn arbitrary tabular files into a homogeneous list of
`CanonicalRecord`s, and add nothing that was not in the file.**

Three prohibitions are load-bearing:

1. **No matching happens here.** Phase 1 does not know what a "match" is. It has no access to
   another source's records while it maps one. (One exception, scoped and deliberate:
   `RefundLinker` runs *within* one source, linking refund children to their parents — §1.10.)
2. **No field is invented.** If a source has no `tds_inr` column, `tdsDeducted` is `null`, and
   every downstream check that needs it must emit `UNAVAILABLE`, not assume zero. A fabricated
   zero would silently convert "we cannot verify TDS" into "TDS is correct".
3. **Schema detection is separated from row parsing.** These are two independent strategy
   interfaces (`RawTableParser`, `SchemaMapper`) because the axes vary independently: a CSV can
   have any headers, and any headers can arrive in any file format.

```
  file ──▶ RawTableParser ──▶ RawTable ──▶ SchemaMapper ──▶ SchemaMapping
                              (headers +      │              (column → canonical field
                               String rows)   │               + transform)
                                              ▼
                                     CanonicalRecordFactory
                                              │
                                              ▼
                                    List<CanonicalRecord>
                                              │
                                      PreMatchValidator (flags)
                                      RefundLinker      (intra-source links)
                                              ▼
                                       PreparedSource
```

## 1.1 `RawTableParser` — format strategy

```java
public interface RawTableParser {
    boolean supports(FileFormat format);
    RawTable parse(Path file);
}
```

`RawTable` is a deliberately dumb value: `sourceName`, `List<String> headers`,
`List<Map<String,String>> rows`. **Everything is a String.** No parser attempts type
inference, because type inference is exactly the decision the `SchemaMapping` exists to make
explicitly. A parser that guessed `"01/02/2026"` was a date would be guessing the day/month
order too.

Four implementations, selected by `SourceRegistrar.selectParser` on the `FileFormat` from the
descriptor:

| Parser | Lines | Format | Notes |
|---|---|---|---|
| `CsvParser` | 104 | `CSV` | OpenCSV; handles quoted fields, embedded commas, ragged rows |
| `JsonParser` | 109 | `JSON` | Jackson; accepts a top-level array of flat objects. Header set is the **union** of keys across rows, so a row missing a key yields `null`, not a shifted row |
| `XlsxParser` | 94 | `XLSX` | POI; first sheet, first row as header. Numeric and date cells are rendered to their String form so the mapping still owns interpretation |
| `PdfParser` | 119 | `PDF` | PDFBox text extraction. **Present but not reachable** — see below |

`PdfParser` is dead code by routing, not by intent: `ReconEngine.formatOf(Path)` maps
extensions to `FileFormat` and has no `.pdf` branch, so a `.pdf` argument falls through to the
CSV default and fails there. The class was built against the original spec's PDF path (which
also required an LLM to interpret free-form statement text) and is retained because the
extraction half is complete. This is recorded honestly rather than removed: see §5.8.

**`FileFormat`** — `CSV`, `JSON`, `XLSX`, `PDF`.
**`SourceType`** — `LEDGER`, `GATEWAY`, `BANK`. The type is what tells downstream code which
role a feed plays; it is *not* inferred from filename.
**`SourceDescriptor`** — `(sourceName, SourceType, FileFormat, Path)`. The `sourceName` is the
mapping-lookup key (`demo_ledger`, `demo_gateway`, `demo_bank`), which is why the upload
endpoint must register user mappings under exactly those three names (§4.4).

## 1.2 `SchemaMapper` — mapping strategy

```java
public interface SchemaMapper {
    SchemaMapping mapFor(RawTable table);
}
```

### `ManualSchemaMapper` (110 lines) — the only wired implementation

Loads `mappings/<sourceName>.mapping.json` from the classpath, caches it in a
`Map<String,SchemaMapping>`, and exposes two mutators used by the upload path:

- `register(String sourceName, SchemaMapping mapping)` — install a mapping supplied at runtime
- `unregister(String sourceName)` — drop it

Both run endpoints clear all three source names before ingest. That is not tidiness: without
it, a mapping uploaded for someone else's headers would still be installed when the labelled
demo batch next runs, silently rewriting the demo feed's interpretation and corrupting the
published accuracy figure. The clear-then-register discipline is the reason the accuracy number
on `/api/evaluation` is trustworthy after an arbitrary upload.

### `LlmSchemaMapper` (129 lines) — present, deliberately unwired

The original design had an LLM inspect the header row plus `SAMPLE_ROW_COUNT = 5` sample rows
and emit a `SchemaMapping`, falling back to `ManualSchemaMapper` when no key was configured
(`API_KEY_ENV = "RECON_LLM_API_KEY"`). The class is complete but **is not returned by any
`@Bean`**: `ReconBeansConfig.schemaMapper()` returns a bare `ManualSchemaMapper`, typed
concretely so the controller can inject it for `register`/`unregister`.

This was a scope decision, and it has a visible consequence worth stating: `ReconEngine`'s
`mappingStrategy()` tests `schemaMapper instanceof LlmSchemaMapper`, that test now never
matches, and every run therefore reports its mapping strategy honestly as
`"deterministic mapping file"`. Before the bean change the same method claimed
`"LLM (with deterministic fallback)"` on runs where the LLM had never been consulted.

The original spec was emphatic that the LLM is *"a one-time schema detector"* and never a
row-level participant — *"This is not optional — this is a hard architectural boundary."* The
built system honours that boundary trivially, by not invoking an LLM in Phase 1 at all.

## 1.3 The mapping format

`SchemaMapping` is `Map<String sourceColumn, ColumnMapping>`. `ColumnMapping` is
`(CanonicalField canonicalField, TransformType transform, String format, Map<String,String> valueMap)`.

`TransformType` has exactly six members, each with a stable JSON name:

| JSON name | Effect |
|---|---|
| `none` | pass the trimmed String through |
| `rupees_to_paise` | `MoneyUtils.rupeesToPaise` → `Long` paise |
| `parse_date` | `LocalDate.parse` with the mapping's `format` (e.g. `yyyy-MM-dd`) |
| `status_normalize` | → `TransactionStatus`, optional `value_map` applied first |
| `payment_method_normalize` | → `PaymentMethod` |
| `transaction_type_normalize` | → `TransactionType` |

A closed vocabulary of six is a design choice: an open transform language would make mapping
files executable, and an uploaded mapping file is untrusted input.

### The three bundled mappings

The demo feeds' actual column names, verbatim from `src/main/resources/mappings/`:

**`demo_ledger.mapping.json`** (10 columns)

| source column | canonical field | transform |
|---|---|---|
| `ledger_txn_id` | `payment_id` | none |
| `order_id` | `order_id` | none |
| `amount_inr` | `gross_amount` | rupees_to_paise |
| `currency` | `currency` | none |
| `payment_method` | `payment_method` | payment_method_normalize |
| `transaction_date` | `transaction_date` | parse_date `yyyy-MM-dd` |
| `transaction_type` | `transaction_type` | transaction_type_normalize |
| `status` | `status` | status_normalize, `value_map` SUCCESS→CAPTURED, FAILED, REFUNDED, PENDING |
| `refund_amount_inr` | `adjustment_amount` | rupees_to_paise |
| `remarks` | `description` | none |

**`demo_gateway.mapping.json`** (17 columns) — the ledger set plus
`reference_txn_id→reference_payment_id`, `settlement_id→settlement_id`,
`settlement_date→settlement_date`, **`settlement_utr→utr`**, `fee_inr→mdr_fee`,
`gst_inr→gst_on_mdr`, `tds_inr→tds_deducted`, `net_amount_inr→net_amount`.

**`demo_bank.mapping.json`** (6 columns) — `bank_reference→payment_id`,
`value_date→transaction_date`, `credit_amount_inr→gross_amount`, `currency`, **`utr→utr`**,
`description→description`.

Two things in that bank mapping carry the whole of Hop 2:

- **`utr→utr`**, not `settlement_id→utr`. The bank's UTR and the gateway's `settlement_utr`
  share one namespace, so `SettlementUtrCheck` can actually confirm identity. An earlier
  revision mapped the gateway's settlement *id* into the bank's `utr` slot, which made every
  batch fail the UTR check and pinned `FULLY_RECONCILED` at zero.
- The bank carries **no `order_id` and no `settlement_id` column at all**. It has a UTR and a
  free-text `description`. That absence is the entire reason
  `SettlementIdNarrationSource` exists (§2.10): the only place a batch id appears on the bank
  side is inside prose.

## 1.4 `CanonicalField` and `CanonicalRecord`

`CanonicalField` (in `com.recon.ingest`) is the closed 18-member target vocabulary:

```
ORDER_ID  PAYMENT_ID  SETTLEMENT_ID  UTR
GROSS_AMOUNT  NET_AMOUNT  MDR_FEE  GST_ON_MDR  TDS_DEDUCTED  ADJUSTMENT_AMOUNT
CURRENCY  TRANSACTION_DATE  SETTLEMENT_DATE
STATUS  PAYMENT_METHOD  TRANSACTION_TYPE
DESCRIPTION  REFERENCE_PAYMENT_ID
```

`CanonicalRecord` (268 lines) is the single row type every phase after ingest speaks. Its
monetary fields are `Long` (nullable box, integer paise); its dates are `LocalDate`; its
categoricals are enums. It also carries provenance and mutable annotation state:

- `sourceName`, `sourceRowNumber` — provenance. Every exception in the system is addressable
  as `<source>#<row>`, which is what makes an exception clickable in the UI and traceable back
  to a line in the original file.
- `preMatchFlags` — `Set<PreMatchFlag>`, populated in §1.9.
- `refundLinkage` — populated in §1.10.

### The identity-equality decision

`CanonicalRecord` **does not override `equals`/`hashCode`**. Neither does `SettlementGroup`.
Two rows with identical field values are *different records*, because in payments they usually
are: a genuine duplicate charge and a retry both produce byte-identical rows, and collapsing
them would delete the very anomaly the system exists to find.

The consequence propagates: every set and map keyed by a record uses
`IdentityHashMap` or `Collections.newSetFromMap(new IdentityHashMap<>())` — in
`GlobalAssigner`, `OrphanDetector`, `Hop2GlobalAssigner`, `SettlementGrouper`,
`Hop2Pipeline.combine`, and `ExceptionCaseAssembler`. Using a plain `HashSet` anywhere in that
list would silently drop a duplicate row and, worse, do so *consistently* — the bug would look
like a clean run.

## 1.5 `CanonicalRecordFactory` (155 lines)

Applies a `SchemaMapping` to a `RawTable`, one row at a time. Its rules:

- A source column with no mapping entry is **ignored**, not an error. Feeds routinely carry
  columns reconciliation does not care about.
- A mapped column absent from a given row leaves the canonical field `null`.
- A transform that throws (an unparseable date, a non-numeric amount) leaves that one field
  `null` and does not abort the row — one bad cell must not discard the other seventeen
  fields, which are still evidence.
- `sourceRowNumber` is assigned in file order, 1-based, before any filtering, so it is a
  stable citation into the original file even for rows that are later dropped from a pool.

## 1.6 Money: `MoneyUtils` (62 lines)

```java
public static Long rupeesToPaise(String rupees)   // BigDecimal, scale 2, HALF_UP, ×100
public static String paiseToRupeeString(Long paise)
```

`rupeesToPaise` parses through `BigDecimal` — never `Double.parseDouble` — and rounds
`HALF_UP` at two decimals before scaling by 100. `"1234.567"` becomes `123457` paise, not
`123456.69999999999`. It returns `null` for null/blank input rather than `0L`, preserving the
absence distinction from §1.0.

`paiseToRupeeString` is the *only* renderer of money in the system. The prompt builder, both
console printers, and the DTO mapper all route through it, which is what makes a figure in the
AI commentary character-for-character identical to the figure in the evidence table above it.

**No `double` appears in any monetary code path.** Percentages (MDR rates, GST, TDS) are
`double` in `ReconConfig`, but `FeeMath` immediately reduces them to a `long` paise
expectation, and every comparison downstream is integer.

## 1.7 `FeeMath` (44 lines)

The contracted-fee model, in four static methods:

```java
computeExpectedMdr(long grossAmount, ReconConfig config, PaymentMethod method)
computeGstOnMdr(long mdrAmount, ReconConfig config)
computeTds(long grossAmount, ReconConfig config)
withinFeeTolerance(long a, long b, ReconConfig config)
```

Two subtleties encoded here rather than in the checks:

- **GST is computed on the MDR the gateway actually charged, not on the MDR we expected.** If
  the gateway overcharged MDR and then applied 18% correctly to its own (wrong) figure, the
  GST check must **pass** and only the MDR check fail. Computing GST from the expected MDR
  would raise two exceptions for one root cause and make any frequency table lie.
- **TDS is computed on gross**, per §194-O, not on the net or on the fee.

## 1.8 Date arithmetic: `DateUtils` (126 lines)

```java
absDaysBetween(a, b)            // calendar, unsigned
daysBetween(from, to)           // calendar, signed
isBusinessDay(date)             // Mon–Fri
addBusinessDays(start, n)       // skips weekends
businessDaysBetween(from, to)   // signed; start-exclusive, end-inclusive
absBusinessDaysBetween(a, b)    // unsigned
```

Settlement cycles are quoted in **business** days ("T+2"), and a Friday capture settling on
Tuesday is on time, not three days late. So Hop 1 tolerances use calendar days (a transaction
date drifting over a weekend *is* suspicious) while every Hop 2 window uses business days.
Mixing them was a real bug class during development and the split method names exist to make
the mix visible at the call site.

`businessDaysBetween` is **start-exclusive, end-inclusive**, so
`businessDaysBetween(Mon, Tue) == 1`. The Hop 2 age ladder (§2.14) depends on that convention;
the inclusive/inclusive alternative would shift every overdue threshold by one.

**There is no holiday calendar.** Indian bank holidays are not modelled, so a payout spanning
one will read as one business day late. This is a known limitation, listed in §5.8 rather than
papered over with a fake calendar.

## 1.9 `JaroWinkler` (28 lines)

A thin wrapper over `commons-text`'s `JaroWinklerSimilarity`, null-safe, used only by
`TextSimilaritySource` (§2.2). Isolated behind our own class so the one dependency on a string
metric is a single import to change.

## 1.10 Pre-match validation: `PreMatchValidator` (152 lines)

Runs per source, before any cross-source work, and produces a `PreMatchReport`. It
**annotates**, never rejects: a flagged row still enters the pool and still gets matched. The
flags are context for a human reading an exception later.

`PreMatchFlag` — three members:

| Flag | Condition |
|---|---|
| `INTRA_SOURCE_DUPLICATE` | two rows in the *same* file share a composite key (order + payment + amount + date). Two identical rows in the ledger is a bookkeeping fault regardless of what the gateway says |
| `SIGN_ANOMALY` | a negative amount where the role forbids one |
| `DATE_ANOMALY` | a transaction date in the future relative to the injected reference date, or implausibly far past |

The report also builds two artefacts the matchers depend on:

- **Key coverage** — how many rows actually carry `order_id` / `payment_id` /
  `settlement_id` / `utr`. This is logged at INFO on every run
  (`keys(order=…, payment=…, settlement=…, utr=…)`) and is the fastest diagnostic for a broken
  mapping: a mapping typo shows up here as a coverage of 0 before it shows up as a match-rate
  collapse.
- **Amount frequency** — `Map<Long amountPaise, Integer count>`. This feeds the *uniqueness
  multiplier* in both fuzzy matchers (§2.2): an amount that occurs once in the file is far
  stronger evidence than one that occurs twenty times, and the fuzzy scorers are told the
  difference rather than guessing it.

## 1.11 Refund linking: `RefundLinker` (226 lines)

The one piece of Phase 1 that relates rows to each other — but only **within a single
source**, which keeps the no-matching boundary intact.

A refund is not a standalone event; it is a child of a capture. Linking them at ingest means
every later stage can ask "what refunds belong to this payment?" without re-deriving the
answer. Two strategies, in order:

1. **Key-based** (`RefundLinkMethod.KEY_BASED`) — the refund row's `reference_payment_id`
   names its parent's `payment_id`. Unambiguous; preferred.
2. **Fuzzy** — no reference id. Search within `FUZZY_REFUND_WINDOW_DAYS = 30` for a capture on
   the same order with a plausible amount. One survivor →
   `FUZZY_LINKED`; several → `FUZZY_LINKED_AMBIGUOUS`, which is deliberately *not* silently
   resolved. None → `UNLINKED`.

`RefundLinkage` records `(parentRecord, RefundLinkMethod, confidence)`. The
`FUZZY_LINKED_AMBIGUOUS` state is a real answer, not a failure: a report that says "this refund
might belong to either of two captures" is more useful than one that picks arbitrarily and
looks certain.

The linkage matters twice downstream: `RefundGroupCheck` (Hop 1, §2.5) needs the group to
compare refund totals across sources, and `SettlementSumCheck` (Hop 2, §2.13) needs to know
which refunds were netted out of a payout batch before it can decide whether a shortfall is
explained.

## 1.12 `PreprocessService` (58 lines) and `PreparedSource` (34 lines)

`PreprocessService` sequences Phase 1 for one source:

```
SourceRegistrar.ingest(descriptor)   → List<CanonicalRecord>
PreMatchValidator.validate(...)      → PreMatchReport (+ flags on records)
RefundLinker.link(...)               → refund linkages
PoolBuilder.build(...)               → SourcePool
                                     ⇒ PreparedSource(records, report, pool)
```

`PreparedSource` is the handoff type into Phase 2. `ReconEngine.prepare` calls this once per
source and nothing else in the system re-ingests.

## 1.13 Indexing: `PoolBuilder` (123 lines) and `SourcePool` (107 lines)

A `SourcePool` is a list of records plus four `LinkedHashMap` indexes — by `order_id`, by
`payment_id`, by `settlement_id`, by `utr` — each mapping a key to the list of records bearing
it, plus a date-sorted view supporting `lowerBound` / `upperBound` binary search for windowed
lookups.

Two details:

- The indexes are `LinkedHashMap`, not `HashMap`. Candidate generation iterates them, so
  iteration order is part of the output. `LinkedHashMap` makes that order *insertion* order —
  i.e. file order — which is stable across JVMs and JDK versions. A `HashMap` would make the
  candidate list, and therefore any tie-broken assignment, depend on hash layout.
- Records are sorted by `BY_DATE_THEN_ROW`:
  `comparing(getTransactionDate, nullsLast(naturalOrder())).thenComparingInt(getSourceRowNumber)`.
  Null dates sort last (they cannot participate in a date window), and the row-number tiebreak
  means the sort is total — no two records ever compare equal, so the sort is not merely
  stable but deterministic.

The date-window binary search is what keeps fuzzy matching from being O(n²) over the whole
file: a candidate search for a record dated D only visits records in
`[D - tolerance, D + tolerance]`.

---

# PART 2 — PHASE 2: THE TWO-HOP DETERMINISTIC PIPELINE

## 2.0 The chain model

Phase 2 is a chain of hops. Each hop is the same five-stage shape:

```
  A. CANDIDATE GENERATION   many-to-many, cheap, generous
  B. CANDIDATE FILTERING    domain rules that make a pairing impossible
  C. GLOBAL ASSIGNMENT      greedy, confidence-ordered, 1:1 commitment
  D. VALIDATION             independent checks emitting Evidence
  E. STATUS ASSIGNMENT      precedence over the evidence → one status + exception codes
```

The separation between A and C is the important one. Generation is allowed to be
over-inclusive — it proposes every plausible pair with a confidence score and never commits.
Assignment is the only stage that commits, and it does so globally, so a record cannot be
claimed twice and a *better* claim always wins over an earlier one. Fusing them (match greedily
as you generate) is the classic reconciliation bug: the first plausible pair wins by accident
of iteration order.

What differs between the hops is the **unit**: Hop 1 pairs `CanonicalRecord` ↔
`CanonicalRecord`; Hop 2 pairs `SettlementGroup` ↔ `CanonicalRecord` (a bank credit).

**Phase order is load-bearing.** Hop 2 consumes Hop 1's *report*, not the raw gateway pool,
because it needs to know which gateway rows Hop 1 could not pair (§2.9, pass 2). Running the
hops in parallel, or Hop 2 first, changes the answer.

---

## HOP 1 — LEDGER → GATEWAY (1:1, transaction grain)

### 2.1 Stage A — candidate generation

`CandidateGenerator` (in `matching.hop1`) holds an injected `List<CandidateSource>` and asks
each for its proposals. Spring supplies the list, so adding a matcher is one `@Bean` and no
edit to the generator.

```java
public interface CandidateSource {
    List<CandidatePair> generate(CanonicalRecord ledger, SourcePool gatewayPool,
                                 PreMatchReport gatewayReport, ReconConfig config);
}
```

`CandidatePair` carries `(ledger, gateway, confidence, PairingMethod, Map<String,Object> scoreDetail)`.
The `scoreDetail` map is the audit trail: every number that went into the confidence is written
down, and the UI renders it verbatim (§4.5). A confidence without its inputs is an opinion.

Three sources are wired for Hop 1, in descending trust:

#### `ExactKeySource` (85 lines) — `PairingMethod.EXACT_KEY` / `UTR_MATCH`

Tiered exact-key lookup with an explicit ambiguity story:

| Situation | Confidence |
|---|---|
| exactly one gateway row survives the primary key (`order_id`) | **1.00** |
| several survive the primary key — genuinely ambiguous | **0.85** each |
| resolved on the second key tier (`payment_id`) | **0.95** |
| resolved on `utr` (`PairingMethod.UTR_MATCH`) | **0.90** |

The "multiple survivors get 0.85 each" rule is the crux. The alternative — pick one and call it
1.00 — is how a duplicate charge disappears. Emitting all survivors at a *reduced* confidence
lets `GlobalAssigner` see the contest, commit the best one, and flag the pairing
`AMBIGUOUS_PAIR`, which is then capped by `ambiguousPairConfidenceCap` (§5.1).

#### `FuzzyAmountDateSource` (113 lines) — `PairingMethod.AMOUNT_DATE_FUZZY`

For rows with no usable key. Scored, not thresholded-then-guessed:

```
delta            = |ledger.gross − gateway.gross|                (paise)
tol              = config.amountTolerancePaise                   (200 = ₹2)
amount_score_raw = tol == 0 ? (delta == 0 ? 1 : 0)
                            : max(0, 1 − delta / tol)

uniqueness       = 1.0 / frequency(amount)      ← from PreMatchReport, §1.10
multiplier       = min(uniqueness × 2.0, 1.5)
amount_score     = min(amount_score_raw × multiplier, 1.0)

date_score       = { 0 → 1.0, 1 → 0.7, 2 → 0.4, 3 → 0.2, else → 0.0 }   (calendar days)

confidence       = 0.6 × amount_score + 0.4 × date_score
```

The **uniqueness multiplier** is the part that earns its keep. In a real feed, ₹499.00 appears
hundreds of times and ₹13,847.62 appears once. Treating those as equally strong evidence is what
lets one order's ledger row steal another's gateway capture. The multiplier rewards rarity, and
is capped at 1.5 so a unique amount is a strong hint, never a proof.

Every one of those intermediate values goes into `scoreDetail`.

#### `TextSimilaritySource` (70 lines) — `PairingMethod.TEXT_FUZZY`

Jaro–Winkler over `description`, with `SIMILARITY_THRESHOLD = 0.8` and confidence
`similarity × 0.4` — *deliberately capped low, because text is the weakest signal available.* A
perfect string match yields 0.40, which loses to any keyed pairing and to most fuzzy
amount/date pairings. It exists to break ties and to surface something rather than nothing when
a feed has no ids at all; it should never decide a match on its own.

### 2.2 Stage B — `CandidateFilter` (66 lines)

Three hard rules. These are not scores; they make a pairing *impossible* and remove it.

1. **Transaction type must agree.** A `PAYMENT` may only pair with a `PAYMENT`; a `REFUND` only
   with a `REFUND`. Without this, a refund row beats its own capture on the "later transaction
   date" tiebreak and the capture goes unmatched — a bug that actually occurred before
   `transaction_type` was mapped.
2. **A terminal `FAILED` gateway row is rejected unless the ledger row is also `FAILED`.** A
   declined charge is not the counterpart of a successful ledger entry.
3. **An already-linked refund child is rejected — unless the ledger row is itself the refund.**
   The exemption is the whole subtlety: a linked refund child normally nets inside its parent's
   group and must not be paired independently, but when the ledger genuinely records that
   refund as its own row, that pairing is exactly right.

> Rule 3's exemption superseded an earlier absolute rule. `CandidateFilterTest.rejectsLinkedRefundChild`
> still encodes the old behaviour and fails; the test is stale, not the code (§5.7).

### 2.3 Stage C — `GlobalAssigner` (122 lines)

Greedy, confidence-descending, with a **fully specified** total order. Sort all surviving
candidates, walk the list, commit a pair only if neither side is already claimed. Claimed sets
are `Collections.newSetFromMap(new IdentityHashMap<>())` for the reason in §1.4.

`CANDIDATE_ORDER`, in order:

1. `confidence` **descending**
2. later gateway `transactionDate` (`nullsFirst`)
3. lexicographically higher gateway `paymentId` (`nullsFirst`)
4. lower gateway `sourceRowNumber`
5. lower ledger `sourceRowNumber`

Tiebreaks 2 and 3 encode a domain judgement: when two gateway rows tie for one ledger row, the
*later* capture with the *higher* id is the one that actually stuck — a retry's second attempt is
the real charge. Tiebreaks 4 and 5 exist purely so no tie can survive; the source carries a
plain-language note on them:

```java
// Tiebreaks 4 & 5 — Galti se 2 entry chad gyi ledger mai but gateway mai 1 hi hai
// so lower source number vali ledger ko assign kardo
```

A total order matters more than which order. If two candidates ever compared equal, the
committed pairing would depend on sort stability and upstream iteration order, and the run
would stop being reproducible.

**Output — `PairingResult`** (79 lines): `(ledger, gateway, confidence, PairingMethod, Set<PairingFlag>, scoreDetail)`.
`isPaired()` is false when nothing was committed.

`PairingFlag` — four members:

| Flag | Meaning |
|---|---|
| `MULTIPLE_CAPTURES_SAME_ORDER` | more than one gateway capture bore this order id |
| `AMBIGUOUS_PAIR` | the winning candidate had a genuine rival; confidence gets capped |
| `PAYMENT_RETRY_AMBIGUITY` | retry pattern detected |
| `MULTIPLE_BANK_CREDITS_SAME_UTR` | Hop 2's analogue |

### 2.4 `OrphanDetector` (117 lines) — the gateway side

Hop 1 iterates ledger rows, so an unpaired *ledger* row is naturally `UNMATCHED`. An unpaired
*gateway* row is invisible unless something looks for it — and it is often the more expensive
error, because it is money the gateway says it took.

`OrphanDetector` walks the gateway pool, skipping records that are claimed, that are linked
refund children, or that are terminal `FAILED`, and then **classifies** what remains rather
than lumping it into one bucket. `OrphanType` — four members, each a different investigation:

| Type | Condition | Severity | What it means |
|---|---|---|---|
| `DUPLICATE_CHARGE_SUSPECTED` | its `order_id` belongs to an order that *was* paired | HIGH | the customer may have been charged twice |
| `ORPHAN_REFUND` | a `REFUND` row with no linkable parent | MEDIUM | we refunded something we cannot find |
| `UNIDENTIFIABLE_GATEWAY_RECORD` | both `order_id` and `payment_id` null | MEDIUM | a data-quality break, not necessarily a money break |
| `MISSING_IN_LEDGER` | everything else | HIGH | the books never recorded a real capture |

Four distinct tags, four distinct investigations. "Orphan: 5" tells an operator nothing.

### 2.5 Stage D — `ValidationEngine` (45 lines) and the six Hop 1 checks

```java
public interface ValidationCheck {
    List<Evidence> check(PairingResult pairing, RefundLinkage ledgerLinkage,
                         RefundLinkage gatewayLinkage, ReconConfig config, LocalDate today);
}
```

`ValidationEngine` holds an injected `List<ValidationCheck>` and concatenates their evidence.
Checks are **independent and produce no statuses** — they cannot see each other's output and
cannot decide a verdict. That independence is what makes the precedence rules in §2.7 a single
readable place rather than scattered `if` chains.

#### Check 1 — `AmountCheck` (55 lines)

Compares ledger `gross_amount` to gateway `gross_amount`.
→ `AMOUNT_EXACT` (PASS) or `AMOUNT_MISMATCH` (FAIL). Either amount null → UNAVAILABLE.

#### Check 2 — `FeeArithmeticCheck` (188 lines) — five sub-checks

The largest Hop 1 check, and the one with the most evidence types, because "the fees are wrong"
has five genuinely different causes:

| Sub-check | Compares | PASS / FAIL / UNAVAILABLE |
|---|---|---|
| 2a MDR | reported `mdr_fee` vs `FeeMath.computeExpectedMdr(gross, rate card, method)` within `feeTolerancePaise` | `MDR_VALID` / `MDR_OVERCHARGE` \| `MDR_UNDERCHARGE` / `MDR_DATA_UNAVAILABLE` |
| 2b GST | reported `gst_on_mdr` vs 18% **of the MDR actually charged** | `GST_VALID` / `GST_MISMATCH` / `GST_DATA_UNAVAILABLE` |
| 2c TDS | reported `tds_deducted` vs 1% of gross (§194-O) | `TDS_VALID` / `TDS_MISMATCH` / `TDS_DATA_UNAVAILABLE` |
| 2d net vs contract | reported `net_amount` vs `gross − expectedMdr − expectedGst − expectedTds` | `NET_VS_CONTRACT_VALID` / `NET_VS_CONTRACT_MISMATCH` / `NET_DATA_UNAVAILABLE` |
| 2e internal consistency | `gross − reportedMdr − reportedGst − reportedTds` vs reported `net` | `FEE_INTERNALLY_CONSISTENT` / `FEE_INTERNALLY_INCONSISTENT` / `INTERNAL_CONSISTENCY_CHECK_SKIPPED` |

2d and 2e are not redundant, and the difference is the point:

- **2d fails** → the gateway's numbers add up, but to the wrong contract. That is a *rate card
  dispute*: someone is charging a rate we did not agree to.
- **2e fails** → the gateway's numbers do not add up to its own stated net. That is a *bug or
  tampering* on their side, independent of what the contract says.

Same rupees, completely different escalation path. Collapsing them into one
`FEE_MISMATCH` would destroy that distinction.

Every FAIL writes `expected`, `actual` and `delta` into its `Evidence` detail map. The
`"delta"` key is what `FinancialImpactCalculator` reads to price the exception (§3.3), so this
is not decoration — it is the input to the money figure on the scoreboard.

#### Check 3 — `DateAlignmentCheck` (61 lines)

Calendar-day distance between ledger and gateway `transaction_date`, graded against
`dateToleranceDays` (default 3):
`DATE_EXACT` (0) → `DATE_CLOSE` → `DATE_DRIFT` → `DATE_DISTANT` (FAIL, beyond tolerance).

A graded ladder rather than a boolean because a one-day drift is normal (timezone, cutoff) and
a thirty-day drift is a different event entirely.

#### Check 4 — `StatusAgreementCheck` (86 lines)

Cross-tabulates ledger `status` × gateway `status`:

- agree → `STATUS_AGREE` (PASS)
- ledger `REFUNDED` while gateway `CAPTURED`, with a linked refund present → `STATUS_AGREE_WITH_REFUND` (PASS). This is *correct* bookkeeping, not a conflict, and treating it as one would flood the queue with false positives on every refunded order.
- ledger still `PENDING`/`CREATED` long after the gateway captured → `STATUS_CONFLICT_STALE_LEDGER` (FAIL). A distinct type because the remedy is "close the ledger entry", not "investigate the payment".
- otherwise disagreeing → `STATUS_CONFLICT` (FAIL)

#### Check 5 — `PaymentMethodCheck` (49 lines)

`PAYMENT_METHOD_MATCH` / `PAYMENT_METHOD_MISMATCH` / `PAYMENT_METHOD_DATA_UNAVAILABLE`.
Cheap, and a mismatch is a strong signal that the pairing itself is wrong — a UPI ledger row
paired to a credit-card capture is probably two different payments, not one mislabelled one.

#### Check 6 — `RefundGroupCheck` (128 lines)

The only check that reasons over a *set* of rows: the refund children linked to each side in
§1.11.

- refund in the ledger, none in the gateway → `REFUND_MISSING_IN_GATEWAY` (FAIL)
- refund in the gateway, none in the ledger → `REFUND_MISSING_IN_LEDGER` (FAIL) — an
  **unrecorded** refund, money that left without a book entry
- both present, totals differ → `REFUND_AMOUNT_MISMATCH` (FAIL)
- both present and equal → `REFUND_AMOUNT_MATCH` (PASS)

### 2.6 The evidence model

```java
record Evidence(EvidenceType type, EvidenceCategory category,
                String message, Map<String,Object> detail)
```

`EvidenceCategory` has **three** members, and this is axiom 2 made concrete:

| Category | Meaning | Effect on status |
|---|---|---|
| `PASS` | checked, and it held | none |
| `FAIL` | checked, and it broke | raises an exception code |
| `UNAVAILABLE` | **could not be checked** — the data is not there | caps the verdict at `CLEAN_UNVERIFIED` |

The two-valued alternative forces every unavailable check into either PASS (a lie of omission —
"TDS verified" when there is no TDS column) or FAIL (a flood of false positives on every feed
with a missing column). Neither is acceptable in a report someone acts on. Three tiers let the
system say *"this row is clean as far as we could tell, and here is what we could not tell"* —
which is `CLEAN_UNVERIFIED`, a status with no analogue in a two-valued design.

`EvidenceType` has **48** members. The full catalogue is §5.2. The size is deliberate: each
type maps to one diagnosis, and the mapping from FAIL type → business exception code is a
single `switch` in `StatusAssigner`.

### 2.7 Stage E — `StatusAssigner` (114 lines)

Strict precedence, first match wins:

```
1. pairing not paired          → UNMATCHED,        codes = [MISSING_IN_GATEWAY]
2. any FAIL evidence           → EXCEPTION,        codes = mapFailToException(each FAIL)
                                                   + PAYMENT_RETRY_AMBIGUITY if the pairing
                                                     carried MULTIPLE_CAPTURES_SAME_ORDER
3. any UNAVAILABLE evidence    → CLEAN_UNVERIFIED, codes = []   + note naming what was unverifiable
4. otherwise                   → CLEAN_VERIFIED,   codes = []
```

`Hop1Status` — `CLEAN_VERIFIED`, `CLEAN_UNVERIFIED`, `EXCEPTION`, `UNMATCHED`.

The FAIL → exception mapping (verbatim from the `switch`):

| FAIL evidence type | `Hop1Exception` |
|---|---|
| `MDR_OVERCHARGE` | `FEE_OVERCHARGE` |
| `MDR_UNDERCHARGE` | `FEE_UNDERCHARGE` |
| `GST_MISMATCH` | `GST_ERROR` |
| `TDS_MISMATCH` | `TDS_ERROR` |
| `NET_VS_CONTRACT_MISMATCH` | `NET_AMOUNT_ERROR` |
| `FEE_INTERNALLY_INCONSISTENT` | `FEE_ARITHMETIC_ERROR` |
| `AMOUNT_MISMATCH` | `AMOUNT_MISMATCH` |
| `STATUS_CONFLICT` | `STATUS_CONFLICT` |
| `STATUS_CONFLICT_STALE_LEDGER` | `STALE_LEDGER_STATUS` |
| `DATE_DISTANT` | `DATE_ANOMALY` |
| `PAYMENT_METHOD_MISMATCH` | `PAYMENT_METHOD_MISMATCH` |
| `REFUND_MISSING_IN_GATEWAY` | `REFUND_NOT_FOUND` |
| `REFUND_MISSING_IN_LEDGER` | `UNRECORDED_REFUND` |
| `REFUND_AMOUNT_MISMATCH` | `REFUND_DISCREPANCY` |

**A known behavioural limit, stated plainly:** `PAYMENT_RETRY_AMBIGUITY` is only added *inside*
branch 2. A retry whose arithmetic is otherwise clean therefore never raises the retry code —
it lands on `CLEAN_VERIFIED` and the flag is dropped. This is one of the three measured false
negatives in §4.8, and it was left in place by decision rather than patched.

### 2.8 `Hop1Pipeline` (125 lines) and `Hop1Report` (82 lines)

```
for each ledger record:
    A  CandidateGenerator.generate(...)
    B  CandidateFilter.retain(...)
       ↓ (all survivors, all records)
    C  GlobalAssigner.assign(allCandidates)          ← global, once
    ↓
    OrphanDetector.detect(gatewayPool, pairings, linkage)
    ↓
for each pairing:
    D  ValidationEngine.validate(...)  → List<Evidence>
    E  StatusAssigner.assign(...)      → Hop1Result
```

`Hop1Report` carries `results`, `orphans`, and an `EnumMap<Hop1Status,Integer>` status count
**pre-seeded with every status at 0** — so a status that did not occur prints as `0` rather
than vanishing. An absent line and a forgotten line are indistinguishable to a reader.

---

## HOP 2 — SETTLEMENT BATCH → BANK CREDIT (Many:1, payout grain)

### 2.9 The grain change — `SettlementGrouper` (287 lines)

A settlement batch is a **gateway-side fact**: its members are every gateway row the gateway
says it paid out under that `settlement_id`. Crucially, that is *not* the same set as "the rows
Hop 1 managed to pair". Hence **two passes**:

**Pass 1 — every record Hop 1 PAIRED, regardless of its `Hop1Status`.** A fee-mismatched
record still needs its settlement verified, because "did the gateway charge correctly?" and
"did the bank actually pay?" are independent questions. Skipping the second for records that
failed the first would hide missing money behind a fee error.

**Pass 2 — every gateway record Hop 1 could *not* pair** (i.e. `Hop1Report.getOrphans()`). The
bank credits the whole batch whether or not our ledger knows about a capture. Leaving these out
would understate `expected` by exactly their nets and report the batch as short-paid money the
bank did in fact send. They are recorded as `SettlementGroup.getUnreconciledMembers()`, so the
batch can never be called fully verified — but the break itself stays Hop 1's to report as a
gateway orphan, and is **not double-counted** in Hop 2.

Two refinements inside pass 2:

- Refund-like orphans are skipped: a refund's money *leaves* the batch, and that deduction is
  already `SettlementSumCheck`'s job via `refund_sum_in_batch`. Adding it to `expected` as well
  would count the same rupees twice, in opposite directions.
- Pass 2 may **create** a bucket pass 1 never saw. A batch whose every member is unreconciled is
  still a real batch the bank paid.

Pass 2 deliberately reads `Hop1Report.getOrphans()` rather than the raw gateway pool, because
`OrphanDetector` has already removed terminal `FAILED` rows and linked refund children, and
claimed records are excluded by definition — so no member can be added twice.

Hop 1 `UNMATCHED` results are ledger rows with no gateway counterpart at all. There is nothing
to group, and they never enter Hop 2.

#### Three outcomes for `settlement_id`, not two

```java
private enum IdKind {
    BATCH,       // a real batch identifier — bucket the record
    SENTINEL,    // a placeholder such as PENDING_SETTLEMENT — no batch assigned yet
    ABSENT       // null or blank — the gateway never said which payout this went into
}
```

This is the **sentinel mechanism**, absent from the original spec entirely. Gateways write
placeholder strings into the settlement id column to mean "not batched yet". Treated as a batch
id, `"PENDING_SETTLEMENT"` becomes one giant fictitious batch containing every unbatched capture
across the file, whose expected sum matches no bank credit on earth — producing one enormous
false `SETTLEMENT_AMOUNT_MISMATCH` that swamps the report.

`ReconConfig.settlementIdSentinels` is the configurable token list:

```
PENDING_SETTLEMENT · PENDING · UNSETTLED · NOT_SETTLED · NONE · NA · N/A · -
```

`SENTINEL` → `unbatched` (a *statement* by the gateway, so it earns a **time-based** verdict).
`ABSENT` → `ungrouped` (a *data defect*, so it earns `NO_SETTLEMENT_ID`). Collapsing the two
would report a data-quality bug as a missing payout, or vice versa.

#### `SettlementGroup` (193 lines)

Grouping is into a `LinkedHashMap` keyed by settlement id — first-appearance order, hence
identical output across runs. Each group computes:

| Field | Derivation |
|---|---|
| `settlementId` | the bucket key |
| `members` | gateway records in the batch |
| `unreconciledMembers` | the pass-2 subset |
| `expectedPayoutPaise` | Σ member `net_amount` |
| `refundSumPaise`, `refundCount` | from gateway refund linkage (§1.11) |
| `expectedSettlementDate` | the gateway's own `settlement_date` if present; otherwise **derived** as `addBusinessDays(earliest member transaction_date, settlementWindowBusinessDays)` |
| `utr` | the members' shared `utr` — **`null` when members disagree** |
| `utrConflict` | true when they disagreed |
| `firstMemberRowNumber` | the final tiebreak in Hop 2 assignment |

The UTR rule deserves its own note: a payout UTR belongs to the *payout*, not the transaction,
so every member of a batch must carry the same value. When they do not, the group refuses to
pick one and sets `utrConflict`. Silently taking the first member's UTR would make
`SettlementUtrCheck` pass or fail on an arbitrary choice.

The derived expected date matters because many gateways do not publish a settlement date at
all. Deriving it (and saying so — the prompt and UI both label it
`(derived from transaction dates)`) means an unbatched capture still gets a defensible age.

**`SettlementGroup` keeps identity equality**, same reasoning as §1.4: two batches can be
field-for-field equal and still be different batches.

`SettlementGrouping` (66 lines) is the return triple: `(groups, unbatched, ungrouped)`.

### 2.10 Stage A — Hop 2 candidate sources

```java
public interface Hop2CandidateSource {
    List<SettlementCandidatePair> generate(SettlementGroup group, SourcePool bankPool,
                                           Hop2CandidateFilter filter, ReconConfig config);
}
```

Three sources, in descending trust:

#### `SettlementIdNarrationSource` (147 lines) — confidence **1.00**

The bank statement carries no settlement-id column, so the only place the batch id appears is
inside `description` free text. This source searches the narration for the group's settlement
id with three patterns (`STL[-]?\s*{id}`, `setl[-]?\s*{id}`, `SETTLEMENT[:\s]*{id}`) and, on a
hit, assigns confidence **1.00** — *the bank itself named the batch, which is the strongest
identification available anywhere in the system.*

The reason it is 147 lines and not 15 is a prefix-collision trap. Searching for `STL-2608-1`
matches the narration for `STL-2608-10`, `STL-2608-11`, … so batch 1 would claim batch 10's
credit. The fix is a trailing boundary assertion:

```java
private static final String ID_END = "(?![A-Za-z0-9])";
```

Appended to every pattern, so `STL-2608-1` no longer matches inside `STL-2608-10`. The same trap
recurs in `GroundTruth.labelFor` (§4.6) and is solved there by longest-prefix-wins — noted in
that class's javadoc as the same bug avoided for the same reason.

#### `SettlementUtrSource` (64 lines) — confidence **0.95**

The gateway's batch UTR against the bank's `utr`. A UTR is a bank-assigned unique reference —
near-conclusive, but 0.95 rather than 1.00 because the gateway *reported* it while the narration
match is the bank's own words. Skipped when `utrConflict` is set.

#### `FuzzySettlementSource` (126 lines) — confidence from the same shape as Hop 1's

Identical scoring skeleton, two deliberate differences:

```
delta   = |group.expectedPayoutPaise − bankCredit.gross|
tol     = config.settlementTolerancePaise          (10000 = ₹100)
...uniqueness × 2.0 capped at 1.5, as before...

date_score uses BUSINESS days:  DateUtils.absBusinessDaysBetween(...)
            bounded by config.fuzzySettlementDateToleranceBusinessDays  (3)

confidence = 0.6 × amount_score + 0.4 × date_score
```

Business days (not calendar) because settlement cycles are quoted that way, and the wider
tolerance (₹100 vs ₹2) because bank processing fees are routinely deducted from a payout and are
not a reconciliation break.

`SettlementCandidatePair` (79 lines) carries the group, the bank record, the confidence, the
method and the score detail — the same audit-trail discipline as Hop 1.

### 2.11 Stage B — `Hop2CandidateFilter` (114 lines)

One rule, and it is subtler than it looks:

**Only bank *credit* lines may be candidates.** A payout is money arriving. Bank statements also
contain debits, charges and reversals, and a debit can never be a settlement credit.

The implementation detail that matters: `isCreditLine` requires the amount to be
**non-zero and not negative** — a zero-amount line is not a credit either. A naive `> 0` on a
`Long` would NPE on a null amount; a naive `>= 0` would admit zero-value adjustment lines that
then match any batch whose expected payout rounds to nothing.

The filter is also built *with* a `Map<Long,Integer> creditAmountFrequency` over credit lines
only, and exposes `frequency(amountPaise)` returning `max(1, …)`. That is the uniqueness input
for `FuzzySettlementSource`, computed over the correct population — including debits in the
frequency table would understate how distinctive a credit amount is.

### 2.12 Stage C — `Hop2GlobalAssigner` (175 lines)

Strictly **1:1 group → credit**. Same greedy confidence-descending walk, same identity-based
claim sets.

`CANDIDATE_ORDER`:

1. `confidence` **descending**
2. later bank `transactionDate` (`nullsFirst`)
3. lexicographically higher bank `utr` (`nullsFirst`)
4. lower bank `sourceRowNumber`
5. `group.getFirstMemberRowNumber()`

The fifth is annotated in source as being there *"so NO ties can ever remain"* — the group side
needs a tiebreak of its own, and first-member row number is the only stable group ordinal
available.

`SettlementPairing` (82 lines) is the output, with `PairingFlag.MULTIPLE_BANK_CREDITS_SAME_UTR`
and `AMBIGUOUS_PAIR` available.

**The 1:1 constraint is a real modelling limit, not an implementation gap.** Two payout patterns
fall outside it entirely:

- **Split payout** — one batch paid as two bank credits.
- **Merged payout** — two batches paid as one bank credit.

Both are genuine industry practice. The assigner will pair one side and leave the other looking
broken, and that is the source of **all five** measured false positives in §4.8. Stating this as
a modelling boundary is more honest than reporting a higher precision on a dataset shaped to
avoid it.

### 2.13 Stage D — `Hop2ValidationEngine` (48 lines) and the four Hop 2 checks

```java
public interface Hop2ValidationCheck {
    List<Evidence> check(SettlementPairing pairing, ReconConfig config, LocalDate today);
}
```

#### Check 1 — `SettlementSumCheck` (168 lines) — Σ net vs the credit

The core Hop 2 arithmetic. Compares `group.expectedPayoutPaise` against the bank credit:

| Outcome | Evidence | Category |
|---|---|---|
| exact | `SETTLEMENT_SUM_EXACT` | PASS |
| within `settlementTolerancePaise` | `SETTLEMENT_SUM_CLOSE` | PASS |
| shortfall exactly equals `refundSumPaise` | `SETTLEMENT_DELTA_EXPLAINED_BY_REFUNDS` | PASS |
| shortfall *partly* explained by refunds | `SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS` | FAIL |
| unexplained | `SETTLEMENT_SUM_MISMATCH` | FAIL |
| a member's `net_amount` is null | `SETTLEMENT_SUM_DATA_UNAVAILABLE` | UNAVAILABLE |

**Check 1b — the refund netting sub-check — is why this class is 168 lines.** A batch is short
by ₹4,000 and the batch contains ₹4,000 of refunds: that is not missing money, that is correct
netting, and reporting it as a break would flag every refund cycle in the feed. Partial
explanation is a separate, *worse* finding: refunds account for ₹3,000 of a ₹4,000 shortfall, so
₹1,000 is genuinely unaccounted for, and the operator needs to know both numbers.

Deliberately **not** attempted: identifying *which individual row inside the batch* caused an
unexplained delta. With forty members and one aggregate figure the problem is
underdetermined — any subset summing to the delta is equally consistent — and guessing would
manufacture a specific accusation from an aggregate fact.

#### Check 2 — `SettlementDateCheck` (87 lines) — did it arrive on time?

Business days between `group.expectedSettlementDate` and the bank credit date:

| Outcome | Evidence | Category |
|---|---|---|
| on or before expected | `SETTLEMENT_DATE_VALID` | PASS |
| late, but ≤ `settlementSlightDelayBusinessDays` (5) | `SETTLEMENT_SLIGHTLY_DELAYED` | PASS |
| later than that | `SETTLEMENT_SIGNIFICANTLY_DELAYED` | FAIL |
| either date null | `SETTLEMENT_DATE_DATA_UNAVAILABLE` | UNAVAILABLE |

A slight delay is a PASS on purpose. Banks are late by a day or two constantly; a system that
raises an exception for it trains its operators to ignore it.

#### Check 3 — `SettlementUtrCheck` (76 lines) — is it the same payout?

`UTR_CONFIRMED` (PASS) / `UTR_MISMATCH` (FAIL) / `UTR_DATA_UNAVAILABLE` (UNAVAILABLE).

Note the status consequence in §2.14: a UTR mismatch yields `CLEAN_UNVERIFIED` **with** the
`UTR_IDENTITY_MISMATCH` code, not `EXCEPTION`. The amount and date agreed; what is in doubt is
the *identification*, which is a real finding of a different kind from "the money is wrong".

#### Check 4 — `SettlementCompletenessCheck` (108 lines) — **not in the original spec at all**

Asks a question the other three cannot: *are all of this batch's members actually reconciled?*

| Outcome | Evidence | Category |
|---|---|---|
| every member paired in Hop 1 | `SETTLEMENT_BATCH_FULLY_RECONCILED` | PASS |
| any `unreconciledMembers` | `SETTLEMENT_CONTAINS_UNRECONCILED_CAPTURES` | UNAVAILABLE |

**UNAVAILABLE, not FAIL** — and that choice is the whole design. The break is Hop 1's to report
(as a gateway orphan); reporting it again here would double-count one problem. But the batch's
sum arithmetic *is* affected by rows our ledger never saw, so the batch cannot be called
verified either. UNAVAILABLE says exactly that: the money may be fine, we could not confirm it.
`SAMPLE_LIMIT = 5` bounds how many member ids the evidence message names before summarising.

Without this check, a batch containing three captures the books never recorded would report
`CLEAN_VERIFIED` on the strength of a sum that happened to match. That is the most dangerous
possible false negative in a reconciliation system, and it is the reason this check exists.

### 2.14 Stage E — `Hop2StatusAssigner` (342 lines)

Three entry paths, because Hop 2 has three genuinely different situations.

#### (a) Unpaired group — the age ladder

No bank credit claimed the batch. The verdict then depends entirely on *how overdue* it is,
because a batch that is not yet due is in flight, not missing:

```
window = config.settlementWindowBusinessDays              (2)
age    = DateUtils.businessDaysBetween(expectedSettlementDate, referenceDate)

age ≤ window            → PENDING_SETTLEMENT   (no exception — this is normal)
window < age ≤ 2×window → OVERDUE_SETTLEMENT   + SETTLEMENT_OVERDUE
age > 2×window          → EXCEPTION            + SETTLEMENT_MISSING
either date null        → EXCEPTION            + SETTLEMENT_NOT_IN_BANK
```

The `2×window` boundary is the load-bearing number: it separates "the bank is late" (chase it)
from "the money is gone" (escalate it). Both messages state the overdue count and the expected
date, so the reader never has to recompute.

#### (b) Unbatched record — the same ladder at record grain

For a capture whose settlement id was a **sentinel** (§2.9). There is no group, so the window is
measured from the capture's own transaction date:

```
expectedDate = DateUtils.addBusinessDays(record.transactionDate, window)
age ≤ window            → PENDING_SETTLEMENT     (no exception)
window < age ≤ 2×window → OVERDUE_SETTLEMENT   + SETTLEMENT_OVERDUE
age > 2×window          → EXCEPTION            + SETTLEMENT_NOT_YET_BATCHED
date null               → EXCEPTION            + SETTLEMENT_NOT_YET_BATCHED
```

Returns an `UnbatchedRecordResult` (66 lines) rather than a `Hop2Result`, because there is no
pairing and no group to attach one to.

An **ungroupable** record (settlement id `ABSENT`) skips the ladder entirely:
`EXCEPTION` + `NO_SETTLEMENT_ID`. Time is irrelevant to a data defect.

#### (c) Paired group — evidence precedence

Strict order, first match wins:

```
1. SETTLEMENT_SIGNIFICANTLY_DELAYED           → EXCEPTION          + SETTLEMENT_DELAYED
2. SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS  → EXCEPTION          + SETTLEMENT_PARTIAL_MISMATCH
3. SETTLEMENT_SUM_MISMATCH                    → EXCEPTION          + SETTLEMENT_AMOUNT_MISMATCH
4. UTR_MISMATCH                               → CLEAN_UNVERIFIED   + UTR_IDENTITY_MISMATCH
5. SETTLEMENT_SUM_CLOSE                       → CLEAN_UNVERIFIED   + []
6. any UNAVAILABLE evidence                   → CLEAN_UNVERIFIED   + []   (+ note)
7. otherwise                                  → CLEAN_VERIFIED     + []
```

Then, **after** the status is chosen, an ambiguity degradation applies uniformly:

```java
if (pairing.getFlags().contains(PairingFlag.AMBIGUOUS_PAIR)) {
    codes.add(Hop2Exception.AMBIGUOUS_SETTLEMENT);
    status = (status == CLEAN_VERIFIED) ? CLEAN_UNVERIFIED : status;
}
```

Two bank credits that are equally good matches for one batch means the pairing might be wrong,
so a verified verdict is downgraded — but a status that was already worse is not improved.

Rule 5 is worth naming: `SETTLEMENT_SUM_CLOSE` is a **PASS** in the check, yet it lands on
`CLEAN_UNVERIFIED`. Within tolerance is not exact, and the distinction between "the numbers
agreed" and "the numbers agreed to within ₹100" survives into the status rather than being
rounded away.

`Hop2Status` — `CLEAN_VERIFIED`, `CLEAN_UNVERIFIED`, `EXCEPTION`, `PENDING_SETTLEMENT`,
`OVERDUE_SETTLEMENT`, `NOT_APPLICABLE`.

### 2.15 Bank-side orphans

`Hop2OrphanDetector` (79 lines) is the Hop 2 counterpart of §2.4's `OrphanDetector`, and it runs
after assignment for the same reason: it can only know a bank credit is unclaimed once every
group has had its chance to claim one. It walks the bank pool, skipping any credit a paired group
already holds and any group that was successfully paired, and emits one `Hop2OrphanResult`
(50 lines) per survivor with `UNMATCHED_BANK_CREDIT` and the message

```java
"Bank credit of " + MoneyUtils.paiseToRupeeString(bank.getGrossAmount()) + …
```

Money arrived that we cannot attribute to any payout we know about. In a real operation this is
either a payout for a batch our gateway feed is missing, or someone else's money. It is reported
at bank-record grain — five such credits in the measured run (§4.7) — and, like a gateway orphan,
it carries no `Hop2Status`, because a status describes a *pairing* and there is no pairing here.

### 2.16 `Hop2Pipeline` (225 lines) and `Hop2Report` (216 lines)

```
SettlementGrouper.group(hop1Report, gatewayLinkage, config)
        → SettlementGrouping(groups, unbatched, ungrouped)
for each group:  Hop2CandidateGenerator.generate(...)
        → Hop2CandidateFilter (credit lines only)
Hop2GlobalAssigner.assign(allCandidates)                  ← global, once
for each group:  Hop2ValidationEngine.validate(...) → Hop2StatusAssigner.assignPaired/Unpaired
for each unbatched:                                   Hop2StatusAssigner.assignUnbatched
for each ungroupable:                                 Hop2StatusAssigner.assignUngroupable
bank credits unclaimed                              → Hop2OrphanResult
        ↓
Hop2Pipeline.combine(hop1Report, hop2Results, ...)  → List<CombinedResult>
```

`combine` is the grain change running backwards: it walks Hop 1's per-record results and, for
each, finds the Hop 2 verdict that governs it — the verdict of its *group*, or its own unbatched
verdict, or its ungroupable verdict, or nothing. The lookup is an `IdentityHashMap` from gateway
record to group, for the reason in §1.4. `CombinedResult` (70 lines) is
`(hop1Result, hop2Result, CombinedStatus)`.

`Hop2Report` carries groups, per-group results, unbatched results, ungroupable results, bank
orphans, and — again — `EnumMap` status counts pre-seeded with every value at 0.

### 2.17 `CombinedStatusAssigner` (87 lines) — the resolution matrix

One record now has two verdicts. `CombinedStatus` has 12 members because
4 × 6 outcomes collapse to twelve genuinely distinct operational situations, and the complete
matrix is:

| Hop 1 ↓ / Hop 2 → | `CLEAN_VERIFIED` | `CLEAN_UNVERIFIED` | `PENDING_SETTLEMENT` | `OVERDUE_SETTLEMENT` | `EXCEPTION` | `NOT_APPLICABLE` |
|---|---|---|---|---|---|---|
| **`CLEAN_VERIFIED`** | `FULLY_RECONCILED` | `RECONCILED_WITH_TOLERANCE` | `PENDING_SETTLEMENT` | `OVERDUE_SETTLEMENT` | `SETTLEMENT_EXCEPTION` | `PARTIALLY_RECONCILED` |
| **`CLEAN_UNVERIFIED`** | `RECONCILED_UNVERIFIED_FEES` | `RECONCILED_UNVERIFIED` | `PENDING_SETTLEMENT` | `OVERDUE_SETTLEMENT` | `SETTLEMENT_EXCEPTION` | `PARTIALLY_RECONCILED` |
| **`EXCEPTION`** | `MATCHED_WITH_EXCEPTIONS` | `MATCHED_WITH_EXCEPTIONS` | `EXCEPTION_AND_PENDING` | `EXCEPTION_AND_PENDING` | `MULTIPLE_EXCEPTIONS` | `MATCHED_WITH_EXCEPTIONS` |
| **`UNMATCHED`** | `UNMATCHED` | `UNMATCHED` | `UNMATCHED` | `UNMATCHED` | `UNMATCHED` | `UNMATCHED` |

Three readings of that table:

- **`FULLY_RECONCILED` is the only cell with no caveat.** It requires `CLEAN_VERIFIED` on both
  hops — every check that could run, ran, and passed. It is the headline metric precisely
  because it is hard to earn.
- **`RECONCILED_UNVERIFIED_FEES` vs `RECONCILED_UNVERIFIED`** distinguishes "the payout is
  confirmed but we could not check the fees" from "neither is fully confirmed". Different
  remediation: the first needs a fee column, the second needs both.
- **The `UNMATCHED` row is absorbing.** With no gateway counterpart there is nothing for Hop 2
  to say, and inventing a settlement verdict for a payment that may not exist would be worse
  than silence.

`CombinedStatus.isReconciled()` is true for exactly four values — `FULLY_RECONCILED`,
`RECONCILED_WITH_TOLERANCE`, `RECONCILED_UNVERIFIED_FEES`, `RECONCILED_UNVERIFIED` — and that
predicate has a measured consequence in §4.8: `ExceptionCaseAssembler` skips reconciled rows,
so a Hop 2-only finding on a row whose combined status is `RECONCILED_WITH_TOLERANCE` never
reaches the exception queue.

### 2.18 Determinism inventory

Axiom 5 is not a hope. Every mechanism that could introduce nondeterminism is closed:

| Risk | Closure |
|---|---|
| `HashMap` iteration order | **no plain `HashMap` anywhere** in the pipeline — `LinkedHashMap` for insertion order, `TreeMap` for sorted, `EnumMap` for enum-keyed |
| unstable sorts | every comparator is a **total order**; each ends in a unique row-number tiebreak |
| "today" | `LocalDate today` is a **parameter** threaded from `ReconEngine.run` to every check. Nothing calls `LocalDate.now()` inside the pipeline. `DEMO_REFERENCE_DATE = 2026-08-31` |
| parallelism | Phase 2 is single-threaded. Phase 3's LLM calls are **sequential** (§3.7) |
| enum-count gaps | status-count maps are pre-seeded with every enum value at 0 |
| identity collapse | `IdentityHashMap` / identity-backed sets wherever a record or group is a key |
| dataset generation | the synthetic feed generator is seeded `random.Random(20260831)` |

The practical test: the console run and the HTTP run on the same feed produce identical
figures, and repeated runs produce byte-identical reports. Both were verified (§4.7).

---

# PART 3 — PHASE 3: THE AI REVIEW LAYER

## 3.0 The boundary, stated as a property rather than a promise

The original spec put it as: *"Receives complete Phase 2 output. Cannot modify any deterministic
result. Can only ADD."*

In the built system that is not enforced by discipline — it is enforced by types.
`AiReviewService`'s own javadoc:

> **Additive by construction.** … No code path in this package can reach a setter on a Hop 1 or
> Hop 2 result, because none exists.

`Hop1Result`, `Hop2Result` and `CombinedResult` are immutable. There is no setter to call. The
`com.recon.ai` package receives them, reads them, and emits a *parallel* structure
(`AiReviewReport`) that the report layer renders alongside — never inside — the deterministic
verdict. `ExceptionCase` is itself immutable, and the one mutation it needs (attaching a
financial impact after construction) is a copy-constructor:

```java
public ExceptionCase withImpact(long paise, String basis)
```

with the comment: *"Returning a new instance keeps the type immutable instead of adding the one
setter that would make 'can only ADD' a promise rather than a property."*

**And it never throws.** `AiReviewService` is documented as *"Never throws, never fails the
run."* Every failure mode — no key, disabled, HTTP error, malformed JSON, empty response — is a
*status on a case*, not an exception out of the method. A reconciliation run must not fail
because a language model was unavailable.

```
    Phase 2 output (immutable)
             │
             ▼
   ExceptionCaseAssembler ──▶ List<ExceptionCase>   (3 sources, one queue)
             │
             ▼
   FinancialImpactCalculator ──▶ .withImpact(paise, basis)   ──▶ sort by impact DESC
             │
             ▼
      AiReviewService  ── budget: top N by impact ──▶ AiPromptBuilder
             │                                            │
             │                                            ▼
             │                                     GeminiLlmClient  (store:false, no redirects)
             │                                            │
             ▼                                            ▼
      AiReviewReport  ◀────────────────  AiExplanation / BatchSummary
             │
             ▼
      AiReviewPrinter (console)  |  ReconDtoMapper (HTTP)  |  app.js (renders LAST, always)
```

## 3.1 `ExceptionCaseAssembler` (298 lines) — one queue from three shapes

An operator does not want three lists. They want one queue, worst first. But the three things
that can be wrong are genuinely different shapes, not one shape with missing fields — hence
`ExceptionCaseKind`:

| Kind | Source | What it has |
|---|---|---|
| `NON_RECONCILED_RECORD` | `CombinedResult`s whose status is not reconciled | ledger + gateway records, both hop verdicts |
| `GATEWAY_ORPHAN` | `Hop1Report.getOrphans()` | a gateway record and an `OrphanType`, **no statuses** |
| `BANK_ORPHAN` | `Hop2Report` bank orphans | a bank record only |

The orphan kinds carry **no** `Hop1Status`/`Hop2Status`, and the source says why:
stamping one on here *"would be Phase 3 inventing a deterministic result"*. An orphan was never
assigned a status by the engine, and manufacturing one to make the table rectangular would be
Phase 3 crossing exactly the boundary it exists to respect. The UI and printer both group
orphans by *kind* instead of by status for the same reason.

`addNonReconciledRecords` filters on the §2.17 predicate:

```java
if (combined.getCombinedStatus().isReconciled()) { continue; }
```

and warns-then-truncates if the two parallel result lists differ in length rather than
index-out-of-bounds on a size assumption.

`attachHop2Context` handles four mutually exclusive situations, which is the grain change
appearing one last time:

1. the record is **in a group** → take the group's verdict, evidence, note, bank record, pairing
2. the record is **unbatched** → take that record's own unbatched verdict (its exception may
   legitimately be null — `PENDING_SETTLEMENT` is not an exception)
3. the record is **ungroupable** → `hop2StatusAssigner.assignUngroupable()`
4. otherwise → leave the Hop 2 side empty

`caseIdOf` produces `<sourceName>#<sourceRowNumber>` (`"unknown#0"` when both are absent). That
id is the primary key for the whole review surface: the CSV export, `GET /api/case/{caseId}`,
and the UI's selection state all use it, and it points back at a literal line in the uploaded
file.

**Ordering — `BY_FINANCIAL_IMPACT`**, applied after impacts are attached:

```
1. impact paise           DESCENDING
2. combinedStatusRank     (null sorts after every real status)
3. sortSourceName
4. sortRowNumber          (Integer.MAX_VALUE when unknown)
5. kind.ordinal()
```

Total order again, for the same reason as every other comparator in the system.

## 3.2 `FinancialImpactCalculator` (225 lines) — pricing an exception

Severity ranked by exception *type* is a guess. Severity ranked by *money* is a fact, and it is
what a controller actually triages on. Four rules, **first match wins**:

| # | Rule | Basis |
|---|---|---|
| 1 | largest `\|delta\|` across FAIL evidence detail maps (key `"delta"`) | the discrepancy the check measured |
| 2 | largest `\|amount\|` across FAIL evidence (key `"amount"`) | when a check reported an amount but no delta |
| 3 | **wholly unaccounted** → the record's `net_amount` (falling back to `gross_amount`) | the entire transaction is the exposure |
| 4 | zero, with basis `"no monetary discrepancy quantified by the engine"` | nothing quantifiable |

**Largest, not summed** — and the reasoning is specific:

> an MDR overcharge also shows up as a net-amount error and as a fee-arithmetic error — and
> adding them would count one rupee three times.

Three FAILs, one root cause, one rupee amount. Summation would inflate the headline exposure
figure by a factor that grows with how thorough the checks are, which is exactly backwards.

The "wholly unaccounted" sets are explicit `EnumSet`s:

```java
HOP1_WHOLLY_UNACCOUNTED = EnumSet.of(MISSING_IN_GATEWAY);

HOP2_WHOLLY_UNACCOUNTED = EnumSet.of(NO_SETTLEMENT_ID, SETTLEMENT_NOT_YET_BATCHED,
                                     SETTLEMENT_NOT_IN_BANK, SETTLEMENT_MISSING,
                                     UNMATCHED_BANK_CREDIT);
```

For those codes there is no *delta* — the whole amount is at risk, because the counterpart does
not exist.

Batch-level impacts are labelled, not apportioned:
`scopeSuffix(true)` = `" (settlement-batch level, not apportioned per record)"`. Splitting a
batch break across forty members would invent forty specific figures from one aggregate fact —
the same refusal as §2.13's Check 1.

`amountOf` never fabricates: when no amount is available it returns zero with the
"no monetary discrepancy quantified" basis, because *"the case is real, its size is genuinely
unknown, and saying so is more useful than a confident zero."*

Types: `record Impact(long paise, String basis)`,
`record Candidate(long paise, String evidenceType, boolean fromHop2)`.

`AiReviewReport.getTotalImpactPaise()` sums per-case magnitudes and *"deliberately over-counts
a shared settlement break rather than apportioning it"* — an over-statement whose direction is
documented is safer than an apportionment whose basis is invented.

## 3.3 `AiPromptBuilder` (488 lines) — the largest class in the system

Its class javadoc names the actual threat model:

> **The prompts state what the model may not do.** Three standing rules appear in both: the
> deterministic status is final and may not be disputed; no monetary amount may be computed or
> restated beyond the ones supplied; answer only with the requested JSON. They are there because
> the failure mode that matters here is not a refusal — it is a fluent, plausible paragraph that
> quietly contradicts the engine or invents a figure, in a report someone will act on.

Every amount in every prompt is rendered through `MoneyUtils.paiseToRupeeString`, so
*"a figure a reader sees in the AI section is character-for-character the figure they saw above
it."* A second formatter would be a second chance to disagree.

### 3.3.1 `buildCasePrompt(ExceptionCase)`

Opens: *"You are a senior payment reconciliation analyst reviewing one exception raised by an
automated reconciliation engine."* Then four numbered rules:

1. Explain, do not dispute — the deterministic status is final.
2. Do not compute, estimate or restate any monetary amount.
3. *"If the evidence does not support a confident root cause, say so and choose UNKNOWN. A
   hedged honest answer is more useful than a confident guess."*
4. Reply with JSON only.

Rule 3 is the one that changes output quality most. Without an explicit licence to be
uncertain — and a vocabulary slot (`UNKNOWN`) to be uncertain *in* — a model will pick the most
plausible-sounding cause every time, which is indistinguishable from knowing.

Then the closed vocabularies (severity, root cause), then the case body:

```
=== CASE <caseId> (<kind>) ===
```

- **`appendVerdict`** — both hop statuses, combined status, all exception codes,
  `Quantified financial impact : INR … [basis: …]`, and both pairings with `%.2f` confidence.
- **`appendRecords`** — ledger / gateway / bank, up to 19 fields each, and **absent fields are
  omitted entirely**: *"a missing field is often the point of the exception, and a wall of nulls
  invites the model to explain the wrong one."*
- **`appendSettlementBatch`** — `records_in_batch`, `expected_payout_sum_of_net`,
  `refund_sum_in_batch`, `refunds_in_batch`, `expected_settlement_date` (annotated
  `(derived from transaction dates)` when it was), `batch_utr`, `utr_conflict`,
  `unreconciled_members`.
- **`appendEvidence`** per hop — FAIL and UNAVAILABLE evidence in full, **with detail maps**;
  PASS evidence reduced to names, capped at `PASS_EVIDENCE_NAME_LIMIT = 6` then
  `(and N more checks passed)`. Failures are what need explaining; a wall of forty passes
  crowds out the three lines that matter.
- **`appendNotes`** — the status assigner's own note text.

### 3.3.2 `caseResponseSchema()`

Structured output, five required fields:

| Field | Type | Constraint |
|---|---|---|
| `explanation` | string | — |
| `severity` | enum | **every `AiSeverity` except `UNKNOWN`** |
| `recommended_action` | string | — |
| `root_cause_category` | enum | the ten `RootCauseCategory` values |
| `financial_impact_note` | string | *"Do not state a number."* |

`UNKNOWN` is excluded from the *schema* but exists in the *enum*. The model is asked to commit
to a severity; `UNKNOWN` is reserved for the case where the model did not answer at all, so
that "the model did not tell us" and "the model said LOW" stay distinguishable —
*"a report that conflates them is lying by omission."*

`financial_impact_note` forbidding a number is the anti-hallucination measure that matters most:
the engine already computed the figure, and the model's job is to say what it *means*
("this is a recoverable fee overcharge, not lost principal"), not to restate arithmetic it
cannot verify.

### 3.3.3 `buildBatchSummaryPrompt(...)`

Given **statistics only**, all computed in Java, and no raw rows at all — *"the model is given
no raw rows, so it can narrate the numbers but cannot recount them."* Four rules: use the
figures as given, introduce no number not below, *"If the run looks healthy, say so plainly
rather than manufacturing concerns"*, JSON only.

The third rule exists because a model asked to find systemic issues will find them. Explicitly
licensing "nothing is wrong" is what makes a clean report believable.

Blocks supplied:

- **Hop 1** — `ledger_records`, `match_rate`, every `Hop1Status` count,
  `gateway_orphans_no_ledger_row`
- **Hop 2** — `settlement_batches`, `gateway_records_covered`, `match_rate`, every `Hop2Status`
  count, `batches_containing_unreconciled_captures`, `captures_awaiting_a_payout_batch`,
  `records_with_no_settlement_id`, `bank_credits_no_batch_claimed`
- **Combined** — all twelve `CombinedStatus` counts
- **`appendExceptionFrequency`** — `EnumMap` counts. *"EnumMap iteration is declaration order —
  a fixed sequence, not a hash order, so the prompt is byte-identical across runs on the same
  data."* Determinism extends into the prompt text itself, which is what makes an LLM run
  reproducible up to model sampling.
- **`appendTopCases`** — total exposure plus the top `SUMMARY_TOP_CASE_LIMIT = 10`, then
  `... and N further exception cases of lower quantified impact`, because *"a truncated list
  presented without its remainder reads as a complete one."*

`batchSummaryResponseSchema()`: `health_assessment` (string), `systemic_issues` (string array),
`recommendations` (string array) — all required.

## 3.4 The closed vocabularies

`RootCauseCategory` — ten members:

```
GATEWAY_FEE_ERROR · TIMING_LAG · DATA_ENTRY_ERROR · PAYMENT_RETRY · PARTIAL_REFUND
REFUND_NETTING · SYSTEM_BUG · POSSIBLE_FRAUD · RATE_CARD_CHANGE · UNKNOWN
```

Closed, because *"Free-form causes would produce 'gateway fee issue', 'MDR problem' and 'fee
mismatch' for one cause and make any frequency table meaningless."* The value of a root-cause
field is entirely in aggregation, and aggregation requires an exact vocabulary.

`AiSeverity` — `LOW`, `MEDIUM`, `HIGH`, `CRITICAL`, `UNKNOWN`, with a lenient
`@JsonCreator fromJson` so a model returning `"high"` or `"High"` still parses.

## 3.5 `LlmClient` and `GeminiLlmClient` (410 lines)

```java
public interface LlmClient {
    boolean isConfigured();
    String  getModelName();
    JsonNode completeJson(String prompt, ObjectNode responseSchema);
}
```

A three-method interface, so the provider is one bean. `GeminiLlmClient` opens with a candid
self-assessment:

```java
/** -------------------THIS ENTIRE CODE IS GENERATED AND OVERENGINEERED BY CLAUDE.
 *  SO DON'T TAKE IT SERIOUSLY.------------------- */
```

Left in place, because it is true and the honesty is more useful than the tidiness.

### Configuration and key resolution

| Property | Default |
|---|---|
| `recon.llm.api-key` | *(empty)* |
| `recon.llm.model` | `gemini-3.1-flash-lite` |
| `recon.llm.base-url` | `https://generativelanguage.googleapis.com/v1beta/interactions` |
| `recon.llm.timeout-seconds` | 60 |
| `recon.llm.max-retries` | 2 |

`resolveApiKey()` order: `RECON_LLM_API_KEY` env → `GEMINI_API_KEY` env → the property.
`KEY_PLACEHOLDER = "YOUR_API_KEY_HERE"` is treated by `isConfigured()` as **unconfigured**, so
the committed config file carries a non-secret sentinel and the AI leg degrades to a printed
skip notice rather than a 401.

The `base-url` is configurable *because Google's own documentation disagrees on the version
segment* (`v1beta` vs `v1beta2`), making an API-generation move a one-line config edit.

### Model choice is an operational decision, not only a quality one

From `application.yml`, verbatim in substance: free-tier quota is scoped **per model**.
`gemini-3.8-flash` allows 20 requests/day, and one Phase 3 run costs
`aiMaxExplainedCases + 1` = **11** — so that model affords a single run per day and then
returns HTTP 429 for everything. `flash-lite` has a far larger allowance and reports
`total_thought_tokens: 0`, making each call seconds rather than the 8–28 s the thinking models
spend. The response shape is identical, so both are drop-in.

On submission day, "the demo can be run twice" is a hard requirement and the model choice
follows from it.

### Retry and backoff

```
RETRYABLE_STATUSES   = {429, 500, 502, 503, 504}
RETRY_BACKOFF_MILLIS = 1500
QUOTA_BACKOFF_MILLIS = 20000
QUOTA_RETRY_BUDGET   = 1
MAX_BACKOFF_MILLIS   = 60000
CONNECT_TIMEOUT      = 10s
RETRY_IN_SECONDS     = Pattern.compile("retry in ([0-9]+(?:\\.[0-9]+)?)s", CASE_INSENSITIVE)
```

Quota (429) is handled differently from a transient 5xx, and the reasoning is
whole-run-aware: *"on a free-tier key the quota is shared across the whole run, so a further
attempt spends budget the remaining cases need."* `QUOTA_RETRY_BUDGET = 1` — one polite retry,
honouring the server's own `retry in Ns` hint when it gives one, then give up on that case and
let the remaining cases have the quota.

### Response-shape tolerance

`completeJson` sends `response_format` as an **object**, and if a 400 comes back mentioning
`response_format`, retries once sending it as an **array** — *"the two pages disagree, so the
client tries both instead of assuming."*

`extractFirstText` tries four shapes in order:
`output_text` → `steps[].content[].text` → `candidates[].content[].parts[].text` →
`candidates[].parts[].text`, then `stripCodeFence` to remove ```` ```json ```` wrappers a model
adds despite being told not to.

## 3.6 Security posture of the AI leg

Every item here is enforced in `GeminiLlmClient`, not documented aspiration.

| Control | Mechanism | Why |
|---|---|---|
| **No key in source or config** | `RECON_LLM_API_KEY` env, `GEMINI_API_KEY` alias; committed file holds `YOUR_API_KEY_HERE`, which `isConfigured()` rejects | a committed key is a leaked key |
| **No server-side retention** | `root.put("store", false)` on **every** request | *"this payload describes real payment records, and the Interactions API retains interactions server-side by default. Opting out is the only responsible default here."* |
| **No cross-host key leak** | `HttpClient.newBuilder().followRedirects(Redirect.NEVER)` | *"Cross-host redirects would send the API key header somewhere it was not meant to go, so redirects are not followed."* |
| **No secret or payload in logs** | `log.info("Gemini {} -> HTTP {} in {} ms ({} bytes)", …)` — endpoint, status, latency, size only | *"never the key, never the body, because the body carries payment data and the header carries the secret."* |
| **Error bodies parsed, never logged** | error JSON is read for the retry hint and discarded | an error body echoes the request |
| **Bounded blast radius** | 10 s connect, 60 s request, ≤ 2 retries, sequential calls | a hung provider cannot hang the run indefinitely |

Operationally the real key lives in `~/.recon_llm_key` with `600` permissions and is passed as
`RECON_LLM_API_KEY="$(cat ~/.recon_llm_key)"` — never pasted, echoed, or committed.

## 3.7 `AiReviewService` (193 lines) — the budget

Entry point for Phase 3. Its first act is to decide whether to run at all —
`skipReasonFor(...)`, four cases, each with a message a reader can act on:

```
"AI review disabled by configuration (recon.ai-review-enabled)"
"no LLM API key configured — set the RECON_LLM_API_KEY environment variable"
"no exception cases to review"
"explained-case limit is 0 (recon.ai-max-explained-cases)"
```

Then `explainTopCases`, over the impact-sorted queue, **sequentially** — not in parallel. On a
free-tier key parallel calls trip the rate limiter and the retry storm costs more wall-clock
than the serial path.

Cases beyond `aiMaxExplainedCases` get `AiCaseReview.notRequested`, and the distinction is
deliberate: *"NOT_REQUESTED, not FAILED: nothing went wrong, we simply did not ask, and
conflating the two would hide real failures."*

`explainOne` returns `failed()` on a null JSON response, on `!hasContent()`, or on **any**
Jackson exception — caught broadly on purpose, because the contract is "never fail the run" and
a novel parse error is still just an unexplained case.

`AiReviewStatus` — `NOT_REQUESTED`, `GENERATED`, `UNAVAILABLE`, `FAILED`. Four states, four
different facts.

`AiCaseReview` (69 lines) has exactly four factories mirroring them, and the reason every case
gets one — even the unreviewed ones:

> A case the AI never looked at still appears in the report with its full deterministic
> content … the alternative, listing only the explained cases, would present the top slice of a
> ranking as if it were the whole exception list.

`AiExplanation` (81 lines) — `@JsonIgnoreProperties(ignoreUnknown = true)`, `@JsonCreator` with
snake_case names, and both enums normalised null → `UNKNOWN` **in the constructor** *"so no
caller can forget the null check and print 'null' into a report."* `hasContent()` is true only
if `explanation` or `recommendedAction` is non-blank, because *"A response that parsed but
contained only empty strings is a failure wearing a success's clothes."*

`AiReviewReport` (148 lines) — the per-case reviews, the optional `BatchSummary`, and
`reviewStatusCounts` pre-seeded with every status at 0, because *"an absent line is
indistinguishable from a forgotten one."*

## 3.8 `AiReviewPrinter` (236 lines) — never mistakable for engine output

`CASE_SAMPLE_LIMIT = 5`, `WRAP_WIDTH = 74`, and a marker:

```java
private static final String AI = "     AI_REVIEW  ";
```

`appendWrapped` repeats that marker on **every continuation line** *"so no wrapped fragment can
be read as engine output."* In a plain-text console report, a wrapped second line with no marker
is indistinguishable from a deterministic finding, and in this system that confusion is the one
thing the whole layer is designed to prevent.

Headline behaviour:

- on skip: `AI review      : skipped — <reason>` plus *"Every deterministic verdict above is
  unaffected; cases below carry engine findings only."*
- otherwise: `AI explanations: N of M cases  (top K by financial impact)`, the `Model` line, and
  a `Not explained` line whenever `failedCount > 0`.

Explained cases print ranked by impact. The remainder are grouped by combined status in a
`LinkedHashMap` — or by *kind* for orphans, because *"labelling it with a status the engine
never assigned would be Phase 3 inventing a deterministic result."*

`appendList` prints `(none identified)` rather than omitting the heading, because *"'the model
found no systemic issues' and 'we never asked' look identical if the heading simply
disappears."*

The same discipline holds in the browser (§4.5): the AI block is labelled
*"AI commentary — advisory, not part of the verdict above"*, and it is rendered **last, always**,
after the records, the evidence tables and the ground-truth block — *"The reviewer has the
complete deterministic case before reading a generated word about it."*

## 3.9 What Phase 3 deliberately does not do

The original spec's Phase 3 had a **step 3.2, pattern analysis** — an LLM finding correlations
across the whole exception set. It is **not implemented**, and the reason is recorded in
`AiReviewService`'s javadoc:

> Step 3.2 (pattern analysis) is deliberately not implemented: it asks a language model to do
> statistics across hundreds of rows … which is the highest hallucination risk in the design for
> output the architecture itself calls advisory.

What replaced it is `buildBatchSummaryPrompt` (§3.3.3): the statistics are computed in Java and
the model narrates them. Same deliverable — "what is systemically wrong with this run" — with
the arithmetic on the side that can be verified.

Also not done, and for the same family of reasons: no LLM involvement in matching, in
validation, in status assignment, or in the accuracy measurement. The model sees Phase 2's
output and never its inputs.

---

# PART 4 — PHASE 4: ORCHESTRATION, REPORTING, API, UI, AND MEASURED ACCURACY

## 4.1 `ReconEngine` (207 lines) — the only sequencing point

```java
public ReconRun run(String runId, Path ledger, Path gateway, Path bank, LocalDate today)
```

Five arguments, no hidden state, no clock. `today` is a parameter — that single choice is what
makes the whole system reproducible (§2.18), and `DEMO_REFERENCE_DATE = LocalDate.of(2026,8,31)`
is the value both front ends pass by default.

Sequence, with a nanosecond stopwatch around each phase:

```
prepare("demo_ledger",  LEDGER,  ledger,  today)   ┐
prepare("demo_gateway", GATEWAY, gateway, today)   ├─ ingestMs
prepare("demo_bank",    BANK,    bank,    today)   ┘
hop1Pipeline.run(...)                              ─ hop1Ms
hop2Pipeline.run(hop1Report, ...)                  ─ hop2Ms      ← consumes Hop 1's REPORT
aiReviewService.review(...)                        ─ aiMs
exceptionEvaluator.evaluate(...)                   ─ evalMs
        ⇒ ReconRun
```

The class javadoc names the constraint: *"Phase order is load-bearing, not stylistic. Hop 2
consumes Hop 1's report rather than…"* the raw pool — see §2.9 pass 2 for why.

`formatOf(Path)` maps extension → `FileFormat`. There is **no `.pdf` branch**, so a PDF falls
through to the CSV default; this is the routing gap that leaves `PdfParser` unreachable (§5.8).

`mappingStrategy()` reports `"deterministic mapping file"` because the `instanceof
LlmSchemaMapper` test no longer matches any wired bean (§1.2).

## 4.2 `ReconRun` (66 lines) — one run's complete output

```java
public record ReconRun(String runId, LocalDate referenceDate,
                       List<SourceStat> sources, Timings timings,
                       Hop1Report hop1Report, Hop2Report hop2Report,
                       AiReviewReport aiReport, EvaluationReport evaluation,
                       List<ExceptionCase> cases) {}
```

`SourceStat(sourceName, sourceType, fileName, fileFormat, recordCount, mappingStrategy)` — the
`mappingStrategy` field exists because *"which schema mapper ran is the one thing about ingest a
reader cannot infer from the numbers."*

`Timings(ingestMs, hop1Ms, hop2Ms, aiMs, evalMs)` with two derived values:

```java
public long totalMs()   { return ingestMs + hop1Ms + hop2Ms + aiMs + evalMs; }
public double recordsPerSecond(int totalRecords) {
    long ms = ingestMs + hop1Ms + hop2Ms;          // AI phase EXCLUDED
    return ms <= 0 ? 0.0 : totalRecords * 1000.0 / ms;
}
```

Throughput excludes the AI phase deliberately: *"it is network-bound and optional; including it
would let a slow LLM response make the engine look slow at the thing it is actually being
measured on."* Both figures are published — `totalMs` includes the AI leg, `recordsPerSecond`
does not, and the UI shows the per-phase breakdown so the split is visible rather than asserted.

## 4.3 Console mode — `DemoRunner` (99 lines)

A `CommandLineRunner` active only when `recon.console=true`. It resolves the three bundled feeds
from the classpath, calls `engine.run(...)` with `DEMO_REFERENCE_DATE`, prints four report
sections, and exits.

```
ReportPrinter        (126) → Hop 1 block
Hop2ReportPrinter    (301) → Hop 2 block + combined status matrix
AiReviewPrinter      (236) → Phase 3 block            (§3.8)
EvaluationPrinter     (88) → accuracy block           (§4.6)
```

Both `ReportPrinter` and `Hop2ReportPrinter` contain **commented-out** exception-detail, orphan
-detail and audit blocks. Those sections were superseded by the browser UI, which renders the
same data interactively; they are commented rather than deleted so the console path can be
restored for a headless environment without re-deriving the formatting.

## 4.4 The HTTP layer

### `ReconController` (442 lines), `@RequestMapping("/api")`

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/run/demo` | run the bundled labelled batch; returns `SummaryDto` |
| `POST` | `/api/run/upload` | run three uploaded feeds (+ optional mappings, optional reference date) |
| `GET` | `/api/mapping/template/{source}` | stream the bundled `demo_<source>.mapping.json` |
| `GET` | `/api/summary` | `SummaryDto` for `runId`, or the latest run |
| `GET` | `/api/exceptions` | the exception queue as `ExceptionRowDto`s |
| `GET` | `/api/case/{caseId}` | one `CaseDetailDto` — full records, evidence, AI, ground truth |
| `GET` | `/api/evaluation` | the confusion matrix and per-row outcomes |
| `GET` | `/api/ai/summary` | the `BatchSummary` block, or the skip reason |
| `GET` | `/api/exceptions.csv` | the queue as `text/csv` |

Upload discipline:

```java
private static final long MAX_UPLOAD_BYTES  = 32L * 1024 * 1024;   // 32 MB per feed
private static final long MAX_MAPPING_BYTES = 256L * 1024;         // 256 KB per mapping
```

- Three **required** parts: `ledger`, `gateway`, `bank`.
- Three **optional** parts: `ledgerMapping`, `gatewayMapping`, `bankMapping` — validated as
  `.json`, size-capped, Jackson-parsed into `SchemaMapping`, and registered on
  `ManualSchemaMapper` under exactly the three names `ReconEngine.run` uses. Omitting one is
  **not** an error: the bundled classpath mapping for that source is used instead.
- One optional `referenceDate`, so "what does this feed look like as of date D" is answerable
  without editing code.
- **Both** run endpoints `unregister` all three names first (§1.2) — the cross-contamination
  guard that keeps the published accuracy number honest after an arbitrary upload.
- A malformed mapping returns HTTP 400 with the parse error, not a stack trace.
- `MAX_UPLOAD_BYTES` is kept in step with `spring.servlet.multipart.max-file-size: 32MB`,
  because Boot rejects an oversized part *before* the controller sees it and the two limits
  must agree or the controller's message never appears.

Uploads are written to a per-run temp directory and the engine reads paths, not streams — so the
upload path and the classpath demo path exercise the identical code.

`GET /api/mapping/template/{source}` is what makes the ingest tab usable rather than merely
present: download the working mapping, retarget it at your own headers, upload it back.

### `ReconRunStore` (99 lines)

```java
private static final int MAX_RUNS = 8;
private final Map<String, ReconRun> runs = new ConcurrentHashMap<>();
private final Map<String, Map<String, ExceptionCase>> casesByRun = new ConcurrentHashMap<>();
private final Deque<String> order = new ArrayDeque<>();
private volatile String latestRunId;
```

In-memory, bounded to 8 runs, evicting oldest-first — *"A demo that ran unbounded"* would grow
without limit across a session of repeated uploads. `casesByRun` is a per-run
`caseId → ExceptionCase` index so `GET /api/case/{caseId}` is a map lookup rather than a scan.
`latestRunId` is what lets every GET endpoint take `runId` as **optional** and default to the
most recent run, which is what makes the UI's page-reload restore work.

### DTOs and `ReconDtoMapper` (399 lines)

Four DTOs, all read-only projections:

| DTO | Lines | Content |
|---|---|---|
| `SummaryDto` | 127 | the scoreboard: record counts, both match rates, all status counts, timings, throughput, exposure, evaluation metrics, AI headline, per-source stats |
| `ExceptionRowDto` | 36 | one queue row: caseId, kind, source, row, order id, codes, impact, severity |
| `CaseDetailDto` | 104 | everything about one case: three records, both verdicts, both evidence lists, settlement batch, AI review, ground-truth label |
| `RecordDto` | 41 | one `CanonicalRecord` flattened for display |

`ReconDtoMapper` is the single translation boundary between the domain model and the wire. It
exists so no domain type is ever serialised directly — a Jackson annotation on
`CanonicalRecord` would make an internal field name a public API contract, and every rename a
breaking change. It is also the only place money is formatted for the wire, via
`MoneyUtils.paiseToRupeeString`.

## 4.5 The browser client

`static/index.html` (257 lines) — four views, one nav bar, no framework:

| View | Content |
|---|---|
| **Overview** | scoreboard (8 metrics), per-hop status tables, source table, AI batch summary |
| **Exceptions** | filterable queue → case detail panel |
| **Accuracy** | confusion matrix, precision/recall/F1, per-row failure outcomes |
| **Ingest** | run the demo batch, or upload 3 feeds + 3 optional mappings + optional reference date |

`static/app.js` (631 lines) opens with the doctrine that governs the whole client:

> Renders whatever the server sends and computes nothing of its own. Not one figure on this page
> is derived in the browser … a client-side calculation is a second implementation of the same
> arithmetic, and the moment it disagrees with the engine, the screen is lying about a measured
> result. Percentages are formatted here; they are not calculated here.

State is four fields: `{runId, summary, rows, selectedCaseId}`. Helpers: `$`/`$$`, `el()`,
`pct()`, `show()` (absent → `'—'`), `api()` (throws with the server's own `message`).

Notable renderers:

- **`renderScoreboard`** — eight metrics: records processed, throughput (`/s` plus the per-phase
  ms breakdown), Hop 1 match rate (`clean of total ledger rows`), Hop 2 match rate
  (`clean of N settlement batches`), open exceptions, exposure at risk, precision, recall, false
  positives. On an unlabelled feed it prints `Accuracy n/a · unlabelled feed` rather than a
  misleading zero.
- **`sourceColumn`** — renders `'not published'` for a null field and `— absent` for a whole
  missing column, with a prose note. The absence distinction from §1.0 survives all the way to
  the pixel.
- **`evidenceTable`** — chips good/bad/warn for PASS/FAIL/UNAVAILABLE, under the header
  `What was compared (paise)`. Paise are **labelled, not converted**: *"reformatting them here
  would mean re-deriving numbers the check already wrote down."* `detailCell` dumps the raw
  detail map, so the audit trail from §2.1 is visible to the reviewer.
- **`selectCase`** ordering — header → three-up record columns → settlement batch table →
  Hop 1 evidence → Hop 2 evidence → ground truth → **AI last, always**. *"The reviewer has the
  complete deterministic case before reading a generated word about it."*
- **`aiBlock`** label: *"AI commentary — advisory, not part of the verdict above."*
- **`renderAiSummary`** prints the explicit skip note when Phase 3 was skipped, plus *"the AI
  layer can only add commentary, never change a verdict."*
- **`renderAccuracy`** — the metrics table, a **failures-only** outcomes table, both footnotes
  (that `MISDIAGNOSED` counts as a miss; that extra codes on a known-bad row are not false
  positives), and an empty state that says what it means: *"Every seeded anomaly was caught with
  an expected code, and no clean row was flagged."*
- **`runUpload`** — three required feeds, three optional `*Mapping` parts, optional
  `referenceDate`; on success it switches to the overview.
- On load, a `GET /api/summary` restores whatever run is already in the store.

`styles.css` (498 lines) is presentational only.

## 4.6 Ground truth and the evaluation harness

### `GroundTruth` (160 lines) — 25 labelled anomaly families

The ground truth is a **static, code-resident** label table, not a column in the data files. That
placement is deliberate: a truth column in the feed would be visible to the engine, and any
accidental read of it would produce a perfect score that means nothing.

`seed(prefix, description, acceptedCodes…)` builds a `LinkedHashMap<String,Label>` where
`Label = (orderIdPrefix, description, Set<String> acceptedCodeNames)`. All 25, verbatim:

**Hop 1 — fee arithmetic (6)**

| Prefix | Seeded fault | Accepted codes |
|---|---|---|
| `ORD-FEE-OVER` | gateway charged more MDR than the rate card allows | `FEE_OVERCHARGE` |
| `ORD-FEE-UNDER` | gateway charged less MDR than the rate card | `FEE_UNDERCHARGE` |
| `ORD-GST-ERR` | GST does not follow from the MDR actually charged | `GST_ERROR` |
| `ORD-TDS-ERR` | TDS deducted at the wrong rate | `TDS_ERROR` |
| `ORD-NET-ERR` | net settled disagrees with the contracted expectation | `NET_AMOUNT_ERROR` |
| `ORD-ARITH` | gateway's own fee figures do not add up to its reported net | `FEE_ARITHMETIC_ERROR`, `FEE_OVERCHARGE` |

**Hop 1 — identity and status (5)**

| Prefix | Seeded fault | Accepted codes |
|---|---|---|
| `ORD-AMT-MIS` | ledger and gateway disagree on the transaction amount | `AMOUNT_MISMATCH` |
| `ORD-STAT-CONF` | ledger says FAILED, gateway says CAPTURED | `STATUS_CONFLICT`, `STALE_LEDGER_STATUS` |
| `ORD-STALE` | ledger still PENDING long after the gateway captured | `STALE_LEDGER_STATUS`, `STATUS_CONFLICT` |
| `ORD-DATE` | capture date implausibly far from the ledger date | `DATE_ANOMALY` |
| `ORD-METH` | payment method differs between the two sources | `PAYMENT_METHOD_MISMATCH` |

**Hop 1 — refunds and retries (4)**

| Prefix | Seeded fault | Accepted codes |
|---|---|---|
| `ORD-REF-NF` | ledger records a refund the gateway has no record of | `REFUND_NOT_FOUND`, `MISSING_IN_GATEWAY` |
| `ORD-REF-DISC` | refund amounts disagree between ledger and gateway | `REFUND_DISCREPANCY` |
| `ORD-RETRY` | two captures on one order — a retry, only one of which is real | `PAYMENT_RETRY_AMBIGUITY` |
| `ORD-MISS-GW` | ledger row the gateway never received | `MISSING_IN_GATEWAY` |

**Hop 2 — settlement (10)**

| Prefix | Seeded fault | Accepted codes |
|---|---|---|
| `ORD-H2-1` | batch the bank statement does not contain | `SETTLEMENT_NOT_IN_BANK`, `SETTLEMENT_MISSING` |
| `ORD-H2-2` | batch long past due and still unpaid | `SETTLEMENT_MISSING`, `SETTLEMENT_NOT_IN_BANK` |
| `ORD-H2-3` | bank credited a different amount than the batch totals | `SETTLEMENT_AMOUNT_MISMATCH` |
| `ORD-H2-4` | refunds explain only part of the shortfall | `SETTLEMENT_PARTIAL_MISMATCH`, `SETTLEMENT_AMOUNT_MISMATCH` |
| `ORD-H2-5` | payout arrived, but later than the settlement cycle allows | `SETTLEMENT_DELAYED` |
| `ORD-H2-6` | bank UTR does not match the one the gateway reported | `UTR_IDENTITY_MISMATCH` |
| `ORD-H2-7` | gateway reports no batch for a captured payment | `NO_SETTLEMENT_ID`, `SETTLEMENT_NOT_YET_BATCHED` |
| `ORD-H2-8` | two bank credits are equally good matches for one batch | `AMBIGUOUS_SETTLEMENT` |
| `ORD-H2-9` | batch past its expected date but inside the missing threshold | `SETTLEMENT_OVERDUE`, `SETTLEMENT_MISSING` |
| `ORD-H2-10` | captured but not yet batched, still within the normal cycle | `SETTLEMENT_NOT_YET_BATCHED`, `NO_SETTLEMENT_ID` |

Several labels accept **more than one** code, and that is not laxity. `ORD-ARITH` seeds a row
whose fee figures both fail to add up *and* sit off the rate card — either finding is a correct
diagnosis of the seeded fault, and demanding one specific code would penalise the engine for
reporting the other true thing.

**`labelFor(String orderId)` — longest prefix wins.** So `ORD-H2-10` is never mistaken for
`ORD-H2-1`. The javadoc names this as the same prefix-shadowing trap
`SettlementIdNarrationSource` had (§2.10), avoided for the same reason: *"`startsWith` alone
would mislabel the row and then report a false miss against it."*

### `ExceptionEvaluator` (230 lines) — four outcomes, per distinct order id

Scoring is per **distinct order id**, not per row, because one seeded fault can span several
rows (a retry is two gateway rows; a refund is a parent and a child) and counting rows would
weight some anomalies double.

```
label == null  &&  flagged      → FALSE_POSITIVE
label == null  && !flagged      → true negative
label != null  &&  code matches → TRUE_POSITIVE
label != null  &&  flagged but no accepted code → MISDIAGNOSED
label != null  && !flagged      → MISSED
```

Two decisions define whether these numbers are honest:

**1. `MISDIAGNOSED` is folded into false negatives for the arithmetic, and surfaced separately
for the reader.** The class javadoc states the alternative and rejects it:

> The alternative is to accept any exception on a seeded row as a hit, which would inflate recall
> by rewarding a flag for the wrong reason.

Flagging `ORD-FEE-OVER` with `DATE_ANOMALY` is not a catch. It is a miss that happens to be
noisy. Counting it as a hit is the single easiest way to manufacture a flattering recall figure,
and the harness refuses to.

**2. An *extra* code on a known-bad row counts as neither a hit nor a false positive.** If the
engine correctly reports `FEE_OVERCHARGE` on `ORD-FEE-OVER` and also reports `DATE_ANOMALY`, the
row is a `TRUE_POSITIVE` and the extra code is not a separate FP. Penalising thoroughness on a
row that is genuinely broken would push the engine toward reporting less.

Also: when no order id in the ledger carries any seeded prefix, the report is
`notApplicable(reason)` — an arbitrary uploaded feed gets `Accuracy n/a · unlabelled feed`
rather than a fabricated 0%.

`EvaluationReport` (109 lines):

```java
record EvaluationReport(boolean applicable, String inapplicableReason,
                        int truePositives, int falseNegatives, int falsePositives,
                        int trueNegatives, int misdiagnosed, List<CaseOutcome> outcomes)
```

with `precision()`, `recall()`, `f1()`, `accuracy()`, and `outcomesWith(Verdict)`.
`CaseOutcome(orderId, sourceName, sourceRowNumber, expectedDescription, expectedCodes,
actualCodes, verdict)` — every scored row carries both what was expected and what the engine
actually said, so any number in the matrix can be audited down to the row.

`Verdict` — `TRUE_POSITIVE`, `MISSED`, `MISDIAGNOSED`, `FALSE_POSITIVE`.

## 4.7 The measured run

Reference date **2026-08-31**. Figures are **identical** on the console path and over HTTP,
which is the check that the two front ends really do share one engine.

### Feed composition

| | |
|---|---|
| Ledger (`ledger.json`, JSON) | **319** records |
| Gateway (`gateway.csv`, CSV) | **330** records |
| Bank (`bank_statement.xlsx`, XLSX) | **69** credits |
| **Total records processed** | **718** |
| Distinct order ids | **318** |
| — clean `ORD-nnnn` | 258 |
| — `ORD-TRAP-*` (unlabelled hard cases) | 10 |
| — labelled-prefix ids | 50, of which **43** are scored anomalies |
| Settlement batches | 68 (67 grouped in this run) |

Three files, three formats, three schemas — the multi-source claim is exercised, not asserted.

### Headline

| Metric | Value |
|---|---|
| **Hop 1 match rate** | **90.91%** (290 clean of 319 ledger rows) |
| **Hop 2 match rate** | **85.07%** (57 clean of 67 settlement batches) |
| `FULLY_RECONCILED` | **241** |
| **Throughput** | **1,865 records/sec** (385 ms deterministic) |
| **Precision** | **88.89%** (40 of 45 flagged were real) |
| **Recall** | **93.02%** (40 of 43 seeded were caught) |
| **F1** | **90.91%** |
| Row accuracy | 97.48% |
| Confusion matrix | TP=40 · FN=3 · FP=5 · TN=270 |

### Per-phase timing

```
ingestMs         358     ← file I/O and parsing dominates, as expected
hop1Ms             7
hop2Ms            20
evalMs             6
deterministicMs  385     → 1,865 rec/s
aiMs          34,572     ← network-bound, 11 sequential LLM calls
totalMs       34,963
```

Ingest is 93% of deterministic time. The matching and validation engine — the part with all the
algorithmic content — costs **27 ms for 718 records across two hops**. That is the number that
says this scales: at 100× the volume, parsing is still the bottleneck.

### Hop 1 detail

```
Stage A generated 319 candidate pairs across 319 ledger records
CLEAN_VERIFIED    290
CLEAN_UNVERIFIED    0
EXCEPTION          26
UNMATCHED           3
gateway orphans     2
```

`CLEAN_UNVERIFIED = 0` is a property of this feed, not of the engine: the gateway publishes
every fee column, so no Hop 1 check ever had to return UNAVAILABLE. On a feed missing a TDS
column the count would be non-zero, and that is the case the three-tier evidence model exists
for.

### Hop 2 detail

```
67 groups covering 316 gateway records
  2 unreconciled members across 2 groups
  1 capture awaiting a payout batch
  1 ungroupable record (no settlement id)
Stage A generated 117 candidate pairs
  64 paired · 3 unpaired
  5 bank orphans (UNMATCHED_BANK_CREDIT)

CLEAN_VERIFIED      47
CLEAN_UNVERIFIED    10
PENDING_SETTLEMENT   0
OVERDUE_SETTLEMENT   1
EXCEPTION            9
NOT_APPLICABLE       0
```

### Combined status, per gateway record

| Status | Count |
|---|---|
| `FULLY_RECONCILED` | **241** |
| `RECONCILED_WITH_TOLERANCE` | 33 |
| `OVERDUE_SETTLEMENT` | 2 |
| `SETTLEMENT_EXCEPTION` | 14 |
| `MATCHED_WITH_EXCEPTIONS` | 26 |
| `UNMATCHED` | 3 |
| all seven others | 0 |

Every one of the twelve statuses is printed, including the seven zeros, per §2.8's pre-seeding
rule.

### Exposure

```
52 open exception cases
totalImpactPaise  85,103,280   →  INR 8,51,032.80
largest single case                INR   56,561.17
```

### AI leg

Live on `gemini-3.1-flash-lite`: 52 cases considered, 10 explained (the
`aiMaxExplainedCases` budget), 0 failed, 42 `NOT_REQUESTED`.

## 4.8 The honest exception list

This is the section the hackathon bar asks for: *"Throughput plus measured accuracy plus an
honest exception list. One cherry-picked match proves nothing."* Precision is 88.89% and recall
is 93.02% — not 100%, and here is every single miss, with its root cause traced into source.

### The 3 false negatives (MISSED — engine reported *nothing*)

| Order | Expected code | Root cause |
|---|---|---|
| `ORD-RETRY-B` | `PAYMENT_RETRY_AMBIGUITY` | `StatusAssigner` only reads the retry pairing flag **inside** its `!failItems.isEmpty()` branch (§2.7). A retry whose arithmetic is otherwise clean lands on `CLEAN_VERIFIED` and the flag is dropped. |
| `ORD-H2-6-B` | `UTR_IDENTITY_MISMATCH` | Hop 2 raised the code, but combined status is `RECONCILED_WITH_TOLERANCE`, whose `isReconciled()` is `true`, so `ExceptionCaseAssembler.addNonReconciledRecords` skips the row (`if (combined.getCombinedStatus().isReconciled()) { continue; }`) and the code never reaches the queue or the evaluator. |
| `ORD-H2-8-B` | `AMBIGUOUS_SETTLEMENT` | Same mechanism as above. |

Both root causes are **one-line fixes** in classes that were explicitly placed out of scope for
this submission. They are reported here rather than patched, and rather than removed from the
labelled set — deleting a label the engine misses is how a scoreboard becomes a decoration.

The second cause is the more interesting of the two, because it is a genuine design tension
rather than an oversight: `isReconciled()` is the right predicate for "should this appear in the
open-items queue", and it is the wrong predicate for "did the engine find anything worth
saying". Those are two different questions sharing one method.

### The 5 false positives (FALSE_POSITIVE — all one structural cause)

| Order | Codes raised | Reality |
|---|---|---|
| `ORD-SPLIT-01` | `SETTLEMENT_AMOUNT_MISMATCH`, `AMBIGUOUS_SETTLEMENT` | one batch paid as **two** bank credits |
| `ORD-SPLIT-02` | `SETTLEMENT_AMOUNT_MISMATCH`, `AMBIGUOUS_SETTLEMENT` | same split payout |
| `ORD-MERGE-01` | `SETTLEMENT_AMOUNT_MISMATCH` | **two** batches paid as one bank credit |
| `ORD-MERGE-02` | `SETTLEMENT_MISSING` | same merged payout — the second batch found no credit left to claim |
| `ORD-DUP-LGR` | `MISSING_IN_GATEWAY` | duplicate ledger entry |

All five trace to the **1:1 constraint in `Hop2GlobalAssigner`** (§2.12). Split and merged
payouts are outside its model, so it pairs one side and the other reads as broken. These rows
were deliberately seeded into the feed *without* being added to `GroundTruth` — they are
unlabelled hard cases, so the engine's wrong answers on them count fully against precision.

That is the point. A dataset shaped to avoid the engine's blind spot would report a higher
number and tell you less. Fixing this properly means replacing greedy 1:1 assignment with an
N:M subset-sum matcher (§5.10), which is a substantial piece of work, not a tuning change.

### What the numbers would look like without this honesty

Removing the five unlabelled split/merge rows would put precision at 100%. Accepting any
exception on a seeded row as a hit (§4.6, decision 1) would put recall higher still. Both moves
are one small edit each, and both would make the figures meaningless. They were not made.

---

# PART 5 — CROSS-CUTTING CONCERNS

## 5.1 Configuration reference — `ReconConfig` (416 lines)

Eighteen tunables. The builder defaults are the *conservative* values; `defaults()` installs the
production-shaped values, and the two differ in five places. Both columns are given, because the
difference between them is where the engine's tolerance for real-world noise lives.

| # | Field | Builder default | `defaults()` | What it controls |
|---|---|---|---|---|
| 1 | `mdrRates` | — | rate card below | per-method MDR percentages |
| 2 | `gstRate` | 0.18 | 0.18 | GST on MDR |
| 3 | `tdsRate` | 0.01 | 0.01 | TDS on gross |
| 4 | `tdsSection` | `"194-O"` | `"194-O"` | reporting label |
| 5 | `feeTolerancePaise` | 5 | **10** | `// 10 paise float truncation buffer` |
| 6 | `amountTolerancePaise` | 0 | **200** | `// Allows fuzzy matching up to a 2 INR discrepancy` |
| 7 | `dateToleranceDays` | 2 | **3** | Hop 1 calendar-day drift before `DATE_DISTANT` |
| 8 | `settlementWindowDays` | 2 | **3** | legacy calendar window |
| 9 | `ambiguousPairConfidenceCap` | 0.5 | 0.5 | ceiling on an `AMBIGUOUS_PAIR` confidence (Hop 1) |
| 10 | `settlementWindowBusinessDays` | 2 | 2 | **T+N** — the Hop 2 age ladder's `window` |
| 11 | `settlementTolerancePaise` | 0 | **10000** | `// 100 INR buffer to absorb injected bank processing fees` |
| 12 | `fuzzySettlementDateToleranceBusinessDays` | 3 | 3 | fuzzy Hop 2 date score bound |
| 13 | `settlementSlightDelayBusinessDays` | 5 | 5 | slight-vs-significant delay boundary |
| 14 | `hop2AmbiguousConfidenceCap` | 0.5 | 0.5 | ceiling on an ambiguous group pairing |
| 15 | `settlementIdSentinels` | the 8 tokens below | same | strings that are **not** batch ids (§2.9) |
| 16 | `aiReviewEnabled` | true | true | Phase 3 master switch |
| 17 | `aiMaxExplainedCases` | 10 | 10 | LLM call budget per run |
| 18 | `aiBatchSummaryEnabled` | true | true | the run-level narrative |

**MDR rate card** (`mdrRates`):

| Method | Rate |
|---|---|
| `UPI` | 0.0% — zero-MDR by regulation |
| `NEFT` | 0.0% |
| `RTGS` | 0.0% |
| `IMPS` | 0.5% |
| `DEBIT_CARD` | 0.9% |
| `NET_BANKING` | 1.2% |
| `WALLET` | 1.5% |
| `CREDIT_CARD` | 1.8% |
| `OTHER` | 2.0% |

UPI at 0.0% is not a placeholder — zero-MDR on UPI is the regulatory position in India, and a
non-zero MDR on a UPI transaction is a genuine `FEE_OVERCHARGE`.

**`settlementIdSentinels`:**
`PENDING_SETTLEMENT` · `PENDING` · `UNSETTLED` · `NOT_SETTLED` · `NONE` · `NA` · `N/A` · `-`

Three of the five `defaults()` overrides are worth reading as statements about the domain:

- **`feeTolerancePaise = 10`** — gateways compute fees in floating point and truncate. A 10-paise
  buffer absorbs their rounding without absorbing a real overcharge.
- **`amountTolerancePaise = 200`** (₹2) — the *fuzzy matching* window, not a validation
  tolerance. `AmountCheck` still demands exactness; this only widens what may be *proposed* as a
  candidate.
- **`settlementTolerancePaise = 10000`** (₹100) — banks deduct processing fees from payouts.
  Below ₹100 a delta reads as `SETTLEMENT_SUM_CLOSE` and yields `CLEAN_UNVERIFIED` (§2.14 rule
  5) — noticed, recorded, but not escalated.

## 5.2 Complete exception, evidence and flag catalogue

### `Hop1Exception` — 16 codes

| Code | Raised when |
|---|---|
| `FEE_OVERCHARGE` | MDR above the rate card beyond `feeTolerancePaise` |
| `FEE_UNDERCHARGE` | MDR below the rate card |
| `GST_ERROR` | GST ≠ 18% of the MDR actually charged |
| `TDS_ERROR` | TDS ≠ 1% of gross |
| `NET_AMOUNT_ERROR` | reported net ≠ the contracted expectation |
| `FEE_ARITHMETIC_ERROR` | the gateway's own figures do not sum to its own net |
| `AMOUNT_MISMATCH` | ledger gross ≠ gateway gross |
| `STATUS_CONFLICT` | statuses disagree |
| `STALE_LEDGER_STATUS` | ledger still PENDING long after capture |
| `DATE_ANOMALY` | date distance beyond `dateToleranceDays` |
| `PAYMENT_METHOD_MISMATCH` | methods disagree |
| `REFUND_NOT_FOUND` | ledger refund with no gateway counterpart |
| `UNRECORDED_REFUND` | gateway refund with no ledger counterpart |
| `REFUND_DISCREPANCY` | refund totals disagree |
| `PAYMENT_RETRY_AMBIGUITY` | multiple captures on one order (see §2.7's limit) |
| `MISSING_IN_GATEWAY` | ledger row with no gateway pairing at all |

### `Hop2Exception` — 11 codes

| Code | Raised when |
|---|---|
| `SETTLEMENT_NOT_IN_BANK` | unpaired batch with no usable expected date |
| `SETTLEMENT_OVERDUE` | `window < age ≤ 2×window` |
| `SETTLEMENT_MISSING` | `age > 2×window` |
| `SETTLEMENT_AMOUNT_MISMATCH` | unexplained Σnet ≠ credit |
| `SETTLEMENT_PARTIAL_MISMATCH` | refunds explain part of the shortfall |
| `SETTLEMENT_DELAYED` | arrived beyond `settlementSlightDelayBusinessDays` |
| `UTR_IDENTITY_MISMATCH` | gateway UTR ≠ bank UTR (status stays `CLEAN_UNVERIFIED`) |
| `NO_SETTLEMENT_ID` | settlement id absent — a data defect |
| `SETTLEMENT_NOT_YET_BATCHED` | sentinel settlement id, past the window |
| `UNMATCHED_BANK_CREDIT` | a bank credit no batch claimed |
| `AMBIGUOUS_SETTLEMENT` | pairing carried `AMBIGUOUS_PAIR` |

### `OrphanType` — 4 (gateway side, §2.4)

`DUPLICATE_CHARGE_SUSPECTED` (HIGH) · `ORPHAN_REFUND` (MEDIUM) ·
`UNIDENTIFIABLE_GATEWAY_RECORD` (MEDIUM) · `MISSING_IN_LEDGER` (HIGH)

### `PreMatchFlag` — 3 (§1.10, non-exception annotations)

`INTRA_SOURCE_DUPLICATE` · `SIGN_ANOMALY` · `DATE_ANOMALY`

### `PairingFlag` — 4

`MULTIPLE_CAPTURES_SAME_ORDER` · `AMBIGUOUS_PAIR` · `PAYMENT_RETRY_AMBIGUITY` ·
`MULTIPLE_BANK_CREDITS_SAME_UTR`

### `PairingMethod` — 6

`EXACT_KEY` (1.00/0.95/0.85) · `UTR_MATCH` (0.90) · `SETTLEMENT_ID_PARSED` (1.00) ·
`AMOUNT_DATE_FUZZY` (scored) · `TEXT_FUZZY` (≤0.40) · `NONE`

### `RefundLinkMethod` — 4

`KEY_BASED` · `FUZZY_LINKED` · `FUZZY_LINKED_AMBIGUOUS` · `UNLINKED`

### `EvidenceType` — all 48, by check

| Check | PASS | FAIL | UNAVAILABLE |
|---|---|---|---|
| H1 amount | `AMOUNT_EXACT` | `AMOUNT_MISMATCH` | — |
| H1 fee 2a MDR | `MDR_VALID` | `MDR_OVERCHARGE`, `MDR_UNDERCHARGE` | `MDR_DATA_UNAVAILABLE` |
| H1 fee 2b GST | `GST_VALID` | `GST_MISMATCH` | `GST_DATA_UNAVAILABLE` |
| H1 fee 2c TDS | `TDS_VALID` | `TDS_MISMATCH` | `TDS_DATA_UNAVAILABLE` |
| H1 fee 2d contract | `NET_VS_CONTRACT_VALID` | `NET_VS_CONTRACT_MISMATCH` | `NET_DATA_UNAVAILABLE` |
| H1 fee 2e internal | `FEE_INTERNALLY_CONSISTENT` | `FEE_INTERNALLY_INCONSISTENT` | `INTERNAL_CONSISTENCY_CHECK_SKIPPED` |
| H1 date | `DATE_EXACT`, `DATE_CLOSE`, `DATE_DRIFT` | `DATE_DISTANT` | — |
| H1 status | `STATUS_AGREE`, `STATUS_AGREE_WITH_REFUND` | `STATUS_CONFLICT`, `STATUS_CONFLICT_STALE_LEDGER` | — |
| H1 method | `PAYMENT_METHOD_MATCH` | `PAYMENT_METHOD_MISMATCH` | `PAYMENT_METHOD_DATA_UNAVAILABLE` |
| H1 refund group | `REFUND_AMOUNT_MATCH` | `REFUND_MISSING_IN_GATEWAY`, `REFUND_MISSING_IN_LEDGER`, `REFUND_AMOUNT_MISMATCH` | — |
| H2 sum | `SETTLEMENT_SUM_EXACT`, `SETTLEMENT_SUM_CLOSE`, `SETTLEMENT_DELTA_EXPLAINED_BY_REFUNDS` | `SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS`, `SETTLEMENT_SUM_MISMATCH` | `SETTLEMENT_SUM_DATA_UNAVAILABLE` |
| H2 date | `SETTLEMENT_DATE_VALID`, `SETTLEMENT_SLIGHTLY_DELAYED` | `SETTLEMENT_SIGNIFICANTLY_DELAYED` | `SETTLEMENT_DATE_DATA_UNAVAILABLE` |
| H2 UTR | `UTR_CONFIRMED` | `UTR_MISMATCH` | `UTR_DATA_UNAVAILABLE` |
| H2 completeness | `SETTLEMENT_BATCH_FULLY_RECONCILED` | — | `SETTLEMENT_CONTAINS_UNRECONCILED_CAPTURES` |

Note the last row: the completeness check has **no FAIL branch at all**, by design (§2.13).

## 5.3 Spring wiring — the composition root

`ReconBeansConfig` (234 lines) declares **27** `@Bean` methods, in pipeline order:

```
ReconConfig · ManualSchemaMapper · SourceRegistrar · PreprocessService
ExactKeySource · FuzzyAmountDateSource · TextSimilaritySource · CandidateGenerator
GlobalAssigner · OrphanDetector · ValidationEngine · Hop1Pipeline
SettlementGrouper · SettlementIdNarrationSource · SettlementUtrSource · FuzzySettlementSource
Hop2CandidateGenerator · Hop2GlobalAssigner · Hop2OrphanDetector
SettlementSumCheck · SettlementDateCheck · SettlementUtrCheck · SettlementCompletenessCheck
Hop2ValidationEngine · Hop2StatusAssigner · CombinedStatusAssigner · Hop2Pipeline
```

The pattern worth naming: **collection injection at three extension points.**

```java
@Bean CandidateGenerator candidateGenerator(List<CandidateSource> sources)          { … }
@Bean ValidationEngine   validationEngine(List<ValidationCheck> checks)             { … }
@Bean Hop2ValidationEngine hop2ValidationEngine(List<Hop2ValidationCheck> checks)   { … }
```

Adding a matcher or a check is **one `@Bean` method and no edit to any existing class**. The six
Hop 1 checks and the four Hop 2 checks are found by type, not enumerated. That is what makes the
"chain is configurable, the system doesn't hardcode 3 sources" claim in the original spec true in
practice rather than aspirationally.

The AI layer's beans are `@Component`-scanned rather than declared here — `AiPromptBuilder`,
`AiReviewPrinter`, `AiReviewService`, `ExceptionCaseAssembler`, `FinancialImpactCalculator`,
`GeminiLlmClient` — as are `ReconEngine`, the web layer, and the eval layer.

### Mode selection — `Application` (49 lines)

```java
new SpringApplicationBuilder(Application.class)
        .web(consoleMode(args) ? WebApplicationType.NONE : WebApplicationType.SERVLET)
        .run(args);
```

`consoleMode` reads **raw argv**, before the context exists, and the javadoc explains why it has
to:

> The web application type has to be fixed at build time, which is earlier than
> `@ConditionalOnProperty` or any `@Value` can be consulted. … a console run that still bound
> port 8080 would fail outright whenever the server was already up, which is exactly when someone
> would reach for the console to cross-check a figure.

It accepts `--recon.console=true`, the bare `--recon.console`, or the system property.

## 5.4 Degradation matrix

Axiom 9. Every optional leg has a defined "off" behaviour, and in no row does the deterministic
verdict change.

| Condition | Behaviour | Deterministic result |
|---|---|---|
| No LLM API key | `AiReviewService` prints `"no LLM API key configured — set the RECON_LLM_API_KEY environment variable"`; every case gets `UNAVAILABLE` | **unchanged** |
| `recon.ai-review-enabled=false` | skip reason names the property | **unchanged** |
| `aiMaxExplainedCases=0` | skip reason names the property | **unchanged** |
| No exception cases | skip reason `"no exception cases to review"` | **unchanged** |
| LLM returns 429/5xx | bounded retry, then that case → `FAILED`; the printer's `Not explained` line reports the count | **unchanged** |
| LLM returns unparseable JSON | case → `FAILED` (any Jackson exception caught) | **unchanged** |
| LLM returns empty strings | `hasContent()` false → `FAILED` | **unchanged** |
| Beyond the case budget | `NOT_REQUESTED` — explicitly *not* `FAILED` | **unchanged** |
| Feed has no seeded labels | `EvaluationReport.notApplicable`; UI shows `Accuracy n/a · unlabelled feed` | **unchanged** |
| A source column is missing | that canonical field is `null`; dependent checks emit `UNAVAILABLE`; status caps at `CLEAN_UNVERIFIED` | correctly **downgraded**, not falsely passed |
| A mapping file is not uploaded | the bundled classpath mapping for that source is used | **unchanged** |
| A mapping file is malformed | HTTP 400 with the parse error | run does not start |
| An upload exceeds 32 MB | HTTP 400 naming the limit | run does not start |
| A cell fails its transform | that one field is `null`, the row survives | correctly downgraded |
| PDF supplied | parsed as CSV and fails there | **known gap** (§5.8) |

## 5.5 Performance characteristics

Measured, reference date 2026-08-31, 718 records (§4.7):

| Phase | Wall clock | Share of deterministic |
|---|---:|---:|
| Ingest (3 files, 3 formats) | 358 ms | 93.0% |
| Hop 1 (candidates → verdicts) | 7 ms | 1.8% |
| Hop 2 (grouping → verdicts) | 20 ms | 5.2% |
| Evaluation | 6 ms | — |
| **Deterministic total** | **385 ms** | **1,865 records/s** |
| AI review (11 network calls) | 34,572 ms | *excluded* |
| Total | 34,963 ms | |

Two readings of that table matter more than the numbers themselves.

**Ingest dominates, and it is dominated by fixed cost.** 358 ms to read 718 rows is not 0.5 ms
per row — it is POI's first-use class loading, Jackson's first-use reflection, and the JIT
seeing each parser once. The matching and validation work that the rest of this document
describes accounts for **27 ms of the 385**. The engine is not the bottleneck at this volume;
the JVM warming up is. Which means `recordsPerSecond` at this scale is a *floor* set by startup,
not a steady-state ceiling.

**The AI phase is 89% of total wall clock and 0% of `recordsPerSecond`** — deliberately, per the
`Timings.recordsPerSecond` rationale in §4.2. Eleven sequential HTTPS round-trips to a
rate-limited free-tier endpoint at ~3 s each is a network-latency figure, not a throughput
figure, and averaging it into a records-per-second number would describe Google's queue rather
than this system's engine.

### Complexity

| Stage | Cost | Bound |
|---|---|---|
| Parse | O(n) per file | one pass, streaming |
| Canonicalise | O(n × mapped columns) | 6–17 columns |
| Pre-match validation | O(n) | plus one `LinkedHashMap` per index |
| Pool build | O(n log n) | the `BY_DATE_THEN_ROW` sort |
| Refund linking | O(r × w) | r refunds × 30-day window population |
| H1 exact-key candidates | O(n) | O(1) index lookup per record |
| H1 fuzzy candidates | O(n log n + n·w) | binary search into the date-sorted view, so w is the window population, **not** n |
| H1 text candidates | O(k²) | k = records with **no** usable key — 3 in the measured run |
| H1 assignment | O(c log c + c) | sort by `CANDIDATE_ORDER`, one greedy pass with `IdentityHashMap` claims |
| H1 validation | O(pairs × 6) | each check O(1) except `RefundGroupCheck`, O(group size) |
| H2 grouping | O(m) | two passes over gateway records, m = 316 |
| H2 candidates | O(g·w + g) | g = 67 groups; narration is a compiled-regex scan per bank row |
| H2 assignment | O(c log c + c) | same shape as H1 |
| H2 validation | O(g × 4) | sum check is O(group size) |
| Case assembly | O(e log e) | e = 52 cases, sorted by `BY_FINANCIAL_IMPACT` |
| AI review | O(min(e, budget)) network calls | budget = `aiMaxExplainedCases` + 1 |

The one quadratic term — `TextSimilaritySource` — is quadratic only in the count of records with
**no** order id, payment id, settlement id *or* UTR. That set is empty on a well-mapped feed and
was 3 rows here. The date-window binary search in `SourcePool` (§1.13) is what keeps fuzzy
matching out of the same trap.

### Memory

Every record, pairing, evidence item and case is held in heap for the run's duration, because
the report is assembled at the end and the UI serves it afterwards. That is a batch-tool
decision: one `CanonicalRecord` is on the order of a few hundred bytes, so 718 records is
noise and even a million-row feed would be tens of megabytes of records plus their indexes.
`ReconRunStore` caps retained runs at **8**, evicting oldest-first, so a long-lived server does
not grow without bound.

What is *not* measured, and should not be inferred: throughput at 10⁵–10⁶ rows. A 100k-record
fixture existed earlier in this repository's history and was removed for size. The complexity
table above says the deterministic phases should stay near-linear with one n log n sort, and
ingest should stop being fixed-cost-dominated somewhere in the low thousands — but that is an
argument from the algorithms, not a measurement, and it is presented as such.

### If it did need to be faster

Ingest is the only phase worth optimising, and the fix is trivial: three independent files on
three threads (§5.10 item 10). Everything after ingest costs 27 ms. Optimising a 27 ms budget
because a 358 ms one sits in front of it would be the wrong move, and it is worth saying so
explicitly in a document that spends 1,300 lines on those 27 ms.

## 5.6 Security posture (whole system)

| Surface | Control |
|---|---|
| LLM API key | env-only (`RECON_LLM_API_KEY`, alias `GEMINI_API_KEY`); `YOUR_API_KEY_HERE` sentinel treated as unconfigured; never logged |
| LLM request bodies | `store: false` on every request — no server-side retention of payment data |
| LLM transport | `Redirect.NEVER` so the key header cannot cross hosts; 10 s connect / 60 s request timeouts |
| LLM logging | endpoint + status + latency + byte count only; error bodies parsed and discarded, never logged |
| Upload size | 32 MB per feed, 100 MB per request (Boot), 256 KB per mapping — enforced at both layers |
| Upload type | mappings must be `.json` and must parse as a `SchemaMapping` |
| Mapping expressiveness | six closed `TransformType`s; a mapping file is **declarative data**, never executable |
| Cross-run contamination | both run endpoints `unregister` all three mapping names before ingest |
| Upload storage | per-run temp directory; no upload is written into the classpath or the repo |
| Memory | `ReconRunStore` bounded to 8 runs, oldest-first eviction |
| Secret at rest | the operator's real key lives in `~/.recon_llm_key`, mode `600` |

What is **not** there, and should be stated: there is no authentication, no authorisation, and no
TLS termination in the app. This is a single-operator batch tool bound to `localhost:8080`.
Exposing it beyond a workstation requires an auth layer and a reverse proxy — §5.10.

## 5.7 Testing posture

Standing constraint on this codebase: **no new tests, no edits to existing tests.** Stated
plainly, the current state is:

- Unit and integration tests exist under `src/test`, including `Hop1PipelineIntegrationTest`
  (which constructs `new ManualSchemaMapper()` directly, so the bean change in §1.2 did not
  affect it) and `CandidateFilterTest`.
- **Three tests fail**, and they predate the current dataset. They were written against an
  earlier fixture and an earlier rule.
- One of the three is specifically diagnosed: `CandidateFilterTest.rejectsLinkedRefundChild`
  encodes `CandidateFilter`'s **superseded** absolute refund rule, before the "unless the ledger
  row is itself the refund" exemption was added (§2.2, rule 3). The test is wrong; the code is
  right.

The verification actually relied on for this system is different in kind, and stronger for the
property that matters: **the labelled ground truth in §4.6 is a regression suite of 25 seeded
anomalies scored on every run**, and the console/HTTP cross-check confirms both front ends
produce identical figures. A change that breaks matching shows up as a recall drop on the
scoreboard, in the same run that produces the report.

That said — the failing tests are technical debt, and the honest statement is that they should be
rewritten against the current fixture rather than left red.

## 5.8 Known limitations and documentation drift

### Modelling limits

| # | Limitation | Consequence | Where |
|---|---|---|---|
| 1 | **Hop 2 is strictly 1:1 group→credit** | split and merged payouts are outside the model — **all 5** measured false positives | §2.12, §4.8 |
| 2 | **Greedy assignment, not optimal** | a locally-best commitment can block a globally better assignment; the Hungarian algorithm would not | §2.3 |
| 3 | **No bank-holiday calendar** | a payout spanning a holiday reads as one business day late | §1.8 |
| 4 | **`PAYMENT_RETRY_AMBIGUITY` requires a co-occurring FAIL** | a clean retry is never flagged — 1 measured false negative | §2.7, §4.8 |
| 5 | **`isReconciled()` gates the exception queue** | a Hop 2-only finding on a `RECONCILED_WITH_TOLERANCE` row never surfaces — 2 measured false negatives | §2.17, §4.8 |
| 6 | **No fee-tolerance calibration** | tolerances are hand-set, not learned from observed distributions | §5.1 |
| 7 | **Batch-level deltas are not apportioned** | a batch break is priced at batch grain and labelled as such, not attributed to a member | §2.13, §3.2 |
| 8 | **`totalImpactPaise` over-counts shared breaks** | direction of the error is documented rather than corrected | §3.2 |

### Wiring gaps

| # | Gap | Status |
|---|---|---|
| 9 | `PdfParser` (119 lines) is complete but `ReconEngine.formatOf` has **no `.pdf` branch** | dead by routing; a `.pdf` is parsed as CSV and fails |
| 10 | `LlmSchemaMapper` (129 lines) is complete but returned by **no bean** | deliberately unwired; `ManualSchemaMapper` is the only mapping path |
| 11 | Commented-out exception/orphan/audit blocks in `ReportPrinter` and `Hop2ReportPrinter` | superseded by the browser UI; retained deliberately |
| 12 | No persistence — `ReconRunStore` is in-memory, 8 runs | by design for a batch tool |
| 13 | No auth, no TLS | localhost-only tool |

### Documentation drift — three places where a comment disagrees with the code

Recorded rather than quietly fixed, because a reader who trusts a stale comment is worse off than
one who knows it is stale.

| # | Location | The comment claims | The code does |
|---|---|---|---|
| 14 | `ReconConfig.getSettlementTolerancePaise()` javadoc | *"Default 0 — exact only"* | `defaults()` installs **10000** (₹100) |
| 15 | `DemoRunner` class javadoc | the gateway *"carries no settlement UTR column"* | `demo_gateway.mapping.json` maps `settlement_utr → utr`, and Hop 2's UTR check depends on it |
| 16 | `application.yml` LLM comment | *"LlmSchemaMapper falls back to the deterministic ManualSchemaMapper"* | `LlmSchemaMapper` is not wired at all, so there is nothing to fall back *from* |

All three are comment-only defects — no behaviour depends on them. #14 is the one most likely to
mislead: a reader configuring a new feed would expect exact-sum matching and get a ₹100 buffer.

## 5.9 Delta versus the original design spec

`Architecture.pdf` ("COMPLETE SYSTEM FLOW — FINAL REVISION") was written before implementation.
Every divergence, and why.

### Implemented as specified

Phase 1's LLM-detector-only boundary · the five-source candidate model · three-tier evidence ·
three orphan tags (grown to four) · six Hop 1 checks with 2a–2e · settlement grouping · the three
narration patterns · Check 1b refund netting · the refusal to guess which batch member caused a
delta · the twelve-row combined status matrix · Phase 3 as strictly additive · Phase 4 ground
truth with *"Report this honestly — judges want to see measured calibration, not claimed
calibration."*

### Added, absent from the spec entirely

| Addition | Why it had to exist |
|---|---|
| **`SettlementCompletenessCheck`** (fourth Hop 2 check) | without it, a batch containing unrecorded captures reports `CLEAN_VERIFIED` on a coincidental sum — the most dangerous false negative available (§2.13) |
| **The settlement-id sentinel mechanism** | real gateways write `PENDING_SETTLEMENT` into the id column; treating it as a batch id creates one giant fictitious batch (§2.9) |
| **Identity equality for `CanonicalRecord` / `SettlementGroup`** | value equality silently deletes duplicate charges, the exact anomaly the system hunts (§1.4) |
| **`FinancialImpactCalculator`** | the spec ranked exceptions by type; money is the actual triage order (§3.2) |
| **`ExceptionCaseAssembler`** | three shapes → one ranked queue, without inventing statuses for orphans (§3.1) |
| **Business-day arithmetic** | settlement cycles are quoted in business days; calendar days mis-age every Friday capture (§1.8) |
| **The uniqueness multiplier** in both fuzzy matchers | a common amount is weak evidence and a rare one is strong; the spec's fuzzy scorer did not distinguish them (§2.1) |
| **`ID_END` boundary assertion** in narration matching | `STL-2608-1` otherwise matches `STL-2608-10` (§2.10) |
| **Longest-prefix-wins** in `GroundTruth.labelFor` | the same trap, in the scorer (§4.6) |
| **`ambiguousPairConfidenceCap` / `hop2AmbiguousConfidenceCap`** | ambiguity has to be *priced*, not just flagged |
| **The whole Spring composition root** — 27 beans, collection injection at three points | the spec described a pipeline, not a wiring strategy (§5.3) |
| **The whole HTTP layer** — 9 endpoints, `ReconRunStore`, `ReconDtoMapper`, 4 DTOs | not in the spec at any level (§4.4) |
| **The whole browser UI** — 4 views, 631 lines of JS, "computes nothing" doctrine | not in the spec (§4.5) |
| **Console mode** and the dual-entry `Application` switch | not in the spec (§4.3, §5.3) |
| **Mapping upload + template endpoint + `MAX_MAPPING_BYTES`** | the spec assumed an LLM would obviate manual mappings; with the LLM deferred, this is what makes "reconcile your own feeds" real (§4.4) |
| **`MoneyUtils` / `DateUtils` / `FeeMath` / `JaroWinkler`** | the spec described the arithmetic, not where it lives (§1.6–1.9) |
| **The full LLM security posture** — `store:false`, no redirects, no-key-in-logs, quota-aware backoff | the spec did not consider transport security or free-tier quota at all (§3.6) |
| **Measured numbers** | the spec had none, being pre-implementation (§4.7) |
| **The honest FP/FN list with root causes traced to source** | the spec asked for honesty; this is the discharge of it (§4.8) |

### Specified but deliberately not built

| Spec feature | Decision |
|---|---|
| **Phase 3 step 3.2 — LLM pattern analysis** | not implemented. *"it asks a language model to do statistics across hundreds of rows … the highest hallucination risk in the design for output the architecture itself calls advisory."* Replaced by Java-computed statistics that the model narrates (§3.9) |
| **PDF ingest, cached by SHA-256** | `PdfParser` built, not routed. The spec's design also required an LLM to interpret statement prose, which was deferred with the rest of the LLM ingest path (§5.8 #9) |
| **`LlmSchemaMapper` as the live mapping path** | built, unwired by decision; `ManualSchemaMapper` + uploadable mappings serve the same need deterministically (§1.2) |
| **Hungarian / optimal assignment** | the spec listed it under production considerations; greedy is what ships (§5.8 #2) |
| **PostgreSQL persistence, incremental matching, tolerance calibration** | all spec "production considerations", all still open (§5.10) |

### Where the built system contradicts the spec

The spec's Phase 1 says *"Any field that doesn't exist in the source gets null. Never
fabricated."* — honoured exactly. The spec's *"The LLM is a one-time schema detector"* boundary
is honoured **more** strictly than specified, by not invoking an LLM in Phase 1 at all.

There is no place where the built system does something the spec forbade.

## 5.10 Production roadmap

Ordered by the ratio of correctness gained to work required.

**1. N:M settlement assignment.** Replace greedy 1:1 in `Hop2GlobalAssigner` with a subset-sum /
bipartite-with-multiplicity matcher so split and merged payouts are modelled rather than
mis-flagged. This alone removes **all five** measured false positives and takes precision to
100% on the current feed. It is the single highest-value change in this list.

**2. Close the two false-negative paths.** Move the `PAYMENT_RETRY_AMBIGUITY` check out of
`StatusAssigner`'s FAIL branch; separate "should appear in the open queue" from "the engine found
something" in `ExceptionCaseAssembler`. Two small edits, three recovered recall points, and both
were deliberately deferred rather than missed.

**3. Persistence.** PostgreSQL behind `ReconRunStore`'s existing interface — runs, cases,
evidence, and outcomes. Everything needed is already an immutable record; the store is the only
thing that has to change. Unlocks trend analysis, which is where reconciliation value compounds.

**4. Tolerance calibration.** `feeTolerancePaise` and `settlementTolerancePaise` are hand-set.
Fit them from the observed delta distribution per gateway and per payment method, and report the
fitted values so a tolerance is a measured fact rather than a guess.

**5. Incremental matching.** Today every run is a full batch. Persisting pairings lets a daily run
match only new rows against an open-items carry-forward — the difference between a demo and an
operational tool.

**6. A holiday calendar.** Region-configurable, injected into `DateUtils`. Removes a whole class
of spurious `SETTLEMENT_SLIGHTLY_DELAYED` findings around festivals.

**7. Auth, TLS, and multi-tenancy.** Required before this is exposed beyond a workstation.

**8. Wire the deferred paths.** Add `.pdf` to `ReconEngine.formatOf`; re-enable
`LlmSchemaMapper` behind a config flag with `ManualSchemaMapper` as the fallback the
`application.yml` comment already describes.

**9. Rewrite the three failing tests** against the current fixture, and add a regression test
that asserts the §4.7 figures so an accuracy drop breaks the build.

**10. Parallelise ingest.** Three independent files, three cores. Ingest is 93% of deterministic
wall-clock, so this is the only performance change worth making — and it is worth noting that at
current volumes the engine does not need it.

---

# APPENDICES

## Appendix A — File inventory

`src/main` — 19,977 lines. Largest 40 classes by line count:

| Lines | Class | Package |
|---:|---|---|
| 488 | `AiPromptBuilder` | ai |
| 442 | `ReconController` | web |
| 423 | `ExceptionCase` | ai.model |
| 416 | `ReconConfig` | config |
| 410 | `GeminiLlmClient` | ai |
| 399 | `ReconDtoMapper` | web |
| 342 | `Hop2StatusAssigner` | validation.hop2 |
| 301 | `Hop2ReportPrinter` | pipeline.hop2 |
| 298 | `ExceptionCaseAssembler` | ai |
| 287 | `SettlementGrouper` | matching.hop2 |
| 268 | `CanonicalRecord` | model |
| 236 | `AiReviewPrinter` | ai |
| 234 | `ReconBeansConfig` | config |
| 230 | `ExceptionEvaluator` | eval |
| 226 | `RefundLinker` | preprocess |
| 225 | `Hop2Pipeline` | pipeline.hop2 |
| 225 | `FinancialImpactCalculator` | ai |
| 216 | `Hop2Report` | pipeline.hop2 |
| 207 | `ReconEngine` | engine |
| 193 | `SettlementGroup` | model.hop2 |
| 193 | `AiReviewService` | ai |
| 188 | `FeeArithmeticCheck` | validation.hop1.checks |
| 175 | `Hop2GlobalAssigner` | matching.hop2 |
| 168 | `SettlementSumCheck` | validation.hop2.checks |
| 165 | `ValueNormalizer` | ingest |
| 160 | `GroundTruth` | eval |
| 155 | `CanonicalRecordFactory` | ingest |
| 152 | `PreMatchValidator` | preprocess |
| 148 | `AiReviewReport` | ai.model |
| 147 | `SettlementIdNarrationSource` | matching.hop2.candidates |
| 129 | `LlmSchemaMapper` | ingest *(unwired)* |
| 128 | `RefundGroupCheck` | validation.hop1.checks |
| 127 | `SummaryDto` | web.dto |
| 126 | `DateUtils` | util |
| 126 | `ReportPrinter` | pipeline.hop1 |
| 126 | `FuzzySettlementSource` | matching.hop2.candidates |
| 125 | `Hop1Pipeline` | pipeline.hop1 |
| 123 | `PoolBuilder` | matching |
| 122 | `GlobalAssigner` | matching.hop1 |
| 119 | `PdfParser` | ingest *(unrouted)* |

Then: `Hop2CandidateFilter` 114 · `StatusAssigner` 114 · `FuzzyAmountDateSource` 113 ·
`ManualSchemaMapper` 110 · `JsonParser` 109 · `EvaluationReport` 109 ·
`SettlementCompletenessCheck` 108 · `SourcePool` 107 · `CaseDetailDto` 104 · `CsvParser` 104 ·
`PreMatchReport` 100 · `ReconRunStore` 99 · `DemoRunner` 99 · `XlsxParser` 94 ·
`EvaluationPrinter` 88 · `SettlementDateCheck` 87 · `CombinedStatusAssigner` 87 ·
`StatusAgreementCheck` 86 · `ExactKeySource` 85 · `EvidenceType` 83 · `Hop1Report` 82 ·
`SettlementPairing` 82 · `AiExplanation` 81 · `Hop2OrphanDetector` 79 ·
`SettlementCandidatePair` 79 · `PairingResult` 79 · `ColumnMapping` 79 · `Evidence` 78 ·
`SettlementUtrCheck` 76 · `CandidatePair` 73 · `Hop2CandidateGenerator` 72 · `CombinedResult` 70 ·
`TextSimilaritySource` 70 · `SourceRegistrar` 70 · `AiCaseReview` 69 · `CandidateFilter` 66 ·
`UnbatchedRecordResult` 66 · `SettlementGrouping` 66 · `TransactionGroup` 66 · `ReconRun` 66 ·
`Hop2Result` 65 · `SettlementUtrSource` 64 · `MoneyUtils` 62 · `DateAlignmentCheck` 61 ·
`RefundLinkage` 61 · `CanonicalField` 61 · `RootCauseCategory` 60 · `CombinedStatus` 59 ·
`BatchSummary` 59 · `PreprocessService` 58 · `AmountCheck` 55 · `Hop1Result` 55 ·
`OrphanResult` 52 · `SourceDescriptor` 52 · `RawTable` 51 · `Hop2OrphanResult` 50 ·
`PaymentMethodCheck` 49 · `Application` 49 · `Hop2ValidationEngine` 48 · `TransformType` 47 ·
`ValidationEngine` 45 · `FeeMath` 44 · `Hop2CandidateSource` 44 · `RecordDto` 41 ·
`CandidateSource` 41 · `ValidationCheck` 40 · `SchemaMapping` 39 · `AiSeverity` 37 ·
`ExceptionRowDto` 36 · `Hop2ValidationCheck` 36 · `PreparedSource` 34 · `JaroWinkler` 28 ·
`Hop2Status` 27 · `Hop1Exception` 25 · `RawTableParser` 25 · `AiReviewStatus` 22 ·
`Hop2Exception` 21 · `SchemaMapper` 21 · `PairingMethod` 20 · `ExceptionCaseKind` 20 ·
`PaymentMethod` 17 · `TransactionStatus` 15 · `LlmClient` 15 · `SourceType` 14 · `FileFormat` 14 ·
`TransactionType` 13 · `OrphanType` 12 · `RefundLinkMethod` 12 · `Hop1Status` 11 ·
`PreMatchFlag` 11 · `PairingFlag` 11 · `EvidenceCategory` 10.

Resources: `data/ledger.json` 3830 · `static/app.js` 631 · `static/styles.css` 498 ·
`static/index.html` 257 · `mappings/demo_gateway.mapping.json` 76 · `application.yml` 64 ·
`mappings/demo_ledger.mapping.json` 51 · `mappings/demo_bank.mapping.json` 29.

## Appendix B — Running it

**Never `mvn clean`** on this repository: `target/` is tracked in git, and builds are offline.

Compile:

```bash
mvn -o compile
```

Compile and show only errors:

```bash
mvn -o compile 2>&1 | sed 's/\x1b\[[0-9;]*m//g' | grep -E "^\[ERROR\]"
```

Web UI at `http://localhost:8080`:

```bash
mvn -o -q spring-boot:run
```

Console batch report — all four sections to stdout, then exit:

```bash
mvn -o -q spring-boot:run -Dspring-boot.run.arguments=--recon.console=true
```

With the AI layer live (the key is never pasted, echoed or committed):

```bash
RECON_LLM_API_KEY="$(cat ~/.recon_llm_key)" mvn -o -q spring-boot:run
```

Without a key the engine produces every deterministic verdict unchanged and prints the Phase 3
skip notice.

## Appendix C — Reconciling your own three feeds

1. **Get the templates.** `GET /api/mapping/template/ledger`, `/gateway`, `/bank` — or the
   *download template* links in the Ingest tab. These are the working demo mappings.
2. **Retarget each template at your headers.** Change only the **keys** (your column names).
   Leave `canonical_field` values alone — they are the closed vocabulary in §1.4. Pick a
   `transform` from the six in §1.3. A column you have no use for can simply be omitted.
3. **Money columns** must use `rupees_to_paise`; **date columns** must use `parse_date` with the
   right `format` string.
4. **The three fields that carry Hop 2** are worth checking twice: the gateway needs
   `settlement_id`, and the gateway and bank must map their UTRs into the **same** `utr`
   namespace. If your bank statement has no UTR column, put the batch id in `description` and
   `SettlementIdNarrationSource` will find it.
5. **Upload** in the Ingest tab: three feeds (`.csv`, `.json` or `.xlsx`), optionally the three
   mappings, optionally a reference date. Omitted mappings fall back to the bundled ones.
6. **Read the pre-match key-coverage log line first.** `keys(order=…, payment=…, settlement=…,
   utr=…)` — a zero there is a mapping typo, and it is far faster to diagnose than the match-rate
   collapse it would otherwise cause.
7. **Accuracy will read `n/a`** unless your order ids carry the `GroundTruth` prefixes. That is
   correct: precision and recall are meaningless without labels. To score your own feed, add
   `seed(...)` entries to `GroundTruth` for your anomaly families.
8. **Tune `ReconConfig`** if your gateway's rate card differs — `mdrRates`, `feeTolerancePaise`,
   `settlementWindowBusinessDays`, `settlementTolerancePaise` are the four that matter most
   (§5.1).

## Appendix D — Glossary

| Term | Meaning |
|---|---|
| **Paise** | 1/100 rupee. The system's only monetary unit; always a `long` |
| **MDR** | Merchant Discount Rate — the gateway's percentage fee |
| **GST** | 18% goods-and-services tax, charged **on the MDR**, not on the transaction |
| **TDS** | Tax Deducted at Source, 1% of gross under §194-O |
| **UTR** | Unique Transaction Reference — the bank's identifier for a payout |
| **Settlement batch** | a group of captures the gateway pays out as one bank credit |
| **T+N** | a payout arriving N **business** days after capture |
| **Hop 1** | ledger → gateway, 1:1, transaction grain |
| **Hop 2** | settlement batch → bank credit, Many:1, payout grain |
| **Evidence** | one check's finding: type, PASS/FAIL/UNAVAILABLE, message, detail map |
| **Orphan** | a record in one source with no counterpart in the other |
| **Sentinel** | a placeholder string in the settlement-id column meaning "not batched yet" |
| **`CLEAN_UNVERIFIED`** | nothing failed, but something could not be checked |
| **`FULLY_RECONCILED`** | `CLEAN_VERIFIED` on **both** hops — the only caveat-free status |
| **MISDIAGNOSED** | a seeded anomaly flagged with a code that does not describe it; counted as a **miss** |
| **Exposure** | Σ of per-case quantified financial impact; deliberately over-counts shared batch breaks |

---

*End of document. Every figure in Part 4 was produced by the code described in Parts 1–3, at
reference date 2026-08-31, and is reproducible by the commands in Appendix B.*
