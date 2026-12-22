package io.github.sagaraggarwal86.jmeter.bpm.core;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * Browser metrics captured from one Playwright test by an in-project fixture and handed to BPM
 * by the Playwright Test Sampler through the {@code BPM_Playwright_Snapshots} variable.
 *
 * <p>Deliberately mirrors the four payloads the collectors already understand, so the whole
 * profiling pipeline (collectors, derived metrics, score, SLA, report) runs unchanged:</p>
 * <ul>
 *   <li>{@code webVitals} — same shape as {@code JsSnippets.COLLECT_WEB_VITALS}</li>
 *   <li>{@code runtime.metrics} — same shape as CDP {@code Performance.getMetrics}</li>
 *   <li>{@code resources} — same shape as {@code JsSnippets.COLLECT_RESOURCE_TIMING} entries</li>
 *   <li>{@code console} — same shape as {@code JsSnippets.DRAIN_CONSOLE_BUFFER} entries</li>
 * </ul>
 *
 * <p>This class carries no reference to the Playwright plugin: the contract is JSON, so BPM
 * stays independently installable and either side can be upgraded alone.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PlaywrightSnapshot(
    @JsonProperty("testId") String testId,
    @JsonProperty("title") String title,
    @JsonProperty("titlePath") List<String> titlePath,
    @JsonProperty("project") String project,
    @JsonProperty("status") String status,
    @JsonProperty("webVitals") WebVitals webVitals,
    @JsonProperty("runtime") Runtime runtime,
    @JsonProperty("resources") List<Map<String, Object>> resources,
    @JsonProperty("console") List<Map<String, Object>> console
) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WebVitals(
        @JsonProperty("lcp") double lcp,
        @JsonProperty("cls") double cls,
        @JsonProperty("fcp") double fcp,
        @JsonProperty("ttfb") double ttfb
    ) {
        /** The map {@code WebVitalsCollector} expects from {@code COLLECT_WEB_VITALS}. */
        public Map<String, Object> asScriptResult() {
            return Map.of("lcp", lcp, "cls", cls, "fcp", fcp, "ttfb", ttfb);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Runtime(@JsonProperty("metrics") List<Map<String, Object>> metrics) {
        /** The {@code {metrics:[{name,value}]}} envelope returned by CDP Performance.getMetrics. */
        public Map<String, Object> asCommandResult() {
            return Map.of("metrics", metrics == null ? List.of() : metrics);
        }
    }

    public List<Map<String, Object>> safeResources() {
        return resources == null ? List.of() : resources;
    }

    public List<Map<String, Object>> safeConsole() {
        return console == null ? List.of() : console;
    }

    public Map<String, Object> safeWebVitals() {
        return webVitals == null
            ? Map.of("lcp", 0.0, "cls", 0.0, "fcp", 0.0, "ttfb", 0.0)
            : webVitals.asScriptResult();
    }

    public Map<String, Object> safeRuntime() {
        return runtime == null ? Map.of("metrics", List.of()) : runtime.asCommandResult();
    }
}
