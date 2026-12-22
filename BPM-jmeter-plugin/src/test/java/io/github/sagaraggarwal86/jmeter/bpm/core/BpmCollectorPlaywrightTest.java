package io.github.sagaraggarwal86.jmeter.bpm.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.sagaraggarwal86.jmeter.bpm.config.BpmPropertiesManager;
import io.github.sagaraggarwal86.jmeter.bpm.model.BpmResult;
import io.github.sagaraggarwal86.jmeter.bpm.util.BpmConstants;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.threads.JMeterVariables;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One Playwright sampler run covers a whole test file, so BPM must emit one row per test from
 * a single {@code sampleOccurred()} event. These tests drive that path through the real
 * collectors using the same snapshot the fixture produces.
 */
@DisplayName("Playwright payload → BPM rows")
class BpmCollectorPlaywrightTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();
    private BpmCollector collector;
    private JMeterVariables vars;
    private SampleResult sample;
    private JsonNode snapshot;

    @BeforeEach
    void setUp() throws Exception {
        BpmPropertiesManager props = new BpmPropertiesManager() {
            @Override
            protected Path resolvePropertiesPath() {
                return tempDir.resolve("bpm-collector-pw.properties");
            }

            @Override
            public String getJMeterProperty(String key) {
                return null;
            }
        };
        props.load();
        collector = BpmCollector.acquire(props);

        try (InputStream in = getClass().getResourceAsStream("/playwright-snapshot.json")) {
            assertNotNull(in, "snapshot test resource missing");
            snapshot = mapper.readTree(in);
        }

        vars = new JMeterVariables();
        sample = new SampleResult();
        sample.setSampleLabel("Playwright test run");
        sample.setStampAndTime(System.currentTimeMillis(), 5000L);
        sample.setSuccessful(true);
    }

    @AfterEach
    void tearDown() {
        BpmCollector.release();
    }

    private ObjectNode entry(String label, String project, long durationMs, boolean success, int schema)
            throws Exception {
        ObjectNode node = mapper.createObjectNode();
        node.put("schema", schema);
        node.put("label", label);
        node.put("project", project);
        node.put("durationMs", durationMs);
        node.put("success", success);
        node.set("webVitals", snapshot.get("webVitals"));
        node.set("runtime", snapshot.get("runtime"));
        node.set("resources", snapshot.get("resources"));
        node.set("console", snapshot.get("console"));
        return node;
    }

    private void publish(ObjectNode... entries) throws Exception {
        var array = mapper.createArrayNode();
        for (ObjectNode entry : entries) {
            array.add(entry);
        }
        vars.put(BpmConstants.VAR_PLAYWRIGHT_SNAPSHOTS, mapper.writeValueAsString(array));
    }

    @Test
    @DisplayName("one sampler event yields one BPM row per Playwright test")
    void oneRowPerTest() throws Exception {
        publish(
            entry("get started link", "chromium", 1200L, true, BpmConstants.PLAYWRIGHT_SCHEMA),
            entry("fails on purpose", "chromium", 800L, false, BpmConstants.PLAYWRIGHT_SCHEMA));

        List<BpmResult> results = collector.collectAllIfNeeded(vars, sample);

        assertEquals(2, results.size());
        assertEquals("get started link", results.get(0).samplerLabel());
        assertEquals("fails on purpose", results.get(1).samplerLabel());
        assertEquals(1200L, results.get(0).samplerDuration(), "duration comes from the report, per test");
        assertEquals(800L, results.get(1).samplerDuration());
        assertTrue(results.get(0).samplerSuccess());
        assertFalse(results.get(1).samplerSuccess(), "a failing test must be reported as failed");

        BpmResult first = results.get(0);
        assertNotNull(first.webVitals(), "web vitals tier must be populated");
        assertEquals(172L, first.webVitals().lcp(), "LCP must survive the JSON hop");
        assertNotNull(first.network(), "network tier must be populated");
        assertEquals(49, first.network().totalRequests());
        assertNotNull(first.runtime(), "runtime tier must come from the CDP metrics");
        assertNotNull(first.derived(), "derived metrics and score must be computed");
        assertNotNull(first.derived().performanceScore());
        assertEquals(1, first.iterationNumber(), "both rows belong to the same iteration");
        assertEquals(1, results.get(1).iterationNumber());
    }

    @Test
    @DisplayName("a second listener reuses the first collection pass")
    void payloadIsCollectedOncePerSample() throws Exception {
        publish(entry("only test", "chromium", 500L, true, BpmConstants.PLAYWRIGHT_SCHEMA));

        List<BpmResult> first = collector.collectAllIfNeeded(vars, sample);
        List<BpmResult> second = collector.collectAllIfNeeded(vars, sample);

        assertEquals(1, first.size());
        assertSame(first, second, "the cached list must be reused, not rebuilt");
    }

    @Test
    @DisplayName("a newer schema is ignored instead of being mis-read")
    void unknownSchemaIsRejected() throws Exception {
        publish(entry("future test", "chromium", 500L, true, BpmConstants.PLAYWRIGHT_SCHEMA + 1));

        assertTrue(collector.collectAllIfNeeded(vars, sample).isEmpty());
    }

    @Test
    @DisplayName("a broken payload cannot break the listener")
    void invalidJsonYieldsNoRows() {
        vars.put(BpmConstants.VAR_PLAYWRIGHT_SNAPSHOTS, "{\"not\":\"an array\"");

        assertTrue(collector.collectAllIfNeeded(vars, sample).isEmpty());
    }

    @Test
    @DisplayName("tests that share a name across projects stay distinguishable")
    void multipleProjectsDisambiguateLabels() throws Exception {
        publish(
            entry("checkout", "chromium", 500L, true, BpmConstants.PLAYWRIGHT_SCHEMA),
            entry("checkout", "firefox", 600L, true, BpmConstants.PLAYWRIGHT_SCHEMA));

        List<BpmResult> results = collector.collectAllIfNeeded(vars, sample);

        assertEquals("checkout [chromium]", results.get(0).samplerLabel());
        assertEquals("checkout [firefox]", results.get(1).samplerLabel());
    }

    @Test
    @DisplayName("without a payload the WebDriver path is untouched")
    void noPayloadFallsBackToWebDriverPath() {
        assertTrue(collector.collectAllIfNeeded(vars, sample).isEmpty(),
            "no browser and no payload means no rows, and no exception");
    }
}
