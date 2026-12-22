package io.github.sagaraggarwal86.jmeter.bpm.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.sagaraggarwal86.jmeter.bpm.collectors.ConsoleCollector;
import io.github.sagaraggarwal86.jmeter.bpm.collectors.DerivedMetricsCalculator;
import io.github.sagaraggarwal86.jmeter.bpm.collectors.NetworkCollector;
import io.github.sagaraggarwal86.jmeter.bpm.collectors.RuntimeCollector;
import io.github.sagaraggarwal86.jmeter.bpm.collectors.WebVitalsCollector;
import io.github.sagaraggarwal86.jmeter.bpm.config.BpmPropertiesManager;
import io.github.sagaraggarwal86.jmeter.bpm.model.ConsoleResult;
import io.github.sagaraggarwal86.jmeter.bpm.model.DerivedMetrics;
import io.github.sagaraggarwal86.jmeter.bpm.model.NetworkResult;
import io.github.sagaraggarwal86.jmeter.bpm.model.RuntimeResult;
import io.github.sagaraggarwal86.jmeter.bpm.model.WebVitalsResult;
import io.github.sagaraggarwal86.jmeter.bpm.util.ConsoleSanitizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the feasibility of Playwright support without touching a single collector: a snapshot
 * captured from a real Playwright run is replayed through BPM's existing pipeline.
 *
 * <p>The resource is genuine output of the prototype fixture against https://playwright.dev/
 * (Playwright 1.51.0, chromium): 49 resource entries, 36 CDP runtime metrics.</p>
 */
@DisplayName("Playwright snapshot replay")
class PlaywrightSnapshotReplayTest {

    @TempDir
    Path tempDir;

    private PlaywrightSnapshot snapshot;
    private PlaywrightSnapshotExecutor executor;
    private MetricsBuffer buffer;

    @BeforeEach
    void setUp() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/playwright-snapshot.json")) {
            assertNotNull(in, "test resource missing");
            snapshot = new ObjectMapper().readValue(in, PlaywrightSnapshot.class);
        }
        executor = new PlaywrightSnapshotExecutor(snapshot);
        buffer = new MetricsBuffer();
        executor.prefill(buffer);
    }

    @Test
    @DisplayName("a real Playwright snapshot drives all four collectors unchanged")
    void snapshotDrivesAllCollectors() {
        WebVitalsResult vitals = new WebVitalsCollector().collect(executor, buffer);
        NetworkResult network = new NetworkCollector(5).collect(executor, buffer);
        RuntimeResult runtime = new RuntimeCollector().collect(executor, buffer);
        ConsoleResult console = new ConsoleCollector(new ConsoleSanitizer(true)).collect(executor, buffer);

        assertNotNull(vitals);
        assertEquals(172L, vitals.lcp(), "LCP comes straight from the fixture's PerformanceObserver");
        assertTrue(vitals.fcp() != null && vitals.fcp() > 0, "FCP must be captured");
        assertTrue(vitals.ttfb() != null && vitals.ttfb() > 0, "TTFB must be captured");
        assertTrue(vitals.cls() != null && vitals.cls() >= 0, "CLS must be captured");

        assertEquals(49, network.totalRequests(), "every resource-timing entry must be drained");
        assertTrue(network.totalBytes() > 0, "transfer sizes must add up");
        assertFalse(network.slowest().isEmpty(), "slowest-resource ranking must be populated");

        assertTrue(runtime.heapUsed() > 0, "JSHeapUsedSize must come from Performance.getMetrics");
        assertTrue(runtime.domNodes() > 0, "Nodes must come from Performance.getMetrics");

        assertEquals(0, console.errors(), "playwright.dev logs no errors");
    }

    @Test
    @DisplayName("derived metrics and the composite score compute from Playwright data")
    void derivedMetricsComputeFromSnapshot() {
        WebVitalsResult vitals = new WebVitalsCollector().collect(executor, buffer);
        NetworkResult network = new NetworkCollector(5).collect(executor, buffer);
        RuntimeResult runtime = new RuntimeCollector().collect(executor, buffer);
        ConsoleResult console = new ConsoleCollector(new ConsoleSanitizer(true)).collect(executor, buffer);

        BpmPropertiesManager props = new BpmPropertiesManager() {
            @Override
            protected Path resolvePropertiesPath() {
                return tempDir.resolve("bpm-test-pw.properties");
            }

            @Override
            public String getJMeterProperty(String key) {
                return null;
            }
        };
        props.load();

        DerivedMetrics derived = new DerivedMetricsCalculator(props)
            .compute(vitals, network, runtime, console, 594L);

        assertNotNull(derived.performanceScore(), "score must be computed");
        assertTrue(derived.performanceScore() >= 0 && derived.performanceScore() <= 100,
            "score must be a 0-100 value, got " + derived.performanceScore());
        assertNotNull(derived.improvementArea(), "improvement area must be classified");
    }
}
