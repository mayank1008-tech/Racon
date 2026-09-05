/*
 * Reconciliation console — client.
 *
 * Renders whatever the server sends and computes nothing of its own. Not one figure on this
 * page is derived in the browser: no rate is recomputed, no total re-summed, no verdict
 * inferred from a status string. That is a deliberate constraint rather than laziness — a
 * client-side calculation is a second implementation of the same arithmetic, and the moment it
 * disagrees with the engine, the screen is lying about a measured result. Percentages are
 * formatted here; they are not calculated here.
 *
 * The one exception is display formatting (percent signs, date strings, chip colours), which
 * carries no arithmetic.
 */

'use strict';

const state = {
    runId: null,
    summary: null,
    rows: [],
    selectedCaseId: null,
};

// ------------------------------------------------------------------- helpers

const $ = (sel) => document.querySelector(sel);
const $$ = (sel) => Array.from(document.querySelectorAll(sel));

function el(tag, attrs = {}, ...children) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) {
        if (v === null || v === undefined) continue;
        if (k === 'class') node.className = v;
        else if (k === 'text') node.textContent = v;
        else if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
        else node.setAttribute(k, v);
    }
    for (const c of children.flat()) {
        if (c === null || c === undefined || c === false) continue;
        node.append(typeof c === 'string' ? document.createTextNode(c) : c);
    }
    return node;
}

function pct(ratio) {
    return (ratio * 100).toFixed(2) + '%';
}

/** Absent values render as an explicit dash, never as zero — see RecordDto's note on nulls. */
function show(value) {
    return value === null || value === undefined || value === '' ? '—' : String(value);
}

async function api(path, options) {
    const res = await fetch(path, options);
    if (!res.ok) {
        let message = res.status + ' ' + res.statusText;
        try {
            const body = await res.json();
            if (body && body.message) message = body.message;
        } catch (ignored) { /* non-JSON error body */ }
        throw new Error(message);
    }
    return res.json();
}

// ------------------------------------------------------------------ metrics

function metric(label, value, detail) {
    return el('div', { class: 'metric' },
        el('div', { class: 'label', text: label }),
        el('div', { class: 'value', text: value }),
        detail ? el('div', { class: 'detail', text: detail }) : null);
}

function renderScoreboard(s) {
    const board = $('#scoreboard');
    board.replaceChildren();

    board.append(metric('Records processed', String(s.throughput.totalRecords),
        s.throughput.deterministicMs + ' ms deterministic'));

    board.append(metric('Throughput', s.throughput.recordsPerSecond.toLocaleString() + '/s',
        'ingest ' + s.throughput.ingestMs + ' · hop1 ' + s.throughput.hop1Ms
        + ' · hop2 ' + s.throughput.hop2Ms + ' ms'));

    // Rates always ship with their fraction. A bare percentage is unfalsifiable; the
    // numerator and denominator let a reader divide it and see the batch size.
    board.append(metric('Hop 1 match rate', pct(s.hop1.matchRate),
        s.hop1.clean + ' of ' + s.hop1.total + ' ledger rows'));

    board.append(metric('Hop 2 match rate', pct(s.hop2.matchRate),
        s.hop2.clean + ' of ' + s.hop2.totalGroups + ' settlement batches'));

    board.append(metric('Open exceptions', String(s.exposure.openCases),
        'largest ' + s.exposure.largestImpactDisplay));

    board.append(metric('Exposure at risk', s.exposure.totalImpactDisplay,
        'across ' + s.exposure.openCases + ' unresolved cases'));

    if (s.accuracy.applicable) {
        board.append(metric('Precision', pct(s.accuracy.precision),
            s.accuracy.truePositives + ' of '
            + (s.accuracy.truePositives + s.accuracy.falsePositives) + ' flagged'));
        board.append(metric('Recall', pct(s.accuracy.recall),
            s.accuracy.truePositives + ' of ' + s.accuracy.labelledAnomalies + ' seeded'));
        board.append(metric('False positives', String(s.accuracy.falsePositives),
            'across ' + s.accuracy.labelledClean + ' clean rows'));
    } else {
        board.append(metric('Accuracy', 'n/a', 'unlabelled feed'));
    }
}

function kvRows(pairs) {
    return pairs.map(([k, v, cls]) => el('tr',
        {},
        el('td', { text: k, style: 'color:var(--ink-faint)' }),
        el('td', { class: 'num r' + (cls ? ' ' + cls : ''), text: v })));
}

function renderHopTables(s) {
    $('#hop1Table').querySelector('tbody').replaceChildren(...kvRows([
        ['Ledger rows', String(s.hop1.total)],
        ['Clean', String(s.hop1.clean)],
        ['Exceptions', String(s.hop1.exceptions)],
        ['Unmatched', String(s.hop1.unmatched)],
        ['Gateway orphans (no ledger row)', String(s.hop1.gatewayOrphans)],
        ['Match rate', pct(s.hop1.matchRate)],
    ]));

    $('#hop2Table').querySelector('tbody').replaceChildren(...kvRows([
        ['Settlement batches', String(s.hop2.totalGroups)],
        ['Grouped gateway records', String(s.hop2.groupedRecords)],
        ['Reconciled', String(s.hop2.clean)],
        ['Exceptions', String(s.hop2.exceptions)],
        ['Pending (inside window)', String(s.hop2.pending)],
        ['Overdue', String(s.hop2.overdue)],
        ['Not yet batched', String(s.hop2.unbatched)],
        ['Bank credits with no batch', String(s.hop2.bankOrphans)],
        ['Match rate', pct(s.hop2.matchRate)],
    ]));
}

function renderSources(s) {
    $('#sourcesTable').querySelector('tbody').replaceChildren(
        ...s.sources.map((src) => el('tr', {},
            el('td', { class: 'num', text: src.sourceName }),
            el('td', { text: src.sourceType }),
            el('td', { class: 'num', text: src.fileName }),
            el('td', { class: 'num r', text: String(src.recordCount) }),
            el('td', { text: src.mappingStrategy }))));
}

async function renderAiSummary(s) {
    const body = $('#aiSummaryBody');
    body.replaceChildren();

    if (!s.ai.enabled || !s.ai.llmConfigured) {
        // Stated explicitly rather than left blank: the deterministic verdicts above are
        // complete on their own, and a silent empty panel would read like a failure.
        body.append(el('p', { class: 'note', text: show(s.ai.skipReason)
            || 'AI commentary did not run for this batch.' }));
        body.append(el('p', {
            class: 'note',
            text: 'Every figure above was produced deterministically and is unaffected — '
                + 'the AI layer can only add commentary, never change a verdict.',
        }));
        return;
    }

    let data;
    try {
        data = await api('/api/ai/summary?runId=' + encodeURIComponent(state.runId));
    } catch (e) {
        body.append(el('p', { class: 'err', text: 'Could not load commentary: ' + e.message }));
        return;
    }

    const block = el('div', { class: 'ai-block' },
        el('div', { class: 'ai-label', text: 'AI commentary — advisory, not part of any verdict' }));

    if (data.healthAssessment) block.append(el('p', { text: data.healthAssessment }));
    if (data.systemicIssues && data.systemicIssues.length) {
        block.append(el('p', { class: 'field' }, el('b', { text: 'Systemic issues: ' }),
            data.systemicIssues.join('; ')));
    }
    if (data.recommendations && data.recommendations.length) {
        block.append(el('p', { class: 'field' }, el('b', { text: 'Suggested next steps: ' }),
            data.recommendations.join('; ')));
    }
    if (block.childElementCount === 1) {
        block.append(el('p', { class: 'note', text: 'No commentary was returned (' + data.status + ').' }));
    }

    body.append(el('p', { class: 'note', text: 'Model: ' + show(s.ai.model)
        + ' · ' + s.ai.explained + ' of ' + s.ai.casesConsidered + ' cases explained'
        + (s.ai.failed ? ' · ' + s.ai.failed + ' failed' : '') }));
    body.append(block);
}

// ------------------------------------------------------------ exception queue

function codeChips(codes) {
    return codes.map((c) => el('span', { class: 'chip bad', text: c }));
}

function renderQueue() {
    const kind = $('#filterKind').value;
    const code = $('#filterCode').value;
    const rows = state.rows
        .filter((r) => !kind || r.kind === kind)
        .filter((r) => !code || r.codes.includes(code));

    $('#queueCount').textContent = rows.length === state.rows.length
        ? state.rows.length + ' cases'
        : rows.length + ' of ' + state.rows.length + ' cases';

    const tbody = $('#queueTable').querySelector('tbody');
    if (!rows.length) {
        tbody.replaceChildren(el('tr', {},
            el('td', { colspan: '4', class: 'empty-state', text: 'No cases match this filter.' })));
        return;
    }

    tbody.replaceChildren(...rows.map((r) => {
        const tr = el('tr', {
            class: r.caseId === state.selectedCaseId ? 'selected' : '',
            onclick: () => selectCase(r.caseId),
        },
            el('td', { class: 'num', text: r.caseId }),
            el('td', { class: 'num', text: show(r.orderId) }),
            el('td', { class: 'num r', text: r.impactDisplay }),
            el('td', {}, codeChips(r.codes)));
        return tr;
    }));
}

function populateFilters() {
    const kinds = [...new Set(state.rows.map((r) => r.kind))].sort();
    const codes = [...new Set(state.rows.flatMap((r) => r.codes))].sort();

    const kindSel = $('#filterKind');
    kindSel.replaceChildren(el('option', { value: '', text: 'All kinds' }),
        ...kinds.map((k) => el('option', { value: k, text: k })));

    const codeSel = $('#filterCode');
    codeSel.replaceChildren(el('option', { value: '', text: 'All codes' }),
        ...codes.map((c) => el('option', { value: c, text: c })));
}

// -------------------------------------------------------------- case detail

const RECORD_FIELDS = [
    ['Row', (r) => r.sourceName + ':' + r.rowNumber],
    ['Order id', (r) => r.orderId],
    ['Payment id', (r) => r.paymentId],
    ['Settlement', (r) => r.settlementId],
    ['UTR', (r) => r.utr],
    ['Gross', (r) => r.grossAmount],
    ['Net', (r) => r.netAmount],
    ['MDR fee', (r) => r.mdrFee],
    ['GST on MDR', (r) => r.gstOnMdr],
    ['TDS', (r) => r.tdsDeducted],
    ['Txn date', (r) => r.transactionDate],
    ['Settled', (r) => r.settlementDate],
    ['Type', (r) => r.transactionType],
    ['Status', (r) => r.status],
    ['Method', (r) => r.paymentMethod],
];

function sourceColumn(title, record, absentNote) {
    if (!record) {
        return el('div', { class: 'source-col empty' },
            el('h3', { text: title + ' — absent' }),
            el('p', { class: 'note', text: absentNote }));
    }
    const dl = el('dl', { class: 'kv' });
    for (const [label, get] of RECORD_FIELDS) {
        const value = get(record);
        dl.append(el('dt', { text: label }));
        dl.append(value === null || value === undefined || value === ''
            ? el('dd', { class: 'null', text: 'not published' })
            : el('dd', { text: String(value) }));
    }
    const col = el('div', { class: 'source-col' }, el('h3', { text: title }), dl);
    if (record.preMatchFlags && record.preMatchFlags.length) {
        col.append(el('div', { style: 'margin-top:8px' },
            record.preMatchFlags.map((f) => el('span', { class: 'chip warn', text: f }))));
    }
    return col;
}

function evidenceTable(title, evidence) {
    if (!evidence || !evidence.length) return null;
    const rows = evidence.map((e) => el('tr', {},
        el('td', {}, el('span', {
            class: 'chip ' + (e.type === 'PASS' ? 'good' : e.type === 'FAIL' ? 'bad' : 'warn'),
            text: e.type,
        })),
        el('td', { class: 'num', text: e.category }),
        el('td', {}, detailCell(e.details))));

    return el('div', {},
        el('h2', { text: title }),
        el('table', {},
            el('thead', {}, el('tr', {},
                el('th', { text: 'Result' }),
                el('th', { text: 'Check' }),
                // Detail maps carry the check's own recorded values, which are integer paise.
                // Labelled rather than converted: reformatting them here would mean
                // re-deriving numbers the check already wrote down.
                el('th', { text: 'What was compared (paise)' }))),
            el('tbody', {}, rows)));
}

/**
 * The check's own recorded detail map, shown as-is. Not re-summarised: the check already
 * wrote down exactly what it compared, and paraphrasing it here would cost the audit trail
 * that makes the verdict defensible.
 */
function detailCell(details) {
    const entries = Object.entries(details || {});
    if (!entries.length) return document.createTextNode('—');
    return el('span', { class: 'num', style: 'font-size:11.5px' },
        entries.map(([k, v]) => k + '=' + (v === null ? '—' : String(v))).join('  '));
}

function aiBlock(detail) {
    const block = el('div', { class: 'ai-block' },
        el('div', { class: 'ai-label', text: 'AI commentary — advisory, not part of the verdict above' }));

    if (!detail.ai) {
        block.append(el('p', { class: 'note', text: show(detail.aiOmittedReason) }));
        return block;
    }
    const ai = detail.ai;
    block.append(el('p', {}, [
        el('span', { class: 'chip', text: 'severity ' + show(ai.severity) }),
        el('span', { class: 'chip', text: show(ai.rootCauseCategory) }),
    ]));
    if (ai.explanation) block.append(el('p', { text: ai.explanation }));
    if (ai.recommendedAction) {
        block.append(el('p', { class: 'field' },
            el('b', { text: 'Suggested action: ' }), ai.recommendedAction));
    }
    if (ai.financialImpactNote) {
        block.append(el('p', { class: 'field' },
            el('b', { text: 'On the amount: ' }), ai.financialImpactNote));
    }
    return block;
}

function groundTruthBlock(gt) {
    if (!gt || !gt.labelled) return null;
    return el('div', { class: 'body', style: 'border-top:1px solid var(--line)' },
        el('p', { class: 'note' },
            el('b', { text: 'Labelled case. ' }), gt.expectedDescription),
        el('p', { class: 'note' },
            'Expected one of: ', ...gt.acceptableCodes.map((c) => el('span', { class: 'chip', text: c })),
            gt.verdict ? el('span', {
                class: 'chip ' + (gt.verdict === 'TRUE_POSITIVE' ? 'good' : 'bad'),
                text: 'scored ' + gt.verdict,
            }) : null));
}

async function selectCase(caseId) {
    state.selectedCaseId = caseId;
    renderQueue();

    const body = $('#caseBody');
    body.replaceChildren(el('div', { class: 'empty-state' },
        el('span', { class: 'spinner' }), ' loading case…'));

    let d;
    try {
        d = await api('/api/case/' + encodeURIComponent(caseId)
            + '?runId=' + encodeURIComponent(state.runId));
    } catch (e) {
        body.replaceChildren(el('div', { class: 'empty-state err', text: e.message }));
        return;
    }

    $('#caseHeading').textContent = 'Case ' + d.caseId + ' · ' + show(d.orderId);

    const header = el('div', { class: 'body' },
        el('p', {},
            el('span', { class: 'chip bad', text: d.kind }),
            d.hop1Status ? el('span', { class: 'chip', text: 'hop1 ' + d.hop1Status }) : null,
            d.combinedStatus ? el('span', { class: 'chip', text: d.combinedStatus }) : null,
            ...codeChips(d.codes)),
        el('p', { class: 'note' },
            el('b', { text: 'Impact ' + d.impactDisplay + '. ' }), show(d.impactBasis)),
        d.orphanDescription ? el('p', { class: 'note', text: d.orphanDescription }) : null);

    const columns = el('div', { class: 'three-up' },
        sourceColumn('Internal ledger', d.ledger,
            'No ledger row is linked to this case — the money moved without an internal record of it.'),
        sourceColumn('Payment gateway', d.gateway,
            'No gateway capture is linked to this case.'),
        sourceColumn('Bank statement', d.bank,
            'No bank credit is linked to this case — the payout has not been seen on the statement.'));

    const parts = [header, columns];

    if (d.settlementGroup) {
        const g = d.settlementGroup;
        parts.push(el('div', { class: 'body', style: 'border-top:1px solid var(--line)' },
            el('h2', { text: 'Settlement batch' }),
            el('table', {}, el('tbody', {}, kvRows([
                ['Batch id', show(g.settlementId)],
                ['Members', String(g.memberCount)],
                ['Unreconciled members', String(g.unreconciledCount)],
                ['Expected payout', show(g.expectedAmount)],
                ['Refunds netted in batch', show(g.refundSumInBatch)],
                ['Expected date' + (g.expectedDateDerived ? ' (derived)' : ''),
                    show(g.expectedSettlementDate)],
                ['UTR', show(g.utr) + (g.conflictingUtrs ? ' (conflicting)' : '')],
            ])))));
    }

    const h1e = evidenceTable('Hop 1 checks', d.hop1Evidence);
    const h2e = evidenceTable('Hop 2 checks', d.hop2Evidence);
    if (h1e) parts.push(el('div', { class: 'body', style: 'border-top:1px solid var(--line)' }, h1e));
    if (h2e) parts.push(el('div', { class: 'body', style: 'border-top:1px solid var(--line)' }, h2e));

    const gt = groundTruthBlock(d.groundTruth);
    if (gt) parts.push(gt);

    // AI last, always. The reviewer has the complete deterministic case before reading a
    // generated word about it.
    parts.push(aiBlock(d));

    body.replaceChildren(...parts);
}

// ---------------------------------------------------------------- accuracy

async function renderAccuracy() {
    const body = $('#accuracyBody');
    const a = state.summary.accuracy;
    body.replaceChildren();

    if (!a.applicable) {
        body.append(el('p', { class: 'note', text: 'Not measured — ' + a.inapplicableReason }));
        body.append(el('p', {
            class: 'note',
            text: 'This is the honest outcome for an unlabelled feed. Scoring it against the '
                + 'bundled batch’s labels would produce a number that describes nothing.',
        }));
        $('#outcomesTable').querySelector('tbody').replaceChildren();
        return;
    }

    body.append(el('table', {}, el('tbody', {}, kvRows([
        ['Distinct orders scored', String(a.scored)],
        ['Labelled anomalies', String(a.labelledAnomalies)],
        ['Expected clean', String(a.labelledClean)],
        ['Precision', pct(a.precision) + '  (' + a.truePositives + ' of '
            + (a.truePositives + a.falsePositives) + ' flagged)'],
        ['Recall', pct(a.recall) + '  (' + a.truePositives + ' of '
            + a.labelledAnomalies + ' seeded)'],
        ['F1', pct(a.f1)],
        ['Row accuracy', pct(a.rowAccuracy)],
        ['Confusion', 'TP=' + a.truePositives + '  FN=' + a.falseNegatives
            + '  FP=' + a.falsePositives + '  TN=' + a.trueNegatives],
    ]))));

    if (a.misdiagnosed > 0) {
        body.append(el('p', { class: 'note',
            text: 'Of the ' + a.falseNegatives + ' misses, ' + a.misdiagnosed
                + ' were flagged but with a code that does not describe the seeded fault. '
                + 'Those count as misses: accepting any exception on a bad row would inflate '
                + 'recall by rewarding a flag for the wrong reason.' }));
    }
    body.append(el('p', { class: 'note',
        text: 'Extra codes on a row that is genuinely faulty are not counted as false '
            + 'positives. A wrong TDS rate also makes the net wrong, so both findings are '
            + 'correct observations of one fault — penalising the second would make the false '
            + 'positive count meaningless as the "how often does this bother a human" signal.' }));

    let data;
    try {
        data = await api('/api/evaluation?runId=' + encodeURIComponent(state.runId));
    } catch (e) {
        body.append(el('p', { class: 'err', text: e.message }));
        return;
    }

    const failures = data.outcomes.filter((o) => o.verdict !== 'TRUE_POSITIVE');
    const tbody = $('#outcomesTable').querySelector('tbody');
    if (!failures.length) {
        tbody.replaceChildren(el('tr', {}, el('td', { colspan: '5', class: 'empty-state',
            text: 'Every seeded anomaly was caught with an expected code, and no clean row was flagged.' })));
        return;
    }
    tbody.replaceChildren(...failures.map((o) => el('tr', {},
        el('td', { class: 'num', text: o.orderId }),
        el('td', {}, el('span', { class: 'chip bad', text: o.verdict })),
        el('td', { text: o.expectedDescription }),
        el('td', {}, (o.expectedCodes || []).map((c) => el('span', { class: 'chip', text: c }))),
        el('td', {}, (o.actualCodes || []).length
            ? o.actualCodes.map((c) => el('span', { class: 'chip', text: c }))
            : el('span', { class: 'note', text: 'nothing' })))));
}

// -------------------------------------------------------------------- flow

async function loadRun(summary) {
    state.summary = summary;
    state.runId = summary.runId;
    state.selectedCaseId = null;

    $('#runLabel').textContent = summary.runId + ' · ' + summary.referenceDate
        + ' · ' + summary.throughput.totalRecords + ' records';

    renderScoreboard(summary);
    renderSources(summary);
    renderHopTables(summary);

    const data = await api('/api/exceptions?runId=' + encodeURIComponent(state.runId));
    state.rows = data.rows;
    populateFilters();
    renderQueue();

    $('#caseBody').replaceChildren(el('div', { class: 'empty-state',
        text: 'Select a case from the queue.' }));
    $('#caseHeading').textContent = 'Case detail';

    await renderAccuracy();
    await renderAiSummary(summary);
}

function setBusy(busy, label) {
    for (const id of ['#btnRunDemo', '#btnRunDemo2', '#btnUpload']) {
        const b = $(id);
        if (b) b.disabled = busy;
    }
    const btn = $('#btnRunDemo');
    btn.textContent = busy ? (label || 'Reconciling…') : 'Run demo batch';
}

async function runDemo() {
    setBusy(true);
    $('#runLabel').textContent = 'reconciling…';
    try {
        const summary = await api('/api/run/demo', { method: 'POST' });
        await loadRun(summary);
    } catch (e) {
        $('#runLabel').textContent = 'run failed';
        $('#scoreboard').replaceChildren(el('div', { class: 'metric' },
            el('div', { class: 'label', text: 'Error' }),
            el('div', { class: 'err', text: e.message })));
    } finally {
        setBusy(false);
    }
}

async function runUpload() {
    const err = $('#uploadErr');
    err.hidden = true;

    const files = {
        ledger: $('#upLedger').files[0],
        gateway: $('#upGateway').files[0],
        bank: $('#upBank').files[0],
    };
    const missing = Object.entries(files).filter(([, f]) => !f).map(([k]) => k);
    if (missing.length) {
        err.textContent = 'Select a file for: ' + missing.join(', ');
        err.hidden = false;
        return;
    }

    const form = new FormData();
    form.append('ledger', files.ledger);
    form.append('gateway', files.gateway);
    form.append('bank', files.bank);

    // Mappings are optional per source. Omitting one is not an error — the server falls
    // back to the bundled classpath mapping for that source, which is the right default
    // for someone whose headers already match the demo's.
    const mappings = {
        ledgerMapping: $('#upLedgerMap').files[0],
        gatewayMapping: $('#upGatewayMap').files[0],
        bankMapping: $('#upBankMap').files[0],
    };
    Object.entries(mappings).forEach(([part, file]) => {
        if (file) form.append(part, file);
    });

    if ($('#upDate').value) form.append('referenceDate', $('#upDate').value);

    setBusy(true);
    try {
        const summary = await api('/api/run/upload', { method: 'POST', body: form });
        await loadRun(summary);
        switchView('overview');
    } catch (e) {
        err.textContent = e.message;
        err.hidden = false;
    } finally {
        setBusy(false);
    }
}

function switchView(name) {
    $$('nav button').forEach((b) => b.classList.toggle('active', b.dataset.view === name));
    $$('.view').forEach((v) => { v.hidden = v.id !== 'view-' + name; });
}

// --------------------------------------------------------------------- init

$$('nav button').forEach((b) => b.addEventListener('click', () => switchView(b.dataset.view)));
$('#btnRunDemo').addEventListener('click', runDemo);
$('#btnRunDemo2').addEventListener('click', runDemo);
$('#btnUpload').addEventListener('click', runUpload);
$('#filterKind').addEventListener('change', renderQueue);
$('#filterCode').addEventListener('change', renderQueue);
$('#btnExportCsv').addEventListener('click', () => {
    if (!state.runId) return;
    window.location = '/api/exceptions.csv?runId=' + encodeURIComponent(state.runId);
});

// If a run already exists (page reloaded after one), show it rather than an empty console.
api('/api/summary')
    .then(loadRun)
    .catch(() => {
        $('#scoreboard').replaceChildren(el('div', { class: 'metric' },
            el('div', { class: 'label', text: 'No run yet' }),
            el('div', { class: 'detail', text: 'Run the demo batch to populate this console.' })));
    });
