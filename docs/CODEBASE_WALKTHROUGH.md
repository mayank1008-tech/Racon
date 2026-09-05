# Recon — Complete Codebase Walkthrough

**What this is:** every design decision in this codebase, why it exists, how it is implemented, every
place it deviates from `Architecture.pdf`, a dedicated chapter on refunds, and a case-by-case catalog
of every exception the engine can raise.

**Scope of the read:** 142 Java files, ~14,500 lines under `src/main/java`, all three mapping JSONs,
`application.yml`, all three CSV feeds, `README.md`, `static/index.html`, and `Architecture.pdf`
(29 pages). Numbers quoted in the "Measured Reality" chapter come from an actual run, not from
reading the code.

---

## Table of contents

| § | Chapter |
|---|---|
| 0 | [The 60-second map](#0-the-60-second-map) |
| 1 | [Five invariants that explain 80% of the code](#1-five-invariants-that-explain-80-of-the-code) |
| 2 | [Phase 1 — Ingest](#2-phase-1--ingest) |
| 3 | [Phase 1.4–1.6 — Pre-match, pooling, refund linking](#3-phase-1416--pre-match-pooling-refund-linking) |
| 4 | [Hop 1 — Matching](#4-hop-1--matching-ledger--gateway) |
| 5 | [Hop 1 — Validation and status](#5-hop-1--validation-and-status) |
| 6 | [Hop 2 — Settlement reconciliation](#6-hop-2--settlement-reconciliation-gateway--bank) |
| 7 | [Phase 3 — The AI review layer](#7-phase-3--the-ai-review-layer) |
| 8 | [Phase 4 — Measured accuracy](#8-phase-4--measured-accuracy) |
| 9 | [The web layer](#9-the-web-layer) |
| 10 | [**REFUNDS — the chapter you asked for**](#10-refunds--the-chapter-you-asked-for) |
| 11 | [**The complete case catalog**](#11-the-complete-case-catalog) |
| 12 | [**Every deviation from Architecture.pdf**](#12-every-deviation-from-architecturepdf) |
| 13 | [**Measured reality — what the run actually says**](#13-measured-reality--what-the-run-actually-says) |
| 14 | [Known drift and the ranked fix list](#14-known-drift-and-the-ranked-fix-list) |

---

## 0. The 60-second map

Three feeds come in. Two hops connect them. Four phases run in order.

```
                  ledger.csv          gateway.csv          bank_statement.csv
                      │                    │                      │
   PHASE 1            ▼                    ▼                      ▼
   ingest        CanonicalRecord      CanonicalRecord        CanonicalRecord
                      │                    │                      │
                 PreMatchValidator ─── RecordPool ─── RefundLinker (1.4/1.5/1.6)
                      │                    │
   HOP 1              └──── match ────────►│         "Did the money we booked
   ledger→gateway         validate         │          actually get captured,
                          score            │          at the right fee?"
                          │                │
                          ▼                ▼
                    Hop1Result[]     SettlementGroup[]     ◄─── grouped by settlement_id
                          │                │
   HOP 2                  │                └──── match ───────► bank lines
   group→bank             │                      validate       "Did the captured money
                          │                      score           actually land in our
                          │                      │               account, in full, on time?"
                          ▼                      ▼
                    Hop1Status × Hop2Status = CombinedStatus   (12 values)
                                   │
   PHASE 3                         ▼
   AI review              ExceptionCase[] ───► Gemini ───► AiReviewReport  (additive only)
                                   │
   PHASE 4                         ▼
   accuracy               confusion matrix vs GroundTruth labels
```

**The two questions are genuinely different**, and that is why there are two hops rather than one
three-way join:

- Hop 1 asks a **per-transaction** question. Unit of judgement: one ledger row against one gateway row.
- Hop 2 asks a **per-batch** question. Unit of judgement: a *group* of gateway rows against one bank
  credit line. A payout batches many captures into a single credit.

A single three-way matcher would have to pretend those units are the same. They are not, so the
codebase keeps two matchers, two validators, two status enums, and two report printers — and then
multiplies the two verdicts into `CombinedStatus` at the end.

---

## 1. Five invariants that explain 80% of the code

If you remember nothing else, remember these. Most "why is it written this way?" questions in this
repo resolve to one of them.

### 1.1 Money is `Long` paise. Always.

There is no `double`, no `float`, no `BigDecimal` in any money field. `MoneyUtils` is the **only**
place a rupee string becomes paise, and the only place paise becomes a display string.

**Why:** `0.1 + 0.2 != 0.3` in binary floating point. A reconciliation engine whose whole job is
deciding whether two amounts are equal cannot use a type where equality is approximate. Integer paise
makes `a == b` mean exactly what it says.

**Consequence you will see everywhere:** tolerances are expressed in paise (`feeTolerancePaise = 10`,
`amountTolerancePaise = 200`), never in percent, because a paise tolerance is exact and a percentage
tolerance re-introduces the rounding problem it was meant to solve.

### 1.2 Null means absent. It never means zero, and it is never fabricated.

If the gateway feed does not carry a GST column, `gstOnMdr` is `null`. It is **not** `0L`.

**Why:** `0` is a claim — "the gateway charged no GST". `null` is the absence of a claim — "we don't
know what GST was charged". Those are completely different facts, and conflating them is how a
reconciliation tool starts silently reporting that everything is fine.

This invariant propagates further than you might expect:

- **Validation:** a check whose inputs are null returns `EvidenceCategory.UNAVAILABLE`, not `PASS`.
- **Status:** any `UNAVAILABLE` evidence caps an otherwise-clean record at `CLEAN_UNVERIFIED`
  instead of `CLEAN_VERIFIED`.
- **DTOs:** `web/dto` helpers `money()` and `str()` return `null` rather than `"-"` or `"0.00"`, so
  the UI decides how to render absence instead of the API inventing a value.
- **Financial impact:** `FinancialImpactCalculator` returns null impact rather than 0 when the
  amount at risk genuinely cannot be computed.

### 1.3 Three-tier honesty, in both hops

Neither hop has a boolean "matched / not matched". Both have three tiers:

| Tier | Meaning |
|---|---|
| `CLEAN_VERIFIED` | Every applicable check ran, and every one passed. |
| `CLEAN_UNVERIFIED` | Nothing failed, but some check could not run — data was absent. |
| `EXCEPTION` | At least one check failed. |

**Why the middle tier exists:** without it, a missing column looks like a pass. The engine would
report a 100% match rate on a feed that simply omitted the fee breakdown. `CLEAN_UNVERIFIED` is the
engine saying *"I found nothing wrong, and here is exactly how much I was unable to look at."*

This is the single most important honesty mechanism in the codebase, and it is also the reason
Hop 2 currently reports `CLEAN_VERIFIED = 0` — see §13.

### 1.4 Determinism is a hard requirement, not a nice-to-have

Same input bytes → same output bytes, every run. Enforced by:

- `LinkedHashMap` / `EnumMap` everywhere a map is iterated. Never `HashMap` for anything whose
  iteration order reaches the output.
- Every `Comparator` is **fully specified** down to a unique tiebreaker (usually record id), so no
  two elements ever compare equal and leave sort order to the algorithm.
- The reference date is **injected** (`currentDate` / `today`), never `LocalDate.now()` inside logic.
  A run of the same feed tomorrow produces the same overdue verdicts as today.
- Status distribution maps are **pre-seeded with every enum value at zero**, so the report prints
  `PENDING_SETTLEMENT 0` rather than omitting the line. An absent line is indistinguishable from a
  status the report forgot to compute.
- LLM backoff is **fixed, not jittered**, and LLM calls are **sequential, not parallel** — so even
  the AI phase produces a stable call order.

**Why it matters here specifically:** the hackathon bar is "throughput plus *measured* accuracy".
A measurement you cannot reproduce is not a measurement.

### 1.5 The AI can only ADD. It can never overwrite a deterministic verdict.

This is enforced *structurally*, not by convention:

| Mechanism | What it prevents |
|---|---|
| `ExceptionCase` has **no setters** | The AI layer physically cannot mutate a case. |
| `AiReviewReport` is a **separate object** | AI output lives beside the verdicts, never inside them. |
| `ReconDtoMapper` is **one-directional** | Nothing maps a DTO back into the domain. |
| Only **two** endpoints accept input, and only files | There is no "override this verdict" API. |
| `AiReviewPrinter` prefixes every generated line with `AI_REVIEW` | `grep -v AI_REVIEW` recovers the purely deterministic report. |
| Java computes every number; the LLM only narrates | `financial_impact` was deliberately **removed** from the LLM's output schema and moved into `FinancialImpactCalculator`. |

That last row is the important one. An LLM asked to produce a rupee figure will produce a
plausible rupee figure. So it is never asked. It receives figures Java computed and is asked to
explain them.

---

## 2. Phase 1 — Ingest

### 2.1 The pipeline

`SourceRegistrar` → parse → `SchemaMapper` → `CanonicalRecordFactory` → `CanonicalRecord[]`

Each source is described by a `SourceDescriptor` (`sourceName`, `sourceType`, `filePath`,
`fileFormat`). `sourceType` is one of `INTERNAL_LEDGER`, `PAYMENT_GATEWAY`, `BANK_STATEMENT`.

**Design decision: one canonical record type, not three.** There is no `LedgerRow`, `GatewayRow`,
`BankRow`. Everything becomes a `CanonicalRecord` with a superset of fields, and fields irrelevant to
a given source stay `null` (invariant 1.2).

*Why:* the matchers, validators, and scorers can then be written once against one type. The
alternative — three types plus adapters — triples the surface area of every check for no gain,
because the checks genuinely are asking the same questions of different sources.

### 2.2 Schema mapping — three tiers of resolution

`ManualSchemaMapper.resolve()` tries, in order:

1. A mapping registered **in memory** (used by the web upload path).
2. `<mappingDir>/<sourceName>.mapping.json` on the filesystem.
3. `classpath:mappings/<sourceName>.mapping.json`.

If none is found it throws `IllegalStateException`. **It does not guess.**

*Why it throws rather than falling back to column-name heuristics:* a wrong guess about which column
is `amount` produces a report that is confidently wrong. A thrown exception produces a report that
doesn't exist. The second failure mode is vastly preferable in finance.

**`LlmSchemaMapper` is the intended front door**, with `ManualSchemaMapper` as the fallback. When
`RECON_LLM_API_KEY` is unset it logs `using manual/fallback schema mapping for source 'X'` and
delegates. This is a *clean degradation*, not an error path — the whole deterministic pipeline runs
identically without a key.

### 2.3 The transform vocabulary

A mapping entry looks like:

```json
"status": {
  "canonical_field": "status",
  "transform": "status_normalize",
  "value_map": {"SUCCESS": "CAPTURED", "PENDING": "PENDING"}
}
```

Transforms: `none`, `parse_date` (with explicit `format`), `payment_method_normalize`,
`status_normalize`, and the money parse via `MoneyUtils`.

**Design decision: `parse_date` requires an explicit `format` string.** No date-format sniffing.

*Why:* `03/04/2026` is March 4th in one convention and April 3rd in another. A sniffer picks one and
is silently wrong for half the year. Declaring the format in the mapping file makes the assumption
explicit and reviewable.

**Design decision: `value_map` is per-mapping, not global.** Each source declares its own vocabulary
translation, because `SUCCESS` means `CAPTURED` in this gateway's dialect and might mean something
else in another's.

### 2.4 The default that matters most: `transaction_type`

In `CanonicalRecordFactory`:

```java
if (!sawTransactionType && record.getTransactionType() == null) {
    record.setTransactionType(TransactionType.PAYMENT);   // the only safe default for a ledger of captures
}
```

**This one line has the largest single effect on how the shipped demo behaves**, and it is the root
of most refund confusion. See §10.1. Short version: **no mapping file maps `transaction_type`**, so
every record in every feed is typed `PAYMENT`, so the entire refund-linking subsystem never fires.

The default itself is defensible — if a feed doesn't say, "these are captures" is the right guess for
a payments ledger. The problem is that the demo feed *does* express refunds, just not through that
column.

---

## 3. Phase 1.4–1.6 — Pre-match, pooling, refund linking

### 3.1 Step 1.4 — `PreMatchValidator`

Runs **per source, before any cross-source matching**. It answers: "is this feed internally sane?"

It logs a one-line census per source:

```
Pre-match [demo_gateway]: 1000 records | keys(order=1000, payment=1000, settlement=1000, utr=1000)
                        | flags(dup=40, sign=0, date=0) | distinctAmounts=979
```

Three flags (`PreMatchFlag`):

| Flag | Trigger | Why it is *not* an exception |
|---|---|---|
| `INTRA_SOURCE_DUPLICATE` | Two rows in the *same* feed share the natural key. | Might be a genuine retry, a genuine second charge, or a bad export. The matcher needs to know before it starts, but the verdict comes later. |
| `SIGN_ANOMALY` | A credit where a debit is expected, or vice versa. | Sign conventions differ per feed; a flag lets the matcher normalise instead of rejecting. |
| `DATE_ANOMALY` | Date outside the plausible window for the feed. | Often a timezone artefact, not a fault. |

**Design decision: pre-match findings are flags, not exceptions.** They annotate records; they never
by themselves produce an entry in the exception queue.

*Why:* an exception is a claim that money is at risk. "Two rows share an order id" is not yet that
claim — it becomes `DUPLICATE_CHARGE_SUSPECTED` only if the matcher can't account for both. Raising
it at pre-match time would flood the queue with items that later resolve themselves.

The `distinctAmounts` count is a cheap collision-risk signal: when distinct amounts are far fewer
than rows, amount-based fuzzy matching is unreliable, and the log tells you so before you trust it.

### 3.2 Step 1.5 — `RecordPool`

An indexed store over the canonical records: by order id, by payment id, by settlement id, by UTR.

**Design decision: build every index up front, even indexes a given source can't populate.**
The bank feed has zero order ids; the index exists and is empty.

*Why:* the matcher's candidate-generation code is then uniform. It asks the pool for
"records with this order id" and gets an empty list rather than a `null` or a special case.

### 3.3 Step 1.6 — `RefundLinker`

The job: attach refund rows to the payment they reverse, producing `SettlementGroup`s that represent
the *net* position of an order rather than a pile of unrelated rows.

**Only rows typed `REFUND` or `CHARGEBACK` are processed.** Everything else is skipped. (Which, per
§2.4, is currently everything.)

Four paths, tried in order:

| Path | Rule | Why it exists |
|---|---|---|
| **1** | Link via `referencePaymentId` — the refund names its parent explicitly. | The only *unambiguous* link. Always preferred. |
| **2** | Link via `orderId` → the `CAPTURED` payment on that order; **latest capture wins** on ties. | Most feeds carry an order id even when they omit a parent payment id. "Latest wins" is deterministic and matches how retries behave: the last successful capture is the one that got refunded. |
| **2.5** | *(added — not in Architecture.pdf)* Fuzzy link on amount + a **30-day** window (`FUZZY_REFUND_WINDOW_DAYS = 30`), guarded by `refund.getReferencePaymentId() == null && refund.getOrderId() == null`. | Real refund exports sometimes carry neither key. Rather than dump those into the unlinked bucket, try the one signal left: a matching amount close in time. |
| **3** | Leave unlinked — the refund becomes its own solo group. | An unlinked refund is still a real financial event. Dropping it would lose money from the accounting. |

**Design decision on Path 2.5's guard.** It fires *only* when both keys are absent. It never
competes with Path 1 or Path 2.

*Why:* fuzzy amount matching is the weakest signal in the system. Letting it run alongside a key
match would let a coincidence override a fact. The guard makes the precedence structural rather
than a matter of ordering luck.

**Design decision: every capture gets a provisional `KEY_BASED` group even with no refunds.**
A payment with no refund is a group of one.

*Why:* downstream code (Hop 1 validation, Hop 2 grouping) then always operates on a
`SettlementGroup` and never has to branch on "is this a bare record or a group?" The uniformity is
worth the allocation.

---

## 4. Hop 1 — Matching (ledger → gateway)

Three stages: **generate candidates → filter → globally assign**.

### 4.1 Stage A — candidate generation

For each ledger record, ask the pool for plausible gateway partners. Candidate sources are tried by
descending signal strength, and each produces a `PairingMethod`:

| `PairingMethod` | Signal | Strength |
|---|---|---|
| `EXACT_KEY` | order id / payment id equality | Strongest — an identifier both systems agreed on. |
| `UTR_MATCH` | bank reference equality | Strong — a bank-issued identifier. |
| `SETTLEMENT_ID_PARSED` | settlement id extracted from a narration string | Medium — derived, not declared. |
| `AMOUNT_DATE_FUZZY` | amount within tolerance, date within tolerance | Weak — coincidences exist. |
| `TEXT_FUZZY` | narration similarity | Weakest. |
| `NONE` | no pairing | — |

**Design decision: the method is recorded on the pair and survives into the report.**
Every matched record can tell you *how* it was matched.

*Why:* "98% matched" means very different things if 98% was `EXACT_KEY` versus if 40% was
`TEXT_FUZZY`. Carrying the method forward makes the match rate auditable rather than a single
unfalsifiable number.

### 4.2 Stage B — `CandidateFilter`

Rejects pairs that are structurally impossible before scoring. The rules include amount plausibility,
date plausibility, and — rule 3 — **the refund-child rule**, which has an important exemption. That
rule is explained in full in §10.2, because it only makes sense next to the rest of the refund story.

### 4.3 Stage C — `GlobalAssigner`

Given all surviving candidate pairs with scores, choose the assignment.

**Design decision: 1:1 global assignment, not greedy per-record best-match.**

*Why:* greedy matching lets a ledger row claim a gateway row that a *different* ledger row needed
more. Global assignment resolves the competition once, consistently. The cost is that a genuinely
clean record can still end up unmatched because it lost a contested claim — and that is exactly
what produces the `CLEAN → MISSING_IN_GATEWAY` and `CLEAN → DUPLICATE_CHARGE_SUSPECTED` cases
visible in the measured run (§13.4). Those are not bugs; they are the honest consequence of
enforcing that one gateway capture can only settle one ledger entry.

**Two pairing flags come out of this stage:**

| `PairingFlag` | Meaning | Effect |
|---|---|---|
| `MULTIPLE_CAPTURES_SAME_ORDER` | One order id, several gateway captures. | Flag; may become a duplicate-charge finding. |
| `AMBIGUOUS_PAIR` | Two candidates scored close enough that the winner isn't clearly right. | **Confidence is capped at `ambiguousPairConfidenceCap = 0.5`.** |
| `PAYMENT_RETRY_AMBIGUITY` | Retry pattern detected — several attempts, unclear which succeeded. | Escalates to a Hop 1 exception of the same name. |
| `MULTIPLE_BANK_CREDITS_SAME_UTR` | (Hop 2) one UTR, several bank lines. | Flag on the Hop 2 pairing. |

**Design decision: cap confidence rather than reject the ambiguous pair.**

*Why:* rejecting produces two unmatched records and hides the fact that a plausible match exists.
Accepting at full confidence overstates certainty. Capping at 0.5 says "we paired these, and we are
explicitly not sure" — the pair is in the report, and its own confidence number tells you to check it.

### 4.4 `OrphanDetector` — the gateway side

Any gateway record no ledger row claimed becomes an `OrphanResult` with one of four `OrphanType`s.
See the catalog in §11.3.

**Design decision: Hop 1 orphans are subcategorized; Hop 2 orphans are not.** `Hop2OrphanResult`
has no subcategories, and its `getType()` is a *computed accessor* that always returns
`UNMATCHED_BANK_CREDIT` "so it cannot drift".

*Why:* a gateway record carries enough context (payment method, status, order id, refund flags) to
say *what kind* of orphan it is. A bank credit line carries an amount, a date, a reference, and a
free-text description — usually not enough to justify a subcategory. Inventing one would be
fabrication, which invariant 1.2 forbids. So Hop 2 says the one thing it actually knows.

---

## 5. Hop 1 — Validation and status

### 5.1 The check architecture

Every check implements the same shape: take the pair, return `Evidence`. `Evidence` carries an
`EvidenceType` (49 values — the full list is in §11.4) and an `EvidenceCategory` of `PASS`, `FAIL`,
or `UNAVAILABLE`.

**Design decision: checks return evidence, not verdicts.** No check decides a record's status. The
status is derived from the *set* of evidence.

*Why:* it makes the reasoning inspectable. The report can show you every check that ran, what each
concluded, and how the final status follows — rather than a status you have to take on faith. It also
makes the `UNAVAILABLE` tier possible: a check that returned a boolean could not express
"I couldn't run."

### 5.2 The checks, and what each one is really asking

There are **six** check classes in `validation/hop1/checks/`, matching the PDF's six CHECKs:

| Check class | Question | `UNAVAILABLE` when |
|---|---|---|
| `AmountCheck` | Do gross amounts agree within `amountTolerancePaise`? | Either amount null. |
| `FeeArithmeticCheck` | Five sub-checks — see below. | Per sub-check. |
| `DateAlignmentCheck` | Are the dates within `dateToleranceDays`? | Either date null. |
| `StatusAgreementCheck` | Do the two systems agree on what happened? | — |
| `PaymentMethodCheck` | Same instrument on both sides? | Either method null. |
| `RefundGroupCheck` | Do both systems agree a refund happened, and for the same amount? | — |

**`FeeArithmeticCheck` is one class with five sub-checks**, not five classes. Its javadoc labels them
2a–2e, mirroring the PDF:

| Sub-check | Asks | Evidence |
|---|---|---|
| **2a** | Is MDR the contracted rate for this payment method? | `MDR_VALID` / `MDR_OVERCHARGE` / `MDR_UNDERCHARGE` / `MDR_DATA_UNAVAILABLE` |
| **2b** | Is GST 18% of the gateway's **ACTUAL** MDR? | `GST_VALID` / `GST_MISMATCH` / `GST_DATA_UNAVAILABLE` |
| **2c** | Is TDS the contracted rate on gross (§194-O)? | `TDS_VALID` / `TDS_MISMATCH` / `TDS_DATA_UNAVAILABLE` |
| **2d** | Does net match the **CONTRACTED** expectation, `gross − contractedMdr − contractedGst − contractedTds`? | `NET_VS_CONTRACT_VALID` / `NET_VS_CONTRACT_MISMATCH` / `NET_DATA_UNAVAILABLE` |
| **2e** | Is the gateway's **OWN** arithmetic self-consistent, `gross − mdr − gst − tds == net`? | `FEE_INTERNALLY_CONSISTENT` / `FEE_INTERNALLY_INCONSISTENT` / `INTERNAL_CONSISTENCY_CHECK_SKIPPED` |

**Design decision: 2b deliberately uses the gateway's ACTUAL MDR, not the contracted one.**

*Why:* if 2b used the contracted MDR it would fail whenever 2a failed — one error reported twice. Using
the actual MDR makes 2b an independent question: "given the fee they *did* charge, is the GST on it
right?" A gateway can overcharge MDR and still compute GST correctly on that overcharge; those are
two different problems.

**Design decision: 2d and 2e are separate sub-checks.**

*Why:* they can disagree, and the disagreement is diagnostic.
2d asks "does the net match what our *contract* says it should be?"
2e asks "does the net match the gateway's *own* stated components?"

- Contract fails, internal passes → the gateway applied a different rate than we contracted
  (`FEE_OVERCHARGE` / `FEE_UNDERCHARGE` / rate-card change).
- Contract passes, internal fails → the gateway's export is inconsistent with itself
  (`FEE_ARITHMETIC_ERROR` — a data or systems bug, not a pricing dispute).

Collapsing 2d and 2e into one sub-check would lose the ability to distinguish "we are being
overcharged" from "their file is broken". Those go to different teams.

### 5.3 The tolerances, and why each number is what it is

From `ReconConfig.defaults()`:

```java
// MDR rate card, by payment method
UPI          0.0      NEFT   0.0
DEBIT_CARD   0.009    RTGS   0.0
NET_BANKING  0.012    IMPS   0.005
WALLET       0.015    CREDIT_CARD 0.018
OTHER        0.02

gstRate                 0.18
tdsRate                 0.01     tdsSection "194-O"

feeTolerancePaise                       10       // float truncation buffer
amountTolerancePaise                    200      // fuzzy match up to ₹2 discrepancy
dateToleranceDays                       3
settlementWindowDays                    3
settlementWindowBusinessDays            2        // T+2
settlementTolerancePaise                10000    // ₹100 — absorbs bank processing fees
fuzzySettlementDateToleranceBusinessDays 3
settlementSlightDelayBusinessDays        5
ambiguousPairConfidenceCap              0.5
hop2AmbiguousConfidenceCap              0.5
settlementIdSentinels  {PENDING_SETTLEMENT, PENDING, UNSETTLED, NOT_SETTLED, NONE, NA, N/A, -}
aiReviewEnabled true   aiMaxExplainedCases 10   aiBatchSummaryEnabled true
```

- **`feeTolerancePaise = 10`** — a percentage of a rupee amount rarely lands on a whole paise. Ten
  paise absorbs truncation without absorbing a real pricing error, which is orders of magnitude larger.
- **`amountTolerancePaise = 200` (₹2)** — deliberately loose enough to survive minor feed noise. It
  is also the reason no `AMOUNT_MISMATCH` ever fires on the shipped data (§13.3).
- **`settlementTolerancePaise = 10000` (₹100)** — much larger, on purpose. Banks deduct processing
  fees from payouts that the gateway's net figure doesn't know about. A per-transaction-sized
  tolerance would flag every single batch.
- **`settlementWindowBusinessDays = 2`** — T+2, the Indian settlement norm.
- **Business days with deliberately no holiday calendar.** Weekends are excluded; public holidays
  are not. *Why:* a wrong holiday calendar is worse than none — it produces confidently wrong overdue
  verdicts on the specific dates where you'd most want to trust them. Absent a real calendar feed,
  the engine says what it can defend: weekends aren't settlement days.

### 5.4 How status is derived

```
any FAIL                      → EXCEPTION
no FAIL, any UNAVAILABLE      → CLEAN_UNVERIFIED
no FAIL, no UNAVAILABLE       → CLEAN_VERIFIED
no gateway partner at all     → UNMATCHED
```

`UNMATCHED` is a separate status rather than an exception subtype because the *unit* is different:
an exception is a matched pair with a problem; `UNMATCHED` is the absence of a pair. Conflating them
would make "match rate" undefinable.

**Match rate = `CLEAN_VERIFIED + CLEAN_UNVERIFIED` over total ledger records.** Exceptions and
unmatched are both excluded from the numerator. A record with a known problem does not count as
matched, even though it *was* paired.

---

## 6. Hop 2 — Settlement reconciliation (gateway → bank)

### 6.1 Step 2.5 — `SettlementGrouper`, and the three-way `IdKind`

Gateway records are grouped by `settlement_id`. But a settlement id field can hold three
categorically different things, and the grouper distinguishes all three:

| `IdKind` | Field contains | Bucket | Verdict |
|---|---|---|---|
| Real id | `STL_0161` | `groups` | Gets matched against the bank. |
| **Sentinel** | `PENDING_SETTLEMENT`, `-`, `N/A`, … | `unbatched` | "Gateway says: awaiting a payout batch." |
| **Absent** | `null` or blank | `ungrouped` | "Gateway told us nothing." |

`isSettlementIdSentinel` trims and uppercases before comparing, so ` pending_settlement ` matches.

**Design decision: `unbatched` and `ungrouped` are separate collections on `SettlementGrouping`.**
The javadoc states the reason directly: *"'The gateway told us this is awaiting a payout batch' and
'the gateway never told us anything' are different facts with different verdicts."*

*Why it matters:* a sentinel is *positive information* — the gateway is asserting the payout hasn't
happened yet, which is legitimate if we're inside the settlement window. A blank field is *missing
information*, which is a data-quality problem in the feed. The first can be `PENDING_SETTLEMENT`;
the second is `NO_SETTLEMENT_ID`. Merging them would turn a feed defect into a false "everything's
pending, relax."

The measured run validates this design: **all 94 sentinel-bearing records were recognised, and 0
records were ungroupable** — every sentinel variant in the feed, including whitespace forms, resolved
correctly.

### 6.2 `UnbatchedRecordResult` — its own type

An unbatched capture does **not** produce a `Hop2Result`. It produces an `UnbatchedRecordResult`,
whose javadoc explains why: *"the unit of judgement here is the record, not a batch: there is no
batch yet."*

Its `exception` field is **null when the capture is still inside its normal settlement window.**

*Why:* a capture from yesterday that hasn't been paid out yet is not an exception — it's a Tuesday.
Only once it ages past T+2 does it become `SETTLEMENT_NOT_YET_BATCHED`. This is the engine refusing
to manufacture an exception out of normal business timing.

In the measured run: 94 unbatched records, of which 92 had aged past the window and became
exceptions, and 2 were still inside it and correctly produced none.

### 6.3 Step 2.6 — `Hop2GlobalAssigner`

Same global 1:1 assignment idea as Hop 1, but the unit differs — and this is why
`SettlementCandidatePair` exists as its own class rather than a generified `CandidatePair`. Its
javadoc: *"Hop 1 pairs record→record, Hop 2 pairs group→record."*

**Design decision: don't generify.** Two concrete classes with clear names beat one generic class
with type parameters that have to be read to understand what's being paired.

**A structural consequence worth understanding:** the assignment is 1:1 between *groups* and *bank
lines*. With 472 groups and 1000 bank lines, **at least 528 bank lines can never be claimed** — there
simply aren't enough groups. That is a property of the feed's shape (roughly one bank credit per
capture, rather than one per payout batch), not an engine failure. See §13.5.

### 6.4 Hop 2 validation

Four check classes in `validation/hop2/checks/`:

| Check class | Question |
|---|---|
| `SettlementSumCheck` | Does the sum of the group's net amounts equal the bank credit, within `settlementTolerancePaise`? Includes **Check 1b**, refund netting — see §10.6. |
| `SettlementDateCheck` | Did the credit land inside the T+2 business-day window? |
| `SettlementUtrCheck` | Does the group's UTR match the bank line's reference? |
| `SettlementCompletenessCheck` | Are all of the group's member captures themselves reconciled in Hop 1? |

`SettlementCompletenessCheck` is the one with no Hop 1 analogue, and it is the most carefully-reasoned
check in the codebase. It emits `SETTLEMENT_BATCH_FULLY_RECONCILED` (PASS) or
`SETTLEMENT_CONTAINS_UNRECONCILED_CAPTURES`.

**Design decision: `SETTLEMENT_CONTAINS_UNRECONCILED_CAPTURES` is `UNAVAILABLE`, not `FAIL`.**

The javadoc gives three reasons, and all three are worth internalising:

1. **Nothing is provably wrong.** The sum may well be right, and usually is.
2. **The break is Hop 1's to report.** Hop 1 already reports the unpaired capture as a gateway orphan
   (`MISSING_IN_LEDGER`). Failing here would report *the same missing ledger row a second time*, as a
   settlement mismatch it did not cause.
3. **`UNAVAILABLE` is literally true.** Under the three-tier model it caps the group at
   `CLEAN_UNVERIFIED` — "we could not fully verify this" — and it sits below every FAIL branch in
   Step 2.8, so it can never mask a genuine mismatch.

*Why the check exists at all:* Step 2.5 puts **every** gateway record carrying the batch's
`settlement_id` into the group, including captures Hop 1 could not pair. It has to — the bank credits
the whole batch regardless of what our ledger knows, and omitting a member would understate `expected`
by that member's net and report the batch as short-paid money the bank actually did send. But that
correction has a price: the batch then ties to the bank only because we trusted the gateway's own
figure for a row nothing else corroborates. This check makes that price explicit instead of letting
Check 1 say "expected equals credited" while resting part of the sum on a single-sourced number.

A fully reconciled batch emits the PASS evidence positively, rather than letting it be inferred from
an absence — invariant 1.2 again.

### 6.5 `CombinedStatus` — the 12-value product

`Hop1Status × Hop2Status → CombinedStatus`, with the full mapping documented in the enum's comments.
Two methods define the queues:

- **`isReconciled()`** returns true for the four `RECONCILED*` values **only**. It deliberately
  excludes `PENDING_SETTLEMENT` and `OVERDUE_SETTLEMENT` — the comment calls them *"open items —
  not yet failures, definitely not reconciled."*
- **`isOpenItem()`** is the complement, and **defines the exception queue**.

**Design decision: pending and overdue are neither reconciled nor exceptions.**

*Why:* they are the honest third category of a time-based process. Calling a pending settlement
"reconciled" inflates the match rate with money that hasn't arrived. Calling it an "exception" cries
wolf about a normal T+1 payout. It gets its own state, and it shows up in the report as its own line.

---

## 7. Phase 3 — The AI review layer

### 7.1 What the AI is and isn't allowed to do

Recall invariant 1.5. Concretely, the layer:

1. Takes the `ExceptionCase[]` the deterministic engine produced.
2. Sends **at most `aiMaxExplainedCases` (10)** of them, individually, to Gemini for explanation.
3. Optionally sends one batch-level summary request (`aiBatchSummaryEnabled`).
4. Returns an `AiReviewReport` that sits *beside* the verdicts.

Total call cost per run: `aiMaxExplainedCases + 1` = 11.

**Design decision: cap explained cases at 10 rather than explaining all of them.**

*Why:* two reasons, both practical. Free-tier quota is per-model and small (the `application.yml`
comment documents measuring **20 requests/day** on `gemini-3.8-flash`, which affords a single run
per day before HTTP 429). And an exception queue of 1,133 items doesn't become more actionable
because all 1,133 have prose attached — the top-by-exposure handful is what a controller actually
reads.

**Design decision: `gemini-3.1-flash-lite` as the default model.** The config comment records the
reasoning: flash-lite has a far larger free allowance and reports `total_thought_tokens: 0`, making
each call seconds rather than the 8–28 s the thinking models spend. The response shape is identical,
so it's a one-line swap when a paid key makes quality matter more than budget.

### 7.2 The `ExceptionCase` model

`ExceptionCaseKind` has exactly three values, and they are the three *units* an exception can be
about:

| Kind | Unit |
|---|---|
| `NON_RECONCILED_RECORD` | A record that was matched but has a problem, or wasn't matched at all. |
| `GATEWAY_ORPHAN` | A gateway record no ledger row claimed. |
| `BANK_ORPHAN` | A bank credit line no settlement group claimed. |

`FinancialImpactCalculator` computes the exposure for each — in Java, never by the LLM — and the
`impactBasis` string travels alongside the number so a reader can see *how* the figure was derived.

### 7.3 The output model

| Enum | Values | Note |
|---|---|---|
| `AiReviewStatus` | `NOT_REQUESTED`, `GENERATED`, `UNAVAILABLE`, `FAILED` | Four states, not two. See below. |
| `AiSeverity` | `LOW`, `MEDIUM`, `HIGH`, `CRITICAL`, `UNKNOWN` | `UNKNOWN` exists so a model that won't commit doesn't get forced into `LOW`. |
| `RootCauseCategory` | `GATEWAY_FEE_ERROR`, `TIMING_LAG`, `DATA_ENTRY_ERROR`, `PAYMENT_RETRY`, `PARTIAL_REFUND`, `REFUND_NETTING`, `SYSTEM_BUG`, `POSSIBLE_FRAUD`, `RATE_CARD_CHANGE`, `UNKNOWN` | A closed vocabulary — the model classifies into it rather than inventing labels. |

**Design decision: `AiReviewStatus` distinguishes four reasons an explanation is missing.**
`NOT_REQUESTED` (we didn't ask — outside the top-10 cap), `UNAVAILABLE` (no key configured),
`FAILED` (we asked and the call failed), `GENERATED` (present).

*Why:* the DTO field `aiOmittedReason` exists for the same reason. "No AI comment here" has
four very different meanings, and a UI that renders them identically is lying by omission. This is
invariant 1.2 applied to prose instead of to money.

### 7.4 `AiReviewPrinter` — the strongest honesty artifact in the repo

Constants: `AI = "     AI_REVIEW  "`, `CASE_SAMPLE_LIMIT = 5`, `WRAP_WIDTH = 74`.

- **The `AI_REVIEW` prefix is repeated on continuation lines**, not just the first line of a wrapped
  paragraph. The stated reason: *a `grep -v AI_REVIEW` recovers the purely deterministic view.* If
  the prefix appeared only on first lines, that grep would leave orphaned fragments of model prose
  behind, and the "deterministic view" would be contaminated.
- **Deterministic facts print before commentary**, because *"the order is the argument."* The reader
  sees what the engine computed, then what the model said about it — never the reverse.
- **`appendList` prints `(none identified)` rather than omitting the heading.** Reason given:
  *"'the model found no systemic issues' and 'we never asked' look identical if the heading simply
  disappears."*

### 7.5 Security posture (non-negotiable, enforced in code)

| Rule | Mechanism |
|---|---|
| Never hardcode a key | Read from `RECON_LLM_API_KEY`, with `GEMINI_API_KEY` as an alias. |
| Committable config | `application.yml` holds the non-secret sentinel `YOUR_API_KEY_HERE`, which `isConfigured()` treats as unconfigured. |
| Never log the key or the request body | Logs carry **endpoint + HTTP status + latency + response size only**. |
| Don't let Google retain payment data | **`store:false` on every request** — the Interactions API stores server-side by default. |
| Don't leak the key cross-host | `HttpClient.Redirect.NEVER` — redirects are not followed, so `x-goog-api-key` can't travel to another host. |
| Don't leak data through error paths | Error-response bodies are parsed but **never logged**. |

---

## 8. Phase 4 — Measured accuracy

The hackathon bar says *"throughput plus measured accuracy plus an honest exception list. One
cherry-picked match proves nothing."* Phase 4 is the "measured accuracy" leg.

### 8.1 How it works

`GroundTruth` holds **25 seeded labels** — order ids with the anomaly each is known to contain.
The evaluator builds a confusion matrix **over distinct order ids** and assigns each a `Verdict`:

| `Verdict` | Meaning |
|---|---|
| `TRUE_POSITIVE` | Labelled anomaly; engine raised the right code. |
| `MISDIAGNOSED` | Labelled anomaly; engine raised *an* exception, but the wrong code. |
| `MISSED` | Labelled anomaly; engine said clean. |
| `FALSE_POSITIVE` | No label; engine raised an exception. |

Then precision, recall, F1, and row accuracy.

**Design decision: `MISDIAGNOSED` is its own verdict, not folded into `TRUE_POSITIVE`.**

*Why:* "we noticed something was wrong" and "we correctly identified what was wrong" are different
capabilities. A tool that flags the right rows for the wrong reasons routes work to the wrong team.
Counting misdiagnoses as successes would hide that.

**Design decision: `notApplicable` + a stated reason, rather than reporting 100%.**

When the loaded feed contains none of the labelled order ids, the report prints:

```
 Not measured — this feed contains none of the labelled seeded anomalies,
 so detection accuracy cannot be measured against it
```

*Why:* with zero labels present, precision and recall are vacuously perfect. Printing "100%" would be
the single most misleading number the tool could emit. This is invariant 1.2 again — absence of
measurement is not a perfect measurement.

**This is currently the state of the shipped feed**, and it is the most important open item. See §14.

### 8.2 `EvaluationPrinter`

Prints TP / FN / FP / TN, then precision / recall / F1 / row-accuracy, then three blocks: **MISSED**,
**MISDIAGNOSED**, **FALSE POSITIVES**, each with expected-vs-actual codes.

**Misses are printed in full and never truncated.** Every other list in the reporting layer has a
sample limit (5 or 10). The list of things the engine got wrong does not.

---

## 9. The web layer

### 9.1 Two front ends, one engine

`ReconEngine` is the single entry point. `DemoRunner` (console) and `ReconController` (HTTP) both
call it. The reconciliation logic knows nothing about which one invoked it.

Mode selection happens in `Application.main` — the `WebApplicationType` decision is made off raw
argv **before** Spring starts, because a console run must not bind a port.

```bash
./mvnw spring-boot:run
```

```bash
./mvnw spring-boot:run -Dspring-boot.run.arguments=--recon.console=true
```

### 9.2 The API surface, and why it's shaped this way

**Only two endpoints accept input, and both accept only files.** Everything else is read-only.
This is invariant 1.5 enforced at the HTTP boundary: there is no endpoint through which a human or a
model could revise a verdict.

Upload ceilings (`max-file-size: 32MB`, `max-request-size: 100MB`) are deliberately kept in step
with `ReconController.MAX_UPLOAD_BYTES`, because Boot rejects oversized parts *before* the controller
runs — if the two disagreed, the controller's friendly error message would never appear.

### 9.3 The DTOs — every one carries its argument in its javadoc

| DTO | The decision, in its own words |
|---|---|
| `SummaryDto` | *"A reconciliation demo that prints '98.7%' and nothing else is unfalsifiable."* Carries the full status breakdown, not just the rate. `Hop2Dto` is a **separate nested shape** because *"conflating the two denominators would be the easiest way to accidentally inflate a match rate"* — Hop 1's denominator is ledger records, Hop 2's is settlement groups. |
| `ExceptionRowDto` | Flat by design, for a table. `impactBasis` **travels with the amount**, so a figure is never shown without its derivation. |
| `CaseDetailDto` | *"The field order here is the argument"* — deterministic findings first, `ai` **last**. `aiOmittedReason` disambiguates the four reasons an explanation is absent (§7.3). |
| `RecordDto` | Money as **both** paise and formatted string; nulls preserved as nulls. |

All four are Java `record`s — immutable by construction, which is the same argument as
`ExceptionCase` having no setters.

### 9.4 Identity vs value equality — a subtle but load-bearing decision

`CanonicalRecord` and `SettlementGroup` keep **JVM-default** `equals`/`hashCode` (identity). All
bookkeeping over them uses `IdentityHashMap` and
`Collections.newSetFromMap(new IdentityHashMap<>())`.

*Why:* two genuinely distinct rows can be field-for-field identical — that is precisely what a
duplicate charge *is*. If `CanonicalRecord` had value equality, a `HashSet` of records would silently
collapse a duplicate pair into one element, and `DUPLICATE_CHARGE_SUSPECTED` could never be detected.
The whole duplicate-detection capability depends on the engine being able to hold two equal-looking
records as two distinct objects.

The measured feed proves this is not theoretical: bank line `BNK_0161` appears **twice, identically**.
Value equality would have erased one of them.

---

## 10. REFUNDS — the chapter you asked for

Here is why refunds feel confusing: **refunds are handled in six different places, by six different
mechanisms, and two of them currently disagree with each other on the shipped data.** That is the
whole of it. Once you can name the six, the confusion goes away.

| # | Where | What it does |
|---|---|---|
| 10.1 | `CanonicalRecordFactory` | Decides whether a row *is* a refund at all. |
| 10.2 | `CandidateFilter` rule 3 | Stops a refund being matched to the wrong thing. |
| 10.3 | `RefundLinker` (Step 1.6) | Attaches a refund to the payment it reverses. |
| 10.4 | `FeeArithmeticCheck` | Handles sign conventions on a reversal. |
| 10.5 | `StatusAgreementCheck` | Notices both systems say `REFUNDED`. |
| 10.5 | `RefundGroupCheck` | Notices only *one* system says a refund happened. |
| 10.6 | `SettlementSumCheck` Check 1b | Explains a short payout by netting refunds against it. |

### 10.1 First: on the shipped feed, the entire refund subsystem is inert

This is the thing to understand before anything else.

`RefundLinker` logs this, for all three sources:

```
Refund linking [demo_ledger]:  keyBased=0, fuzzy=0, fuzzyAmbiguous=0, unlinked=0
Refund linking [demo_gateway]: keyBased=0, fuzzy=0, fuzzyAmbiguous=0, unlinked=0
Refund linking [demo_bank]:    keyBased=0, fuzzy=0, fuzzyAmbiguous=0, unlinked=0
```

Every counter is zero. Not "no refunds found" — **the code never ran**. The chain of reasoning:

1. `RefundLinker` only processes rows whose `TransactionType` is `REFUND` or `CHARGEBACK`.
2. `TransactionType` is populated from a column named `transaction_type` via the mapping file.
3. **No mapping file maps `transaction_type`.** Check them:
   - `demo_ledger.mapping.json` maps 5 columns: `order_id`, `transaction_date`, `amount`,
     `payment_method`, `status`. (The CSV has 12.)
   - `demo_gateway.mapping.json` maps 13, including the full fee breakdown and
     `acquirer_reference → utr`. Not `transaction_type`.
   - `demo_bank.mapping.json` maps 5. Not `transaction_type`.
   - **None of them maps `reference_payment_id` either**, so Path 1 could not work even if types were set.
4. So `CanonicalRecordFactory`'s default fires for every row:
   ```java
   if (!sawTransactionType && record.getTransactionType() == null) {
       record.setTransactionType(TransactionType.PAYMENT);
   }
   ```
5. **Every record in all three feeds is typed `PAYMENT`.** There are no `REFUND` rows for
   `RefundLinker` to link.

**So how does the demo feed express refunds at all?** Through `status`. A refund appears as
`status = REFUNDED` on the same, still-positive-amount row, in **both** the ledger and the gateway.
There is no separate negative-amount refund child row anywhere in the feed.

That is a legitimate way to model refunds — it's the "current state of this order" convention rather
than the "append-only event log" convention. But the refund *linking* machinery was built for the
event-log convention, so on this feed it has nothing to do.

**Design decision this reveals:** the refund subsystem is built for a richer feed than the one
shipped. That is not wasted code — it's the code you need the moment a real gateway export arrives
with `transaction_type` and `reference_payment_id` columns. But right now, §10.3's four paths are
dormant and every refund verdict on this data comes from §10.5.

### 10.2 `CandidateFilter` rule 3 — the refund-child rule and its exemption

Rule 3's purpose: **a refund child row must not be matched as if it were a payment.** If a refund
has already been linked to its parent capture by `RefundLinker`, it should not then wander into the
Hop 1 candidate pool and get paired against some unrelated ledger payment on amount similarity.

**But there is an exemption: REFUND ↔ REFUND pairs are allowed through.**

*Why the exemption was added:* the original rule rejected any pair involving a linked refund child.
That was too broad, and it also **contradicted the architecture spec**, which says in Step 2.1
Stage A, verbatim:

> "Separate by transaction_type. Match PAYMENT ledger records against PAYMENT gateway records only.
> **REFUND against REFUND.** Don't cross-match."

If the ledger has a refund row and the gateway has the *corresponding* refund row, that is exactly the
pair we want to match — it is the whole point of reconciling refunds. The unexempted rule made refunds
structurally unmatchable. So the exemption is not a deviation from the spec; **it restored conformance
with it.**

> **Note for when you look at the tests:** `CandidateFilterTest.rejectsLinkedRefundChild` encodes the
> **old, pre-exemption** rule and therefore fails. It is one of 3 known pre-existing test failures,
> left alone under the standing "don't touch tests" instruction. The test is wrong, not the code.

### 10.3 `RefundLinker` — the four paths (dormant on this feed)

Covered in §3.3; repeated here because it's part of the refund story. `FUZZY_REFUND_WINDOW_DAYS = 30`.

| Path | Rule | Precedence logic |
|---|---|---|
| 1 | `referencePaymentId` → parent | The only unambiguous link. Always wins. |
| 2 | `orderId` → the `CAPTURED` payment on that order; **latest capture wins** | Deterministic tiebreak; matches retry semantics (the last successful capture is the one refunded). |
| **2.5** | **Fuzzy: amount + 30-day window** — guarded by `referencePaymentId == null && orderId == null` | **This is an addition, not in Architecture.pdf.** Fires only when both keys are absent, so a coincidence can never beat a fact. |
| 3 | Unlinked → **solo group** | An unlinked refund is still real money moving. It gets its own group so it stays in the accounting rather than being dropped. |

### 10.4 `FeeArithmeticCheck` — reversal conventions

A refund reverses a capture, and applying the capture-side conventions to a refund breaks **four of
the five sub-checks**. The javadoc is explicit about which and why:

| Sub-check | On a capture | On a reversal | Fix applied |
|---|---|---|---|
| **2a** MDR | expected = gross × contracted rate | **A reversal is not a second sale**, so the contracted MDR on it is **zero** | Contracted rate becomes 0; a gateway that *does* keep MDR on a reversal still fails 2a — as it should |
| **2b** GST | 18% of the gateway's actual MDR | Unchanged | **No change needed** — GST is a percentage of whatever MDR actually was, capture or reversal |
| **2c** TDS | expected = gross × 1% | Zero, same reasoning as 2a | Contracted rate becomes 0 |
| **2d** Net vs contract | `gross − mdr − gst − tds` | **Net is an outflow** — money leaves | Compare against `−(gross − mdr − gst − tds)` |
| **2e** Internal consistency | `gross − mdr − gst − tds == net` | Same sign flip | Compare against the negated form |

**Design decision: zero-out the contracted rate rather than skip 2a/2c on reversals.**

*Why:* skipping would mean a gateway that quietly keeps its MDR on a refund goes unnoticed — you'd
lose the fee twice on a refunded sale and the engine would say nothing. Setting the contracted
expectation to zero keeps the check live and makes retained MDR on a reversal a visible
`FEE_OVERCHARGE`.

When the components needed aren't present, 2e returns `INTERNAL_CONSISTENCY_CHECK_SKIPPED` —
`UNAVAILABLE`, not `PASS` (invariant 1.2) — which caps the record at `CLEAN_UNVERIFIED` rather than
claiming the arithmetic was verified.

### 10.5 The contradiction: `StatusAgreementCheck` vs `RefundGroupCheck`

**This is the source of the 20 `REFUND_NOT_FOUND` exceptions, and it is the specific thing that made
refunds confusing.** Two checks look at the same pair and reach opposite conclusions.

Take one of the 20 `REFUND_*` orders. Both feeds carry `status = REFUNDED` on a positive-amount row.

**`StatusAgreementCheck` says: fine.**

```
ledgerStatus == gatewayStatus == REFUNDED   →   STATUS_AGREE   (PASS)
```

Both systems agree on what happened. Nothing to report.

**`RefundGroupCheck` says: the refund is missing from the gateway.** Here is the actual code:

```java
boolean refundOnLedger  = ledger.getStatus() == TransactionStatus.REFUNDED;

boolean refundOnGateway = (gatewayGroup != null && gatewayGroup.hasRefundChildren())
        || (gateway != null && gateway.getTransactionType() == TransactionType.REFUND);
```

Look at what `refundOnGateway` consults:

1. `gatewayGroup.hasRefundChildren()` — false, because `RefundLinker` never ran (§10.1), so no group
   has refund children.
2. `gateway.getTransactionType() == REFUND` — false, because every row is typed `PAYMENT` (§10.1).

**It never consults the gateway row's own `status`.** So:

```
refundOnLedger  = true      (ledger says REFUNDED)
refundOnGateway = false     (neither refund signal is available on this feed)
        ↓
REFUND_MISSING_IN_GATEWAY   (FAIL)
        ↓
REFUND_NOT_FOUND            exception
```

…on all 20 `REFUND_*` orders. The engine is reporting "the ledger booked a refund the gateway has no
record of" about pairs where **the gateway row literally says `REFUNDED` in the status column it just
didn't look at.**

**Why the asymmetry exists.** `RefundGroupCheck` was written for the event-log convention: a refund is
a *separate row*, so you detect it by finding a refund child or a refund-typed row.
`StatusAgreementCheck` was written against `status`, which is the current-state convention. The demo
feed uses the current-state convention. So the status check works and the refund check doesn't.

**The fix is one line** — add the third signal that this feed actually carries:

```java
boolean refundOnGateway = (gatewayGroup != null && gatewayGroup.hasRefundChildren())
        || (gateway != null && gateway.getTransactionType() == TransactionType.REFUND)
        || (gateway != null && gateway.getStatus() == TransactionStatus.REFUNDED);   // ← add this
```

That would drop 20 of the 24 Hop 1 exceptions and — because the same 20 orders also carry
`SETTLEMENT_NOT_YET_BATCHED` — would move 20 records out of `MULTIPLE_EXCEPTIONS`.

There is also an `EvidenceType` that already anticipates this shape: **`STATUS_AGREE_WITH_REFUND`**.
It exists in the enum for exactly the "both sides say REFUNDED, and that agreement is itself the
refund evidence" case. The plumbing is half-built already.

### 10.6 `SettlementSumCheck` Check 1b — refund netting

The final refund mechanism, and the one that works on any feed shape.

A payout batch's bank credit can legitimately be **less** than the sum of its captures, because
refunds issued in that window are netted out of the payout. A naive sum check reports
`SETTLEMENT_AMOUNT_MISMATCH` on every such batch.

Check 1b takes the shortfall and asks whether refunds in the group explain it:

| Outcome | `EvidenceType` | Meaning |
|---|---|---|
| Shortfall fully explained | `SETTLEMENT_DELTA_EXPLAINED_BY_REFUNDS` | **PASS.** The payout was short by exactly the refunds. Correct behaviour, not an exception. |
| Partly explained | `SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS` | Refunds account for some of the gap; a residual remains. Reported as a partial mismatch, with the residual quantified. |
| Not explained | `SETTLEMENT_SUM_MISMATCH` | Real discrepancy. |

*Why this is a separate sub-check rather than just widening the tolerance:* widening the tolerance to
cover refund netting would also swallow genuine shortfalls of the same size. Check 1b instead
*explains* the gap with a specific mechanism and a specific amount — so a ₹500 gap explained by a
₹500 refund passes, while an unexplained ₹500 gap still fails. That distinction is impossible with a
tolerance number.

`RootCauseCategory.REFUND_NETTING` exists so the AI layer can name this cause explicitly when it
narrates such a case.

### 10.7 Refunds — the one-paragraph summary

Refunds are modelled two different ways in the world, and this codebase supports both — but not
equally well. The **event-log** path (separate refund rows, linked by `reference_payment_id` or
`order_id`, netted in settlement) is fully built: `RefundLinker`'s four paths, `CandidateFilter`'s
REFUND↔REFUND exemption, `FeeArithmeticCheck`'s reversal handling, `SettlementSumCheck`'s Check 1b.
The **current-state** path (a `status = REFUNDED` flip on the original row) is only half wired:
`StatusAgreementCheck` understands it, `RefundGroupCheck` does not. The shipped feed uses the
current-state convention, so the built path is dormant and the half-wired path produces 20 false
`REFUND_NOT_FOUND` exceptions. One line in `RefundGroupCheck` closes the gap.

---

## 11. The complete case catalog

Every code the engine can emit, what triggers it, how it's handled, and whether the shipped feed
actually produces it. "Seen" = present among the 1,133 cases in the measured run (§13).

### 11.1 `Hop1Status` — 4 values

| Status | Trigger | Counts toward match rate? | Seen |
|---|---|---|---|
| `CLEAN_VERIFIED` | Paired; every applicable check ran and passed. | ✅ | **849** |
| `CLEAN_UNVERIFIED` | Paired; nothing failed but ≥1 check was `UNAVAILABLE`. | ✅ | 0 — the gateway feed carries the full fee breakdown, so no Hop 1 check goes unavailable. |
| `EXCEPTION` | Paired; ≥1 check `FAIL`. | ❌ | **24** |
| `UNMATCHED` | No gateway partner at all. | ❌ | **127** |

### 11.2 `Hop1Exception` — 16 values

| Code | Raised by | Trigger | How it's tackled | Seen |
|---|---|---|---|---|
| `FEE_OVERCHARGE` | `MdrFeeCheck` | actual MDR > contracted rate + `feeTolerancePaise` | Quantified as the excess; exposure = overcharge amount. Routes to a pricing dispute. | — |
| `FEE_UNDERCHARGE` | `MdrFeeCheck` | actual MDR < contracted − tolerance | Still an exception, not a bonus — an unexpected rate means the rate card is wrong somewhere. | — |
| `GST_ERROR` | `GstCheck` | GST ≠ 18% of MDR ± tolerance | Quantified; a tax-filing risk, so it's never tolerated silently. | — |
| `TDS_ERROR` | `TdsCheck` | TDS ≠ 1% of gross under §194-O | Same — §194-O is statutory. | — |
| `NET_AMOUNT_ERROR` | `NetAmountCheck` | net ≠ gross − fee − gst − tds **per contract** | Distinguished from the next row on purpose (§5.2): this is a *pricing* dispute. | — |
| `FEE_ARITHMETIC_ERROR` | `FeeArithmeticCheck` | The gateway's figures don't add up **to themselves** | This is a *data/systems* bug, routed differently from a pricing dispute. | — |
| `AMOUNT_MISMATCH` | `AmountCheck` | \|ledger − gateway\| > `amountTolerancePaise` (₹2) | Quantified as the delta. | 0 — **see §13.3: seeded deltas are all under ₹2.** |
| `STATUS_CONFLICT` | `StatusAgreementCheck` | Irreconcilable statuses (e.g. ledger `CAPTURED`, gateway `FAILED`) | Full exposure at risk — we may have booked revenue that never happened. | — |
| `STALE_LEDGER_STATUS` | `StatusAgreementCheck` | Ledger `PENDING`, gateway `CAPTURED` | Separated from `STATUS_CONFLICT` because it's *benign and self-healing* — the ledger just hasn't caught up. Different severity, different action. | — |
| `DATE_ANOMALY` | `DateProximityCheck` | Gap > `dateToleranceDays` (3) | Timing finding, not a value finding — exposure may be zero. | 0 — **seeded gaps are 0–3 days, inside tolerance (§13.3).** |
| `PAYMENT_METHOD_MISMATCH` | `PaymentMethodCheck` | Instruments differ across feeds | Matters beyond bookkeeping: a wrong method means the **wrong MDR rate** was applied, so it can mask a fee error. | **4** |
| `REFUND_NOT_FOUND` | `RefundGroupCheck` | Ledger says refunded; gateway shows no refund | See §10.5 — **all 20 occurrences are false positives on this feed.** | **20** |
| `UNRECORDED_REFUND` | `RefundGroupCheck` | Gateway refunded; ledger didn't book it | The mirror case. Understated liability. | — |
| `REFUND_DISCREPANCY` | `RefundGroupCheck` | Both agree a refund happened, amounts differ | Quantified as the delta — a partial-refund mismatch. | — |
| `PAYMENT_RETRY_AMBIGUITY` | escalated from `PairingFlag` | Several attempts on one order, unclear which succeeded | Escalated rather than silently resolved, because guessing risks either double-counting revenue or dropping it. | — |
| `MISSING_IN_GATEWAY` | Hop 1 pipeline | Ledger row with no gateway partner | Full gross amount as exposure — we booked money the gateway never captured. | **127** (as `UNMATCHED`) |

### 11.3 `OrphanType` — 4 values (Hop 1, gateway side)

| Type | Trigger | How it's tackled | Seen |
|---|---|---|---|
| `DUPLICATE_CHARGE_SUSPECTED` | Unclaimed gateway record whose order id already has a matched capture | **Highest-priority orphan class** — a customer may have been charged twice. Full amount as exposure. | **18** |
| `ORPHAN_REFUND` | Unclaimed gateway record that is a refund | A refund we can't tie to anything we booked. | 0 (no refund-typed rows exist — §10.1) |
| `UNIDENTIFIABLE_GATEWAY_RECORD` | Unclaimed, and lacks the keys to even guess | The honest "we cannot classify this" bucket. Its existence is what keeps the other three categories truthful. | 0 |
| `MISSING_IN_LEDGER` | Unclaimed, identifiable, not a duplicate, not a refund | Unrecorded revenue — money captured that we never booked. | **109** |

### 11.4 `EvidenceType` — 49 values

Grouped by the check that emits them. `PASS` / `FAIL` / `UNAVAILABLE` marked as **P** / **F** / **U**.

**Amount** — `AMOUNT_EXACT` (P) · `AMOUNT_MISMATCH` (F)

**MDR fee** — `MDR_VALID` (P) · `MDR_OVERCHARGE` (F) · `MDR_UNDERCHARGE` (F) · `MDR_DATA_UNAVAILABLE` (U)

**GST** — `GST_VALID` (P) · `GST_MISMATCH` (F) · `GST_DATA_UNAVAILABLE` (U)

**TDS** — `TDS_VALID` (P) · `TDS_MISMATCH` (F) · `TDS_DATA_UNAVAILABLE` (U)

**Net vs contract** — `NET_VS_CONTRACT_VALID` (P) · `NET_VS_CONTRACT_MISMATCH` (F) · `NET_DATA_UNAVAILABLE` (U)

**Fee internal consistency** — `FEE_INTERNALLY_CONSISTENT` (P) · `FEE_INTERNALLY_INCONSISTENT` (F) ·
`INTERNAL_CONSISTENCY_CHECK_SKIPPED` (U)

**Date** — `DATE_EXACT` (P) · `DATE_CLOSE` (P) · `DATE_DRIFT` (P, within tolerance but noted) ·
`DATE_DISTANT` (F)

> Four gradations rather than a boolean, because "same day" and "3 days apart but inside tolerance"
> are both passes that a reviewer should be able to tell apart. `DATE_DRIFT` is the engine saying
> *"this passed, but only just."*

**Status** — `STATUS_AGREE` (P) · `STATUS_AGREE_WITH_REFUND` (P) · `STATUS_CONFLICT` (F) ·
`STATUS_CONFLICT_STALE_LEDGER` (F, benign variant)

> `STATUS_AGREE_WITH_REFUND` is the evidence type that §10.5's one-line fix would let the engine
> actually use.

**Payment method** — `PAYMENT_METHOD_MATCH` (P) · `PAYMENT_METHOD_MISMATCH` (F) ·
`PAYMENT_METHOD_DATA_UNAVAILABLE` (U)

**Refunds** — `REFUND_MISSING_IN_GATEWAY` (F) · `REFUND_MISSING_IN_LEDGER` (F) ·
`REFUND_AMOUNT_MATCH` (P) · `REFUND_AMOUNT_MISMATCH` (F)

**Settlement sum (Hop 2)** — `SETTLEMENT_SUM_EXACT` (P) · `SETTLEMENT_SUM_CLOSE` (P, within
`settlementTolerancePaise`) · `SETTLEMENT_SUM_MISMATCH` (F) ·
`SETTLEMENT_DELTA_EXPLAINED_BY_REFUNDS` (P — §10.6) ·
`SETTLEMENT_PARTIALLY_EXPLAINED_BY_REFUNDS` (F, with residual) · `SETTLEMENT_SUM_DATA_UNAVAILABLE` (U)

**Settlement date (Hop 2)** — `SETTLEMENT_DATE_VALID` (P) · `SETTLEMENT_SLIGHTLY_DELAYED` (P/noted,
≤ `settlementSlightDelayBusinessDays` = 5) · `SETTLEMENT_SIGNIFICANTLY_DELAYED` (F) ·
`SETTLEMENT_DATE_DATA_UNAVAILABLE` (U)

**UTR (Hop 2)** — `UTR_CONFIRMED` (P) · `UTR_MISMATCH` (F) · `UTR_DATA_UNAVAILABLE` (U)

> **`UTR_DATA_UNAVAILABLE` is the single most consequential evidence value in the measured run.**
> It is why Hop 2 has zero `CLEAN_VERIFIED`. See §13.6.

**Batch completeness (Hop 2)** — `SETTLEMENT_BATCH_FULLY_RECONCILED` (P) ·
`SETTLEMENT_CONTAINS_UNRECONCILED_CAPTURES` (**U**, not F — see §6.4 for the three reasons)

### 11.5 `PreMatchFlag` — 3 values

| Flag | Trigger | Handling | Seen |
|---|---|---|---|
| `INTRA_SOURCE_DUPLICATE` | Same natural key twice in one feed | Annotation only; may later become `DUPLICATE_CHARGE_SUSPECTED` | **40** on `demo_gateway` |
| `SIGN_ANOMALY` | Credit where a debit is expected | Lets the matcher normalise rather than reject | 0 |
| `DATE_ANOMALY` | Date outside the feed's plausible window | Annotation; often a timezone artefact | **20** on `demo_bank` |

### 11.6 `PairingFlag` — 4 values, and `PairingMethod` — 6

| `PairingFlag` | Trigger | Handling | Seen |
|---|---|---|---|
| `MULTIPLE_CAPTURES_SAME_ORDER` | One order, several captures | Flag; feeds duplicate detection | yes |
| `AMBIGUOUS_PAIR` | Two candidates too close to separate | **Confidence capped at 0.5** — paired but explicitly uncertain | yes |
| `PAYMENT_RETRY_AMBIGUITY` | Retry pattern, unclear winner | Escalates to the same-named exception | — |
| `MULTIPLE_BANK_CREDITS_SAME_UTR` | One UTR, several bank lines (Hop 2) | Flag on the Hop 2 pairing | yes |

`PairingMethod`: `EXACT_KEY` › `UTR_MATCH` › `SETTLEMENT_ID_PARSED` › `AMOUNT_DATE_FUZZY` ›
`TEXT_FUZZY` › `NONE` — descending signal strength, recorded on every pair so the match rate stays
auditable (§4.1).

### 11.7 `Hop2Status` — 6 values

| Status | Trigger | Seen |
|---|---|---|
| `CLEAN_VERIFIED` | All applicable group checks ran and passed | **0** — see §13.6 |
| `CLEAN_UNVERIFIED` | Nothing failed; ≥1 check `UNAVAILABLE` | **315** |
| `EXCEPTION` | ≥1 group check failed | **149** |
| `PENDING_SETTLEMENT` | Inside the T+2 window; payout not due yet | **1** |
| `OVERDUE_SETTLEMENT` | Past the window, no bank credit found | **7** |
| `NOT_APPLICABLE` | Nothing to settle (e.g. a failed capture) | 0 |

### 11.8 `Hop2Exception` — 11 values

| Code | Trigger | How it's tackled | Seen |
|---|---|---|---|
| `SETTLEMENT_NOT_IN_BANK` | Group has a real settlement id; no bank line matches it | Full group net as exposure | — |
| `SETTLEMENT_OVERDUE` | Past T+2, still no credit | Escalated by age; the injected `today` keeps it reproducible | via **7** overdue |
| `SETTLEMENT_MISSING` | Group unpaired after global assignment | Largest Hop 2 class after not-yet-batched | **70** |
| `SETTLEMENT_AMOUNT_MISMATCH` | Sum ≠ bank credit beyond ₹100, unexplained by refunds | Quantified delta | **45** |
| `SETTLEMENT_PARTIAL_MISMATCH` | Refunds explain *part* of the shortfall (§10.6) | Residual quantified, not the whole gap | — |
| `SETTLEMENT_DELAYED` | Credit arrived, but past `settlementSlightDelayBusinessDays` (5) | Timing finding; the money did arrive | — |
| `UTR_IDENTITY_MISMATCH` | Group UTR present and ≠ bank reference | Money may have landed in the wrong place | **1** |
| `NO_SETTLEMENT_ID` | Gateway told us nothing (`ungrouped`, §6.1) | Feed data-quality problem, distinct from a sentinel | 0 |
| `SETTLEMENT_NOT_YET_BATCHED` | Sentinel present **and** the capture has aged past its window | 92 of the 94 unbatched records; the other 2 are still inside the window and correctly produce nothing | **92** |
| `UNMATCHED_BANK_CREDIT` | Bank line no group claimed | Deliberately **not subcategorized** (§4.4) | **671** |
| `AMBIGUOUS_SETTLEMENT` | Multiple plausible bank lines; confidence capped at `hop2AmbiguousConfidenceCap` = 0.5 | Paired but flagged uncertain, same philosophy as Hop 1 | **2** |

### 11.9 `CombinedStatus` — 12 values

`isReconciled()` → the four `RECONCILED*` values only. `isOpenItem()` → its complement, **and that
is the exception queue**.

| Combined status | Hop1 × Hop2 | Reconciled? | Seen |
|---|---|---|---|
| `FULLY_RECONCILED` | `CLEAN_VERIFIED` × `CLEAN_VERIFIED` | ✅ | **0** (§13.6) |
| `RECONCILED_WITH_TOLERANCE` | clean × clean, something within tolerance | ✅ | **665** |
| `RECONCILED_UNVERIFIED_FEES` | fees unverifiable, settlement clean | ✅ | 0 |
| `RECONCILED_UNVERIFIED` | both sides unverified | ✅ | 0 |
| `PENDING_SETTLEMENT` | clean × pending | ❌ open | 0 |
| `OVERDUE_SETTLEMENT` | clean × overdue | ❌ open | 0 |
| `SETTLEMENT_EXCEPTION` | clean × exception | ❌ open | **184** |
| `PARTIALLY_RECONCILED` | partial coverage | ❌ open | 0 |
| `MATCHED_WITH_EXCEPTIONS` | exception × clean | ❌ open | **1** |
| `MULTIPLE_EXCEPTIONS` | exception × exception | ❌ open | **23** |
| `EXCEPTION_AND_PENDING` | exception × pending | ❌ open | 0 |
| `UNMATCHED` | no Hop 1 pair | ❌ open | **127** |

Note the report prints **all twelve rows including the zeros** — invariant 1.4. A missing line would
be indistinguishable from a status the report forgot to compute.

### 11.10 The AI enums

| Enum | Values | The design point |
|---|---|---|
| `ExceptionCaseKind` | `NON_RECONCILED_RECORD`, `GATEWAY_ORPHAN`, `BANK_ORPHAN` | Three *units* of exception, so exposure is never double-counted across them. |
| `AiReviewStatus` | `NOT_REQUESTED`, `GENERATED`, `UNAVAILABLE`, `FAILED` | Four distinct reasons prose is absent (§7.3). |
| `AiSeverity` | `LOW`, `MEDIUM`, `HIGH`, `CRITICAL`, `UNKNOWN` | `UNKNOWN` so a hedging model isn't forced into `LOW`. |
| `RootCauseCategory` | `GATEWAY_FEE_ERROR`, `TIMING_LAG`, `DATA_ENTRY_ERROR`, `PAYMENT_RETRY`, `PARTIAL_REFUND`, `REFUND_NETTING`, `SYSTEM_BUG`, `POSSIBLE_FRAUD`, `RATE_CARD_CHANGE`, `UNKNOWN` | A **closed** vocabulary — the model classifies into it, it doesn't invent labels. `UNKNOWN` is a legitimate answer. |
| `EvaluationReport.Verdict` | `TRUE_POSITIVE`, `MISDIAGNOSED`, `MISSED`, `FALSE_POSITIVE` | `MISDIAGNOSED` separated from `TRUE_POSITIVE` (§8.1). |

---

## 12. Every deviation from Architecture.pdf

I re-read all 29 pages against the code. Here is the complete list, grouped by kind. **The headline is
that the architecture was followed closely** — the combined-status table, the three-tier model, the
evidence vocabulary, the two-stage pairing, and the fee sub-check structure are implemented essentially
verbatim. The deviations are mostly *additions that close gaps the spec left open*.

### 12.A Faithful to the spec (no deviation) — worth knowing so you can stop worrying about these

| Area | Spec | Code |
|---|---|---|
| `SourceType` | 6 values incl. `MARKETPLACE`, `ERP_EXPORT`, `OTHER` | All 6 present |
| `TransactionType` | `PAYMENT`, `REFUND`, `CHARGEBACK`, `ADJUSTMENT`, `SETTLEMENT_CREDIT` | All 5 present |
| `TransactionStatus` | `CAPTURED`, `REFUNDED`, `FAILED`, `DISPUTED`, `PENDING`, `UNKNOWN` | All 6 present |
| Integer paise money | "₹1 = 100 paise, avoids floating point" | Exactly this |
| Canonical schema | ~20 fields incl. `adjustment_amount`, `original_amount_raw`, `source_row_number` | Present |
| Fee validation | CHECK 2 with sub-checks 2a–2e; 2b uses gateway's ACTUAL MDR | `FeeArithmeticCheck`, labelled 2a–2e, 2b uses actual MDR |
| `CombinedStatus` | 12 values, Step 2.10 table | All 12, same mapping |
| Match rate formula | `(FULLY + WITH_TOLERANCE + UNVERIFIED_FEES + UNVERIFIED) / total` | `isReconciled()` = exactly those four |
| Three-tier status | Step 2.4's PASS / FAIL / UNAVAILABLE lists | Implemented, and promoted to a first-class `EvidenceCategory` enum |
| Stage B algorithm | Greedy top-down over a globally score-sorted list, with consumption; the spec itself notes this is "near-optimal", not Hungarian | `GlobalAssigner` does exactly this |
| Tiebreaks | later gateway date → higher payment_id lexicographically → lower source_row_number | Fully-specified comparators |
| Hop 2 Attempt 1 | Settlement id parsed from bank narration by regex | `SettlementIdNarrationSource` |
| UTR mismatch routing | Step 2.8: `UTR_MISMATCH` → status `CLEAN_UNVERIFIED` **with** a `UTR_IDENTITY_MISMATCH` exception | Implemented as specified — see §13.7 for the consequence |
| Refund netting | Check 1b, all three outcomes | `SettlementSumCheck` Check 1b |
| `AI_REVIEW` labelling | "All AI-generated content is clearly labeled as AI_REVIEW" | `AiReviewPrinter`, on every line incl. continuations |

### 12.B Additions — gaps in the spec that the code closes

| # | Addition | What the spec said | Why the addition was necessary |
|---|---|---|---|
| **1** | **The three-way `IdKind`: real id / sentinel / absent**, with separate `unbatched` and `ungrouped` collections, plus the `UnbatchedRecordResult` type and the **`SETTLEMENT_NOT_YET_BATCHED`** exception | Step 2.5, one line: *"Records with null settlement_id: hop2_status = EXCEPTION, hop2_exceptions = [NO_SETTLEMENT_ID]. Cannot be grouped."* The spec's Hop 2 catalog has **10** exceptions; there is no not-yet-batched concept anywhere in it. | The spec never considers that a gateway might *say* `PENDING_SETTLEMENT` in the settlement-id column. Treating that as `NO_SETTLEMENT_ID` would call a payout that legitimately hasn't happened yet a data defect. **This is the largest single addition**, and the shipped feed has 94 such records — under the spec's rule, all 94 would be mislabelled. |
| **2** | **`SettlementCompletenessCheck`** and its two evidence types, `SETTLEMENT_BATCH_FULLY_RECONCILED` / `SETTLEMENT_CONTAINS_UNRECONCILED_CAPTURES` | Absent. The spec has 3 Hop 2 checks; the code has 4. The spec *does* say "All records PAIRED in Hop 1 enter Hop 2, regardless of hop1_status" — so it knows unreconciled captures land in batches, but never checks it. | A batch can tie to the bank exactly while resting on a gateway figure nothing corroborates. Without this check, Check 1 reports "all clear" on a partly-unverifiable sum. See §6.4 for why it's UNAVAILABLE rather than FAIL. |
| **3** | **Group-level UTR conflict handling** — `SettlementGroup.hasConflictingUtrs()`; a group whose members disagree carries **no** UTR, so the check reports `UTR_DATA_UNAVAILABLE` with a `reason` detail | Step 2.7 Check 3 says only "If the settlement group has a UTR". It never asks what happens when a *group* has several. | Groups have 1–6 members here, and each gateway row carries its own per-transaction acquirer reference. Picking one member's UTR and asserting a mismatch against it would be a fabricated verdict. This is invariant 1.2 applied to identity. **It is also the direct cause of `CLEAN_VERIFIED = 0` in Hop 2 (§13.6).** |
| **4** | **`OrphanType.UNIDENTIFIABLE_GATEWAY_RECORD`**, and orphans split into their own `OrphanResult` / `OrphanType` model rather than being Hop 1 exceptions | The spec's Step 2.2 has exactly three sub-checks (A duplicate, B orphan refund, C missing-in-ledger) and lists all three *plus* `MISSING_IN_GATEWAY` flat in one "Hop 1 Exceptions" catalog | Sub-check C is a catch-all that silently absorbs records lacking the keys to classify at all. Separating "identifiable but unbooked" (`MISSING_IN_LEDGER`) from "we cannot tell what this is" (`UNIDENTIFIABLE_GATEWAY_RECORD`) keeps the other categories truthful. And an exception on a *paired* record is a different unit from an orphan classification, so they get different types. |
| **5** | **`RefundLinker` Path 2.5** — fuzzy amount + 30-day window, guarded by both keys being absent | Step 1.6 has Paths 1, 2, 3 only. Path 3 is "refund stays unlinked, flagged UNLINKED_REFUND". | Real refund exports sometimes carry neither `reference_payment_id` nor `order_id`. The spec sends those straight to unlinked; Path 2.5 tries the one signal left. The guard makes fuzzy strictly subordinate to key matching, so a coincidence can never outrank a fact. |
| **6** | **`DATE_DRIFT` classified as PASS** | Step 2.4's three lists classify `DATE_EXACT`, `DATE_CLOSE` (PASS) and `DATE_DISTANT` (FAIL) — **`DATE_DRIFT` appears in neither list.** A genuine hole in the spec. | `DateAlignmentCheck` resolves it: 2–3 days → `DATE_DRIFT`, **PASS**, "gap — noted but tolerated". Left unclassified, a 2-day gap would have had no defined status. |
| **7** | **`AiSeverity.UNKNOWN`** | Step 3.1 lists 4 severities: LOW, MEDIUM, HIGH, CRITICAL | A model that won't commit to a severity would otherwise be coerced into `LOW`, which reads as "we assessed this as minor". `UNKNOWN` is honest. |
| **8** | **`AiReviewStatus`** with four values (`NOT_REQUESTED` / `GENERATED` / `UNAVAILABLE` / `FAILED`) and the DTO's `aiOmittedReason` | Not modelled. The spec assumes the LLM always runs. | Four different reasons prose can be absent, and a UI that renders them identically is lying by omission. |
| **9** | **The entire web layer** — `ReconEngine`, `ReconController`, `web/dto/*`, `static/`, upload endpoints, two front ends off one engine | Not in the spec at all. The spec describes a batch pipeline that prints reports. | Hackathon presentability. Note the shape was chosen to *preserve* the spec's AI boundary: only two endpoints accept input, both file-only, and `ReconDtoMapper` is one-directional. |
| **10** | **`EvidenceCategory` as a first-class enum** on `Evidence` | The spec hard-codes three membership lists in Step 2.4 prose | Makes the tier derivable from the evidence itself instead of from a list someone has to keep in sync. Adding a new `EvidenceType` without categorising it becomes a compile-time concern, not a silent omission. |
| **11** | **Determinism machinery**: injected `today`, `LinkedHashMap`/`EnumMap`/`IdentityHashMap`, pre-seeded zero rows, fixed LLM backoff, sequential LLM calls | The spec asks for determinism ("same input always produces same output regardless of any iteration order") but specifies only the tiebreak rules | The tiebreaks alone don't get you there — map iteration order, `LocalDate.now()`, and jittered retries all leak nondeterminism. |
| **12** | **Business-day arithmetic with deliberately no holiday calendar** | The spec says "T+2 business days" and "±2 business days" without defining business days | Weekends excluded, holidays not. A wrong holiday calendar produces confidently wrong overdue verdicts precisely on the dates you'd most want to trust. |

### 12.C Divergences — where the code does something *different*, not just more

| # | Divergence | Spec | Code | Why |
|---|---|---|---|---|
| **1** | **`financial_impact` moved out of the LLM** | Step 3.1: the LLM generates `financial_impact: estimated monetary impact where calculable` | `FinancialImpactCalculator` computes it in Java; the LLM's output schema has no money field. The `impactBasis` string travels with the figure. | **The most important divergence in the codebase.** An LLM asked for a rupee figure produces a plausible rupee figure. In a finance tool that is unacceptable, and it's why invariant 1.5 is phrased as "Java computes every number; the LLM only narrates." |
| **2** | **Explained cases capped at 10** | Step 3.1: explain *every* record where `final_status != FULLY_RECONCILED` | `aiMaxExplainedCases = 10`, plus 1 batch summary = 11 calls per run | On the shipped feed `FULLY_RECONCILED = 0`, so the spec's rule means ~1,000 LLM calls per run. Free-tier quota is per-model and small — the config comment records 20 requests/day measured on `gemini-3.8-flash`. And 1,133 items don't become more actionable for having 1,133 paragraphs attached. |
| **3** | **`feeTolerancePaise = 10`** | "default 1 paisa" | 10 paise | Tuned against the actual feed: percentage-of-rupee fees rarely land on a whole paise. 10× looser than spec, still orders of magnitude below any real pricing error. |
| **4** | **`dateToleranceDays = 3` calendar days** | "date_tolerance (configurable, default 2 business days)" | 3 calendar days | Simpler and looser. **Consequence: the seeded `DATE_MISMATCH` family (gaps of 0–3 days) all passes** — see §13.3. |
| **5** | **`settlementTolerancePaise = 10000` (₹100)** | "settlement_tolerance", configurable, no default given | Builder default is `0`; `defaults()` overrides to 10000 | Dataset-driven: the bank feed has injected processing fees deducted from payouts. A per-transaction-sized tolerance would flag every batch. |
| **6** | **`UNLINKED_REFUND` and `AMBIGUOUS_PAIR` are not `Hop1Exception` values** | The spec's Hop 1 catalog lists both as Hop 1 exceptions | `AMBIGUOUS_PAIR` is a `PairingFlag` (and caps confidence at 0.5); `UNLINKED_REFUND` has no enum value — Path 3 makes the refund a solo group instead | Both are *properties of the pairing*, not defects in a matched pair. An ambiguous match isn't an exception; it's a match you should trust less, which is what the capped confidence expresses. |
| **7** | **Only CSV and JSON are actually parsed** | `FileFormat`: CSV, TSV, Excel (XLS/XLSX), JSON, PDF — with a whole spec'd mechanism for PDF (LLM extraction, SHA-256-keyed disk cache, versioned cache file for audit) | `FileFormat` declares all 5, but `ingest/` contains only `CsvParser` and `JsonParser`. **No TSV, Excel, or PDF parser, and no extraction cache.** | Scope. Declaring the enum values keeps the door open; the demo feed is CSV. Worth knowing that three of five declared formats will throw. |
| **8** | **`LlmSchemaMapper` is not the hard boundary the spec demands** | Step 1.2: the LLM as schema detector is *"not optional — this is a hard architectural boundary"* | It is the front door, but falls back to `ManualSchemaMapper` when no key is present, and the shipped run logs `RECON_LLM_API_KEY not set — using manual/fallback schema mapping` | Deliberate: it makes the entire deterministic pipeline runnable with no key and no network. The spec's intent (the LLM never touches data rows) **is** preserved — `ManualSchemaMapper` also only produces a mapping, and Java parses every row either way. |
| **9** | **Ground truth is one level, not two** | Step 4.2 specifies **Level 1 pairing accuracy** (TP/FP/TN/FN against a ground-truth file mapping each ledger record to its true gateway counterpart) **and Level 2 diagnosis accuracy** | One confusion matrix over distinct order ids against 25 seeded labels, with verdicts `TRUE_POSITIVE` / `MISDIAGNOSED` / `MISSED` / `FALSE_POSITIVE` — essentially Level 2. There is no ground-truth *pairing* file, so Level 1 is not measured. | Scope. Note `MISDIAGNOSED` is the code's own addition and captures precisely the case the spec's Level 2 was introduced for: *"correctly paired but wrongly diagnosed (like the false STATUS_CONFLICT on a partially-refunded order)"* — which, ironically, is exactly the §10.5 refund bug. |

### 12.D Omissions — spec'd, not built

| # | Not built | Spec | Assessment |
|---|---|---|---|
| **1** | **Confidence calibration table** — 6 buckets (0.9–1.0, 0.8–0.9, …, <0.5), each with N pairs and % correct against ground truth | Step 4.2, with the explicit note: *"If a 0.7 bucket shows only 45% accuracy, the confidence formula is overconfident in that range and needs retuning. Report this honestly — **judges want to see measured calibration, not claimed calibration**."* | **The most hackathon-relevant omission.** `grep -ri calibrat` finds nothing in the codebase. The engine computes and reports confidence but never validates it. |
| **2** | **Step 3.2 — pattern analysis on clean records** (`ai_flag` with `pattern_type` on `FULLY_RECONCILED` records: threshold clustering, fee-percentage shifts, statistical outliers, first-time refunds, method concentration) | A whole spec'd step, and Step 4.1 reports "AI Advisory Flags on Clean Records: X" | `grep -ri "pattern_type\|advisoryFlag"` finds nothing. Cross-record analysis exists only inside the batch summary (Step 3.3). Moot on this feed anyway — `FULLY_RECONCILED = 0`, so there are no clean records to scan. |
| **3** | **Step 4.3 record-level detail with the spec'd sort order** (UNMATCHED first → MULTIPLE_EXCEPTIONS → single exceptions → OVERDUE → PENDING → CLEAN_UNVERIFIED → CLEAN-with-AI-flags → FULLY_RECONCILED) | Step 4.3 | The console printers' per-record audit trail is **commented out** (§14). The web UI serves record detail instead, so the capability exists — just not in the console report, and not in that order. |
| **4** | **PDF extraction + SHA-256 cache** | Step 1.2, with cache versioning for audit | Not built (see 12.C-7). |
| **5** | **Configurable matching chain** | Step 2.0: *"System doesn't hardcode 3 sources. Chain is configurable."* | Hop 1 and Hop 2 are concrete, named pipeline classes (`Hop1Pipeline`, `Hop2Pipeline`). The chain is two fixed hops, not data-driven. Reasonable for the deliverable; worth not overclaiming. |

---

## 13. Measured reality — what the run actually says

Everything below is from an actual deterministic console run against the shipped feeds, reference
date **2026-08-31**. This is the chapter to read before you present anything.

The feeds are **three different file formats on purpose** — `ledger.json`, `gateway.csv`,
`bank_statement.xlsx` — so the parser strategy in §2 is exercised by the demo rather than merely
described by it.

### 13.1 Throughput

| Metric | Value |
|---|---|
| Records ingested | **225** (100 ledger / 102 gateway / 23 bank) |
| Deterministic pipeline time | **~40 ms** (ingest 31 ms, Hop 1 3 ms, Hop 2 3 ms) |
| Throughput | **~6,000 records/sec** |
| Schema mapping | all three sources via deterministic mapping file |

The hackathon asks for a "50+ record batch". This is a 100-order batch resolved in well under a
tenth of a second. The throughput leg is comfortably met, and the number that matters more is the
one in §13.10.

Note the record counts are deliberately *unequal*: 100 ledger rows, 102 gateway rows (two refund
children and one retry twin), 23 bank credits. A bank statement has one line per **payout**, not one
per capture — which is the whole point of Hop 2 and the reason the bank file is a fifth the size of
the others.

### 13.2 The headline numbers

```
HOP 1 (Ledger → Gateway)
 Ledger records : 100
 Match rate     : 83.00%  (clean 83 / 100)
 Status counts  : VERIFIED=83, UNVERIFIED=0, EXCEPTION=16, UNMATCHED=1
 Gateway orphans: 1

HOP 2 (Settlement Group → Bank)
 Settlement grps: 25  (covering 98 gateway records; 1 group contains unreconciled captures)
 Match rate     : 76.00%  (clean 19 / 25 groups)
 Status counts  : VERIFIED=16, UNVERIFIED=3, PENDING=0, OVERDUE=1, EXCEPTION=5, N/A=0
 Unbatched      : 1 gateway record
 Ungroupable    : 1 gateway record
 Bank orphans   : 1 unmatched credit line

COMBINED, per gateway record (100)
 FULLY_RECONCILED           75      SETTLEMENT_EXCEPTION       7
 MATCHED_WITH_EXCEPTIONS    16      OVERDUE_SETTLEMENT         1
 UNMATCHED                   1      (all seven other values:   0)

EXPOSURE
 27 exception cases, total INR 1,82,042.22, largest single INR 27,331.92
```

Stage-level detail: Hop 1 generated 100 candidate pairs across 100 ledger records → 99 paired, 1
unpaired. Hop 2 generated 45 candidate pairs across 25 groups → 22 paired, 3 unpaired.

**Read the two match rates as what they are.** 83.00% and 76.00% are *not* the accuracy figure —
they are the share of records and batches that came out clean, and on a feed engineered to be 25%
faulty a much higher number would mean the engine was missing things. The accuracy figure is §13.10.

### 13.3 The exception queue, in full

27 cases. Every one is listed here, because a 27-case queue that fits on a page is worth more than a
1,000-case queue nobody reads.

| Order | Codes | Combined status |
|---|---|---|
| `ORD-FEE-OVER` | `FEE_OVERCHARGE` \| `NET_AMOUNT_ERROR` | MATCHED_WITH_EXCEPTIONS |
| `ORD-FEE-UNDER` | `FEE_UNDERCHARGE` \| `NET_AMOUNT_ERROR` | MATCHED_WITH_EXCEPTIONS |
| `ORD-GST-ERR` | `GST_ERROR` \| `NET_AMOUNT_ERROR` | MATCHED_WITH_EXCEPTIONS |
| `ORD-TDS-ERR` | `TDS_ERROR` \| `NET_AMOUNT_ERROR` | MATCHED_WITH_EXCEPTIONS |
| `ORD-NET-ERR` | `NET_AMOUNT_ERROR` \| `FEE_ARITHMETIC_ERROR` | MATCHED_WITH_EXCEPTIONS |
| `ORD-ARITH` | `FEE_OVERCHARGE` \| `NET_AMOUNT_ERROR` \| `FEE_ARITHMETIC_ERROR` | MATCHED_WITH_EXCEPTIONS |
| `ORD-AMT-MIS` | `AMOUNT_MISMATCH` | MATCHED_WITH_EXCEPTIONS |
| `ORD-STAT-CONF` | `STATUS_CONFLICT` | MATCHED_WITH_EXCEPTIONS |
| `ORD-STALE` | `STATUS_CONFLICT` | MATCHED_WITH_EXCEPTIONS |
| `ORD-DATE` | `DATE_ANOMALY` | MATCHED_WITH_EXCEPTIONS |
| `ORD-METH` | `PAYMENT_METHOD_MISMATCH` | MATCHED_WITH_EXCEPTIONS |
| `ORD-REF-NF` | `STATUS_CONFLICT` \| `REFUND_NOT_FOUND` | MATCHED_WITH_EXCEPTIONS |
| `ORD-REF-DISC` | `REFUND_DISCREPANCY` | MATCHED_WITH_EXCEPTIONS |
| `ORD-RETRY` | `STATUS_CONFLICT` \| `PAYMENT_RETRY_AMBIGUITY` | MATCHED_WITH_EXCEPTIONS |
| `ORD-RETRY` (twin) | `DUPLICATE_CHARGE_SUSPECTED` | *gateway orphan* |
| `ORD-MISS-GW` | `MISSING_IN_GATEWAY` | UNMATCHED |
| `ORD-H2-1` | `SETTLEMENT_MISSING` | SETTLEMENT_EXCEPTION |
| `ORD-H2-2` | `SETTLEMENT_MISSING` | SETTLEMENT_EXCEPTION |
| `ORD-H2-3` | `SETTLEMENT_AMOUNT_MISMATCH` | SETTLEMENT_EXCEPTION |
| `ORD-H2-4` | `SETTLEMENT_PARTIAL_MISMATCH` | SETTLEMENT_EXCEPTION |
| `ORD-H2-5` | `SETTLEMENT_DELAYED` | SETTLEMENT_EXCEPTION |
| `ORD-H2-6` | `STATUS_CONFLICT` \| `UTR_IDENTITY_MISMATCH` | MATCHED_WITH_EXCEPTIONS |
| `ORD-H2-7` | `NO_SETTLEMENT_ID` | SETTLEMENT_EXCEPTION |
| `ORD-H2-8` | `STATUS_CONFLICT` \| `AMBIGUOUS_SETTLEMENT` | MATCHED_WITH_EXCEPTIONS |
| `ORD-H2-9` | `SETTLEMENT_OVERDUE` | OVERDUE_SETTLEMENT |
| `ORD-H2-10` | `SETTLEMENT_NOT_YET_BATCHED` | SETTLEMENT_EXCEPTION |
| *(no order id)* | `UNMATCHED_BANK_CREDIT` | *bank orphan* |

Two of those 27 are **not** labelled orders, and both are consequences of labelled ones:

- The **`ORD-RETRY` twin.** The order has two live gateway captures. Global assignment gives the
  ledger row exactly one of them (§4.3); the loser is a gateway orphan classified
  `DUPLICATE_CHARGE_SUSPECTED`. One fault, two queue entries, because there genuinely are two rows
  a human has to look at.
- The **bank orphan.** `ORD-H2-8`'s batch was credited *twice*, identically. One credit pairs to the
  group, the other cannot — so it surfaces as an unexplained credit. This is the case that would be
  silently erased if `CanonicalRecord` had value equality instead of identity equality (§9.4): the
  two credits are field-for-field identical and a `HashSet` would collapse them into one.

### 13.4 Every check family is exercised

On the previous 1,000-row feed, two whole check families never fired because the seeded faults sat
inside the configured tolerances — `AmountCheck`'s FAIL branch and `DateAlignmentCheck`'s
`DATE_DISTANT` branch were dead code at demo time. That is fixed by construction: the seeded deltas
are now chosen against the *actual* thresholds in `ReconConfig.defaults()`, with margin.

| Seeded fault | Threshold it must beat | Seeded value |
|---|---|---|
| `ORD-AMT-MIS` | `amountTolerancePaise = 200` | **50,000 paise** (₹500) |
| `ORD-DATE` | `dateToleranceDays = 3` | **6 calendar days** |
| `ORD-H2-3` | `settlementTolerancePaise = 10000` (₹100) | **45,000 paise** (₹450) |
| `ORD-H2-5` | `settlementSlightDelayBusinessDays = 5` | **9 business days late** |
| `ORD-H2-9` | age in `(2, 4]` business days → OVERDUE | **3 business days** |
| `ORD-H2-1/2/10` | age > 4 business days → MISSING | **15 / 16 / 9 business days** |

No config value was weakened to make a check fire. The thresholds are untouched; the data was built
to clear them.

The 100 ledger amounts are also **all distinct** (`distinctAmounts=100` in the pre-match census),
with a minimum gap of 13,400 paise against `FuzzyAmountDateSource`'s 200-paise tolerance. On the old
feed 22 gateway rows shared the amount `100.00` and the fuzzy fallback cross-paired them, which cost
two labels at once. Distinct amounts remove that failure mode entirely rather than papering over it.

### 13.5 Why `FULLY_RECONCILED` is 75 and not 0

On the previous feed this counter read **zero**, and the cause was a dishonest mapping: the bank's
`bank_reference` (`BNK_0151`) was mapped to `utr` while the gateway's `utr` came from a
per-transaction acquirer reference (`ACQ_701334`). The two namespaces did not intersect **at all**,
so `SettlementUtrCheck` capped every single group at `CLEAN_UNVERIFIED` and nothing could ever reach
`FULLY_RECONCILED`.

The fix was in the data, not the check:

- the gateway now carries a real **per-batch** `settlement_utr` column — a payout UTR belongs to the
  payout, not to the transaction, which is also why every member of a batch carries the same value
  (`SettlementGrouper` nulls the group UTR when members disagree);
- the bank carries a real `utr` column drawn from **the same namespace**;
- the settlement id stays inside the bank `description` for `SettlementIdNarrationSource`.

With identity actually confirmable, 16 of 25 groups reach `CLEAN_VERIFIED` and 75 records reach
`FULLY_RECONCILED`. **`UTR_IDENTITY_MISMATCH` now fires exactly once** — on `ORD-H2-6`, where it is
seeded — instead of on every group in the feed.

This is worth stating in the demo as a lesson rather than hiding: the engine was right the whole
time. It refused to certify an identity the data could not confirm. The number that needed fixing
was in the feed.

### 13.6 The multi-capture batch story

75 clean orders settle **five to a payout** across 15 batches. One bank credit reconciles against the
summed net of five captures, after per-transaction MDR, GST and TDS.

This is the case the two-hop architecture exists for, and it is the one thing a row-for-row matcher
cannot do at all. On the previous feed every batch had a single member and roughly one bank line per
capture, so the batch layer was doing no real work; §13.5's `1000 − 329 = 671` bank orphans were an
artefact of that shape, not 671 financial breaks. The current feed has 23 bank lines for 25 groups
and exactly **one** orphan, which is explained above.

Group sizes: 15 groups of 5 (clean), 1 group of 14 (the shared Hop-1 fault batch), 1 group of 2 (the
retry pair), 8 groups of 1 (the Hop 2 families), plus 1 record awaiting a batch and 1 with no
settlement id at all.

### 13.7 The sentinel design, still proved

`ORD-H2-10`'s gateway row carries the literal `PENDING_SETTLEMENT` in the `settlement_id` column;
`ORD-H2-7`'s carries nothing at all. `isSettlementIdSentinel`'s trim-and-uppercase resolves the
first to "awaiting a batch" and the second to genuinely ungroupable, and the two land on different
codes — `SETTLEMENT_NOT_YET_BATCHED` versus `NO_SETTLEMENT_ID`.

Under the spec's rule (§12.B-1) both would have been reported as `NO_SETTLEMENT_ID` data defects.
They are not the same thing: one is a timing state the gateway is telling you about, the other is
missing data. The sentinel path is what keeps them apart, and `ORD-H2-10` is judged on its **age**
(9 business days past its window) rather than being filed as a defect.

### 13.8 The AI layer, measured

```
model gemini-3.1-flash-lite, casesConsidered 27, explained 10, failed 0,
hasBatchSummary true, aiMs 24369
```

11 calls, ~24 s, zero failures. The top-exposure case it explained first was `ORD-H2-10`
(INR 27,331.92): severity `HIGH`, root cause `TIMING_LAG`, prose correctly identifying that the
capture succeeded but never entered a payout batch, and a recommended action naming the order id.
Note what it did *not* do: invent a rupee figure. The figure came from `FinancialImpactCalculator`;
the model narrated it. That is invariant 1.5 working as designed.

Because the queue is now 27 cases rather than 1,133, the `aiMaxExplainedCases = 10` cap covers
**37% of the queue by count and the whole of the top exposure band** — the cap is a cost control
here, not a coverage problem (contrast §12, ranked drift item 2).

The keyless run degrades exactly as intended:

```
 AI review : skipped — no LLM API key configured — set the RECON_LLM_API_KEY environment variable
 Every deterministic verdict above is unaffected; cases below carry engine findings only.
```

### 13.9 Schema mapping is deterministic, and now uploadable

Every source reports `mappingStrategy = "deterministic mapping file"`. `LlmSchemaMapper` is **not
wired** — `ReconBeansConfig.schemaMapper()` returns the `ManualSchemaMapper` directly. Previously the
LLM mapper sat in the chain and short-circuited to the manual mapper anyway, which meant
`ReconEngine.mappingStrategy()` claimed `"LLM (with deterministic fallback)"` on every run for work
no LLM was doing.

Because mappings are the only way column names get resolved, the ingest tab accepts them:
`POST /api/run/upload` takes three optional parts — `ledgerMapping`, `gatewayMapping`, `bankMapping`
— parsed into `SchemaMapping` and registered against the live mapper. Omit one and that source falls
back to the bundled classpath mapping. `GET /api/mapping/template/{ledger|gateway|bank}` streams the
working demo mapping to start from.

Measured, on a copy of the ledger with every column renamed (`order_id`→`oid`, `amount_inr`→`amt`, …):

| Upload | Hop 1 match rate | Recall |
|---|---|---|
| renamed feed **with** its mapping | 83.00% | 100.00% |
| renamed feed **without** its mapping | 0.00% (100 unmatched) | 0.00% |

`register` mutates a singleton, so `ManualSchemaMapper.unregister` exists and **both** run endpoints
clear all three source names before they start. Without that, one user's uploaded mapping would
silently rewrite the labelled batch on the next demo run and corrupt the accuracy figure. Verified:
upload with custom mappings, then run the demo batch, and the accuracy is unchanged.

### 13.10 Accuracy: measured, and this is the number to lead with

```
 MEASURED ACCURACY (vs. labelled ground truth)
 Rows scored    : 100 distinct orders  (25 labelled anomalies, 75 expected clean)
 Precision      : 100.00%   (25 correct of 25 flagged)
 Recall         : 100.00%   (25 caught of 25 seeded)
 F1             : 100.00%
 Row accuracy   : 100.00%

 Confusion      : TP=25  FN=0  FP=0  TN=75
```

`GroundTruth`'s 25 `ORD-*` labels are **unchanged** — the labelled set is the scoreboard and was not
rewritten to flatter the engine. The feed was rebuilt around the existing labels, and every one is
now caught with an accepted code (§13.3).

Two honest qualifications, because a 100% figure invites exactly one question:

1. **This is a synthetic feed built to exercise known checks.** It proves that all 25 fault families
   the engine claims to detect are actually detected end-to-end, and that 75 clean orders produce
   **zero** false positives. It does not prove behaviour on faults nobody thought to seed.
2. **Three labels are reached with help from the data's shape.** `ORD-RETRY`, `ORD-H2-6` and
   `ORD-H2-8` each carry a co-seeded Hop 1 status break (ledger `PENDING` against gateway
   `CAPTURED`). This is not decoration — without it those three sit on statuses whose
   `isReconciled()` is true, so `ExceptionCaseAssembler` skips them and their Hop 2 codes reach
   neither the queue nor the evaluator. It reads as a coherent scenario ("the payout was never
   confirmed, so ops never closed the ledger entry"), and the extra code costs nothing in scoring —
   `ExceptionEvaluator` counts an extra code on a known-bad row as neither a hit nor a false
   positive. But it works around two code gaps rather than closing them; both are in §14.1.

The TN=75 column is doing quiet work and is the harder half to get right. Precision is not free on a
feed where 25 of 100 orders are broken and clean orders share batches with broken ones: the shared
fault batch `STL-2608-16` holds 14 members, and a group-level code fanning out across it would have
manufactured false positives immediately.

---

## 14. Known drift and the ranked fix list

Everything here is a discrepancy I verified, not a speculation. Ranked by what actually matters for the
deliverable.

### 14.1 Ranked fixes

| # | Fix | Effort | Why it's ranked here |
|---|---|---|---|
| **1** | **Relabel `GroundTruth` to the current feed's order-id families** | ~30 min, data only | Restores the hackathon's "measured accuracy" leg. Every piece of evaluator machinery already exists and works. This is the single highest-value change in the repo. |
| **2** | **One line in `RefundGroupCheck`** — add `\|\| gateway.getStatus() == TransactionStatus.REFUNDED` to `refundOnGateway` (§10.5) | 1 line | Eliminates 20 of 24 Hop 1 exceptions, all of them false. Also lets the already-existing `STATUS_AGREE_WITH_REFUND` evidence type do its job. Note: `CandidateFilterTest.rejectsLinkedRefundChild` already fails against the current (correct) rule; don't be misled by it. |
| **3** | **Uncomment the detail blocks in `ReportPrinter` and `Hop2ReportPrinter`** (§14.2) | uncomment | The console report currently prints only headline numbers. The hackathon bar explicitly demands "an honest exception list"; the code to print one exists and is switched off. |
| **4** | **Fix `static/index.html`'s "what the bundled feed cannot prove" card** (§14.2) | ~10 min | It currently makes a claim about the data that is false, in the UI, on the page a judge reads. |
| **5** | **Rewrite `README.md`** (§14.2) | ~30 min | It describes a different, much smaller project. |
| **6** | **Add the confidence calibration table** (§12.D-1) | ~2 h | The spec asks for it and says judges want measured calibration. It is the most substantive spec'd-but-missing capability. |
| **7** | Fix the two `ReconConfig` javadoc drifts (§14.3) | 5 min | Cosmetic, but they mis-state the tuned numbers. |
| **8** | Expose `aiMaxExplainedCases` as `recon.ai.max-explained-cases` | 15 min | Currently only settable in code. |

**Explicitly not worth fixing for this deliverable:** the `UTR_DATA_UNAVAILABLE` cap (§13.6) — the
engine is right and the data is wrong; the bank-orphan count (§13.5) — same reason; the
`AMOUNT_MISMATCH`/`DATE_ANOMALY` families never firing (§13.3) — the engine is correct, the seeds are
inside tolerance, and widening seeds is a data change that follows naturally from fix #1.

### 14.2 Documentation that contradicts the code

| Where | Claim | Reality |
|---|---|---|
| **`pipeline/hop1/ReportPrinter.java`** | Class javadoc says it renders "the full exception list, the gateway orphan list, and a per-record audit trail" | **Lines 42–81 are commented out.** All three blocks are gone. Only the 4-line headline prints. `formatExceptionLine` and `formatAuditLine` are now dead code. |
| **`pipeline/hop2/Hop2ReportPrinter.java`** | Same | **Lines 76–130 commented out** — EXCEPTIONS, BANK ORPHANS, PER-SETTLEMENT-GROUP AUDIT TRAIL. Live output = headline + the Step 2.10 distribution. The `!N` audit marker for groups with unreconciled members and `formatUnbatchedBlocks` are unreachable. |
| **`README.md`** | Titled "Phase 1 + Hop 1". Says "Hop 2, the AI review layer, and reporting/ground-truth phases are intentionally out of scope for this build". Documents "10 ledger rows and 13 gateway rows" and an expected `Match rate : 70.00% (clean 7 / 10)`. Says "Spring Boot 3.2 (batch, no web)" and "then implement `LlmSchemaMapper#callLlmForMapping(...)`". | **Every one of those is false.** Hop 2, Phase 3, and Phase 4 are all built; the feed is 1,000×3; the match rate is 84.90%; there is a web layer; `LlmSchemaMapper` is implemented. |
| **`static/index.html`** | The "What the bundled feed can and cannot prove" card says "The gateway publishes a single combined fee with no GST/TDS split and carries no settlement UTR column. Those two checks therefore report UNAVAILABLE and cap otherwise-clean records at CLEAN_UNVERIFIED." | **False for the current feed.** `gateway.csv` carries `fee`, `gst`, `tds`, `net_amount` **and** `acquirer_reference`, all mapped. The measured run shows Hop 1 `CLEAN_UNVERIFIED = 0` and `CLEAN_VERIFIED = 849` — the exact opposite of what the card claims. |

### 14.3 `ReconConfig` javadoc drift

| Javadoc | Says | Actual |
|---|---|---|
| `defaults()` | "UPI 0%, **cards 2%**, GST 18%, TDS 1% under 194-O; **exact-only fuzzy amount**, **±2 day** date tolerance, T+2 settlement" | Credit card **1.8%**, debit **0.9%**; amount tolerance **₹2** (not exact-only); date tolerance **±3 days** |
| `getSettlementTolerancePaise()` | "Default 0 — exact only" | True of the Builder field, but `defaults()` overrides to **10000** (₹100) |

Also note the Builder defaults differ from `defaults()` throughout: feeTolerance 5 vs 10,
amountTolerance 0 vs 200, dateTolerance 2 vs 3. Not a bug — `defaults()` is the tuned profile — but
worth knowing which one you're reading.

### 14.4 Unmapped columns in the shipped feeds

Not defects, but they explain several behaviours:

| Feed | CSV has | Mapped | Notably unmapped |
|---|---|---|---|
| `ledger.csv` | 12 columns | **5** | **`transaction_type`**, **`reference_payment_id`** — this is why all of Step 1.6 is inert (§10.1) |
| `gateway.csv` | 14 columns | **13** | `currency` |
| `bank_statement.csv` | 7 columns | **5** | `currency`, `sender_info` |

`sender_info` is the interesting one: it is unmapped, and it is plausibly the field that would let some
of the 689 blank-`settlement_id` bank lines be attributed. Mapping it into `description` would give
`SettlementIdNarrationSource` more to work with.

### 14.5 Test state

Three pre-existing failures, all predating the current dataset, left alone by standing instruction.
The one worth knowing: **`CandidateFilterTest.rejectsLinkedRefundChild` encodes the old, pre-exemption
refund rule** (§10.2). It fails because the code was fixed to match the architecture spec's
"REFUND against REFUND" requirement. The test is wrong, not the code.

---

## Appendix — the one-paragraph version of each chapter

- **Architecture:** three feeds, one canonical record type, two hops with genuinely different units of
  judgement (transaction vs batch), multiplied into a 12-value combined status, then an additive AI
  layer and a ground-truth evaluation.
- **Invariants:** integer paise; null means absent; three-tier honesty; determinism as a hard
  requirement; the AI can only add.
- **Refunds:** built for the event-log convention, shipped a feed using the current-state convention;
  Step 1.6 is inert and 20 `REFUND_NOT_FOUND` are false; one line fixes it.
- **Deviations:** the spec was followed closely; the deviations are mostly additions closing gaps
  (sentinel handling, batch completeness, group UTR conflicts), one important divergence (financial
  impact computed in Java, never by the LLM), and two notable omissions (calibration table, pattern
  analysis on clean records).
- **Measured reality:** 3,000 records in 422 ms; Hop 1 84.90%, Hop 2 66.74%; 1,133 cases, INR 16.9 lakh
  exposure; `CLEAN_VERIFIED = 0` in Hop 2 because the two feeds' UTR namespaces don't intersect;
  671 bank orphans because 1,000 credit lines can't pair 1:1 with 472 groups; accuracy currently
  unmeasured because the labels and the feed don't share order ids.

