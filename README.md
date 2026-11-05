# Multi-Source Payment Reconciliation Agent

**YOUTUBE DEMO**:- [Racon](https://www.youtube.com/watch?v=KSZIqCXsNx0&t=1s)

A deterministic, batch payment-reconciliation agent built for the Razorpay AI Buildathon (Track 04: AI Finance Controller).

This repository contains the **complete, end-to-end system**, implementing all four phases of the reconciliation pipeline:
1. **Phase 1 (Ingest & Normalize):** Parses Ledger, Gateway, and Bank feeds (CSV, JSON, XLSX), maps them to a canonical schema, and indexes them.
2. **Phase 2 (Deterministic Matching):** 
   - **Hop 1 (Ledger → Gateway):** 1:1 transaction matching using tiered heuristics (exact key, fuzzy amount/date, text similarity) and 6 validation checks.
   - **Hop 2 (Gateway → Bank):** Many:1 batch settlement matching, mapping aggregated gateway captures to consolidated bank statement credits, with 4 validation checks.
3. **Phase 3 (AI Advisory Layer):** Uses Gemini (via `gemini-3.1-flash-lite`) to review exceptions, calculate financial impact, and provide human-readable root cause analysis and resolution steps.
4. **Phase 4 (API & UI):** A Spring Boot REST API and a zero-build vanilla JS web dashboard to upload feeds, run the pipeline, and explore the results interactively.

---

## 📖 Architecture Document

The definitive, exhaustive guide to how this system works is available in the `docs` folder. 
**Please read it:**
👉 **[Architecture Spec (MD)](docs/ARCHITECTURE.md)**

---

## Tech Stack

- **Backend:** Java 17, Spring Boot 3.2.5
- **Parsers:** OpenCSV (CSV), Jackson (JSON), Apache POI (XLSX)
- **AI:** Google Gemini Interactions API
- **Frontend:** Vanilla HTML/CSS/JS (no bundlers, no frameworks)
- **Build:** Maven

## Build & Run

By default, the application boots an embedded Tomcat server hosting the REST API and the browser UI.

```bash
# Build the project
mvn clean package

# Run the web application
mvn spring-boot:run
```

Once running, open **[http://localhost:8080](http://localhost:8080)** in your browser.

### Console Mode
If you want to run the pipeline directly in the terminal without the web server:
```bash
mvn spring-boot:run -Dspring-boot.run.arguments="--recon.console=true"
```

### Enabling the AI Layer (Phase 3)
The AI Advisory layer is disabled by default to allow offline/deterministic execution. To enable it, provide a Gemini API key:
```bash
export RECON_LLM_API_KEY="sk-..."
mvn spring-boot:run
```

## Demo Dataset

The system includes a rigorously constructed synthetic dataset (`src/main/resources/data/`) containing 500 records designed to test the edges of the matching engine. It includes:
- Clean, multi-day settlements
- Fee overcharges and undercharges
- GST and TDS arithmetic errors
- Delayed, missing, and ambiguous bank settlements
- Refund discrepancies and payment retries
- Missing records (orphans) in both the gateway and the bank feeds

You can upload this dataset directly through the Web UI (the files are pre-loaded in the Upload dialog) to see the engine detect and categorize these anomalies with measured accuracy.

## Design Guarantees

- **Integer paise everywhere** — money is `long` paise; no `double`/`BigDecimal` in arithmetic.
- **Absence is a first-class answer** — "We could not check" is not "it passed".
- **Never fabricate a field** — A column the source does not have stays `null`.
- **The LLM cannot change a number** — It may explain exceptions, but it can never compute or overrule the deterministic engine.
- **Two records are the same record only if they are the same object** — Strict `IdentityHashMap` usage prevents accidental merging of duplicate rows.
- **Accuracy is measured, not claimed** — The Evaluation Harness measures Precision, Recall, and F1 score against a predefined Ground Truth.
