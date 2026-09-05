package com.recon.web;

import com.recon.ai.model.ExceptionCase;
import com.recon.engine.ReconRun;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Holds finished runs in memory so the UI can page through a run's exception queue and open
 * individual cases without re-reconciling on every request.
 *
 * <p>Deliberately not a database. A run is a pure function of its three input files and the
 * reference date, so nothing here is a source of truth that could disagree with the engine —
 * losing the cache on restart costs one re-run, not any data. Adding persistence would mean
 * schema migration and a second definition of a reconciliation result, for no gain to what this
 * demo is measured on.
 *
 * <p>Bounded to {@value #MAX_RUNS} runs, evicting oldest-first. A demo that ran unbounded and
 * held every 1000-record run in a heap would eventually fall over in front of an audience, which
 * is a poor way to discover you needed a cap.
 *
 * <p>Thread-safe: Boot serves requests on a pool, so the map is concurrent and eviction order is
 * guarded by the deque's own lock. Runs themselves are immutable records over immutable reports,
 * so once stored they need no further synchronisation.
 */
@Component
public class ReconRunStore {

    /** Enough to compare a couple of runs side by side; small enough to stay bounded. */
    private static final int MAX_RUNS = 8;

    private final Map<String, ReconRun> runs = new ConcurrentHashMap<>();
    private final Map<String, Map<String, ExceptionCase>> casesByRun = new ConcurrentHashMap<>();
    private final Deque<String> order = new ArrayDeque<>();
    private final AtomicInteger sequence = new AtomicInteger();

    private volatile String latestRunId;

    /**
     * Next run id. Sequential and human-readable ({@code run-1}) rather than a UUID, because
     * these end up in URLs a presenter may have to read aloud.
     */
    public String nextRunId() {
        return "run-" + sequence.incrementAndGet();
    }

    public void put(ReconRun run) {
        Map<String, ExceptionCase> index = new LinkedHashMap<>();
        for (ExceptionCase c : run.cases()) {
            index.put(c.getCaseId(), c);
        }
        runs.put(run.runId(), run);
        casesByRun.put(run.runId(), index);
        latestRunId = run.runId();

        synchronized (order) {
            order.addLast(run.runId());
            while (order.size() > MAX_RUNS) {
                String evicted = order.removeFirst();
                runs.remove(evicted);
                casesByRun.remove(evicted);
            }
        }
    }

    /**
     * Look up a run. A blank or {@code "latest"} id resolves to the most recent run, so the UI
     * can deep-link to the current state without threading an id through every view.
     */
    public Optional<ReconRun> find(String runId) {
        String id = (runId == null || runId.isBlank() || "latest".equals(runId)) ? latestRunId : runId;
        return id == null ? Optional.empty() : Optional.ofNullable(runs.get(id));
    }

    public Optional<ExceptionCase> findCase(String runId, String caseId) {
        return find(runId)
                .map(ReconRun::runId)
                .map(casesByRun::get)
                .map(index -> index.get(caseId));
    }

    public Optional<ReconRun> latest() {
        return find(null);
    }

    public List<String> runIds() {
        synchronized (order) {
            return List.copyOf(order);
        }
    }
}
