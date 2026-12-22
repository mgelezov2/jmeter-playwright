package io.github.sagaraggarwal86.jmeter.bpm.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.sagaraggarwal86.jmeter.bpm.util.JsSnippets;

import java.util.List;
import java.util.Map;

/**
 * A {@link CdpCommandExecutor} that answers CDP calls from a captured Playwright snapshot
 * instead of a live browser session.
 *
 * <p>BPM's collectors never touch a browser directly — they only call {@code executeScript} and
 * {@code executeCdpCommand} on this interface. Answering those four calls from a snapshot
 * therefore makes every existing collector, the derived-metrics calculator, the scoring model,
 * the SLA table and the HTML report work for Playwright without modification.</p>
 *
 * <p>Playwright runs its browser in a Node.js process owned by {@code npx playwright test}; the
 * page is reachable only over {@code --remote-debugging-pipe}, so there is no session to borrow.
 * The snapshot is the only thing that crosses that process boundary.</p>
 */
public final class PlaywrightSnapshotExecutor implements CdpCommandExecutor {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PlaywrightSnapshot snapshot;
    private final String resourcesJson;

    public PlaywrightSnapshotExecutor(PlaywrightSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        this.snapshot = snapshot;
        try {
            this.resourcesJson = MAPPER.writeValueAsString(Map.of("resources", snapshot.safeResources()));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot serialise snapshot resources", e);
        }
    }

    public PlaywrightSnapshot snapshot() {
        return snapshot;
    }

    @Override
    public Object executeScript(String script) {
        if (JsSnippets.COLLECT_WEB_VITALS.equals(script)) {
            return snapshot.safeWebVitals();
        }
        if (JsSnippets.COLLECT_RESOURCE_TIMING.equals(script)) {
            return resourcesJson;
        }
        if (JsSnippets.DRAIN_CONSOLE_BUFFER.equals(script)) {
            return snapshot.safeConsole();
        }
        if (JsSnippets.CHECK_OBSERVERS_PRESENT.equals(script) || JsSnippets.SET_OBSERVER_MARKER.equals(script)) {
            // The fixture installed its observers before the page loaded.
            return true;
        }
        // INJECT_OBSERVERS / REINJECT_OBSERVERS / SET_RESOURCE_BUFFER_SIZE: nothing to do.
        return null;
    }

    @Override
    public Map<String, Object> executeCdpCommand(String method, Map<String, Object> params) {
        if (JsSnippets.CDP_METHOD_PERFORMANCE_GET_METRICS.equals(method)) {
            return snapshot.safeRuntime();
        }
        return Map.of();
    }

    @Override
    public void enableDomain(String domain) {
        // Domains were enabled by the fixture inside the Playwright process.
    }

    @Override
    public void close() {
        // Nothing to release.
    }

    /** Fills a buffer from the snapshot so NetworkCollector/ConsoleCollector see the events. */
    public void prefill(MetricsBuffer buffer) {
        for (Map<String, Object> resource : snapshot.safeResources()) {
            buffer.addNetworkResponse(resource);
        }
        for (Map<String, Object> entry : snapshot.safeConsole()) {
            buffer.addConsoleMessage(
                String.valueOf(entry.getOrDefault("level", "info")),
                String.valueOf(entry.getOrDefault("text", "")));
        }
    }

    /** Convenience for callers that only want the raw records. */
    public List<Map<String, Object>> resources() {
        return snapshot.safeResources();
    }
}
