package com.microsoft.playwright.jmeter.bpm

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.microsoft.playwright.jmeter.junit.testcase
import com.microsoft.playwright.jmeter.junit.testsuites
import org.apache.jmeter.threads.JMeterVariables
import org.slf4j.Logger
import java.io.File

/**
 * Carries browser metrics captured by the Playwright fixture from the sampler to any
 * listener running on the same JMeter thread.
 *
 * The hand-off is deliberately a JMeter variable holding JSON: the consumer (BPM, or
 * anything else) stays independent of this plugin and of Playwright. A SampleResult
 * cannot carry the payload itself - in JMeter 5.6.3 SampleResult is not a TestElement,
 * so setProperty() does not exist on it.
 */
object BpmMetricsTransport {

    /** Name of the JMeter variable the sampler publishes and the listener reads. */
    const val VARIABLE = "BPM_Playwright_Snapshots"

    /** Contract version. Consumers must reject payloads they do not understand. */
    const val SCHEMA = 1

    /** Playwright writes one line per attachment into the testcase's system-out. */
    private val ATTACHMENT = Regex("""\[\[ATTACHMENT\|([^\]\r\n]+)]]""")

    private val mapper = ObjectMapper()

    /** Warn above this size: a JMeter variable is heap, and a large suite multiplies it. */
    private const val LARGE_PAYLOAD_BYTES = 8 * 1024 * 1024

    /** Attachment paths advertised by one testcase, in report order. */
    fun attachmentPaths(case: testcase): List<String> =
        case.systemOut.flatMap { out ->
            ATTACHMENT.findAll(out.content).map { it.groupValues[1].trim() }.toList()
        }

    /**
     * Publishes one JSON entry per test that produced a BPM snapshot and returns how many
     * were published. Always clears the variable first so a run without metrics cannot
     * leave a previous iteration's payload behind for the listener to re-emit.
     */
    fun publish(vars: JMeterVariables?, suites: testsuites, workingDir: File, log: Logger): Int {
        vars?.remove(VARIABLE)

        // Playwright prints attachment paths relative to the folder the config lives in
        // (where outputDir is resolved), which is not the working directory when the
        // sampler points at a subfolder such as .../project/tests. Try both.
        val bases = listOf(workingDir.canonicalFile, BpmFixtureInstaller.projectRoot(workingDir))

        val entries = ArrayNode(mapper.nodeFactory)
        var skipped = 0
        var cases = 0
        var uninstrumented = 0

        for (suite in suites.testsuite) {
            for (case in suite.testcase) {
                cases++
                var instrumented = false
                for (raw in attachmentPaths(case)) {
                    val file = resolve(raw, bases)
                    if (file == null) {
                        skipped++
                        log.warn("BPM: attachment listed by Playwright is not readable, ignoring it: $raw")
                        continue
                    }
                    val snapshot = try {
                        mapper.readTree(file)
                    } catch (e: Exception) {
                        skipped++
                        log.warn("BPM: attachment is not valid JSON, ignoring it: ${file.path} (${e.message})")
                        continue
                    }
                    if (!isBpmSnapshot(snapshot)) continue // e.g. a screenshot or trace attachment
                    entries.add(entry(snapshot, case, suite.name, suite.hostname, raw))
                    instrumented = true
                }
                if (!instrumented) uninstrumented++
            }
        }

        if (skipped > 0) log.warn("BPM: $skipped attachment(s) could not be read.")

        if (entries.isEmpty()) {
            // Silence here is the worst possible outcome: a sampler run with no metrics looks
            // exactly like a BPM listener that is broken. Say what is actually missing.
            if (cases > 0) {
                log.warn(
                    "BPM: none of the $cases test(s) in this run produced browser metrics, so BPM " +
                        "will show no rows. A spec produces metrics only when it imports the " +
                        "generated bpm.fixture instead of '@playwright/test' - and a test that " +
                        "fails before the page loads has nothing to profile."
                )
            }
            return 0
        }
        if (uninstrumented > 0) {
            log.warn(
                "BPM: $uninstrumented of $cases test(s) produced no browser metrics (spec not " +
                    "instrumented, or the test failed before the page was profiled); they will " +
                    "be missing from BPM."
            )
        }

        val json = mapper.writeValueAsString(entries)
        if (json.length > LARGE_PAYLOAD_BYTES) {
            log.warn(
                "BPM: metrics payload is ${json.length / 1024} KiB. Large suites should switch to " +
                    "file transport - a payload this size is copied per sampler event."
            )
        }
        vars?.put(VARIABLE, json)
        log.info("BPM: published ${entries.size()} snapshot(s) in variable $VARIABLE.")
        return entries.size()
    }

    /** True when the JSON looks like a fixture record rather than some other attachment. */
    fun isBpmSnapshot(node: JsonNode): Boolean =
        node.isObject && (node.has("webVitals") || node.has("runtime") || node.has("resources") || node.has("console"))

    /**
     * One entry = one test. The label is the test name from the report, and `project` comes
     * from the suite's hostname (Playwright stamps the project there). Consumers must NOT
     * correlate on a JMeter sample label: addSubResult() rewrites child labels to
     * "parent-index" unless it is called with rename=false.
     */
    private fun entry(
        snapshot: JsonNode,
        case: testcase,
        suiteName: String,
        project: String,
        attachment: String
    ): ObjectNode {
        val node = mapper.createObjectNode()
        node.put("schema", SCHEMA)
        node.put("label", case.name)
        node.put("classname", case.classname)
        node.put("suite", suiteName)
        node.put("project", project)
        node.put("attachment", attachment)
        // BPM needs a duration for its own scoring and trend lines; the report is the only
        // place that knows how long one test took (the sampler only knows the whole run).
        node.put("durationMs", Math.round(case.time * 1000.0))
        // Success comes from the report, not from the fixture: a test that fails in an
        // assertion still produces a snapshot, and BPM must show it as failed.
        node.put("success", case.failure.isEmpty() && case.error.isEmpty() && case.skipped == 0)
        for (field in listOf("webVitals", "runtime", "resources", "console", "titlePath", "title", "testId", "status")) {
            val child = snapshot.get(field)
            if (child != null && !child.isNull) node.set<JsonNode>(field, child)
        }
        return node
    }

    /**
     * Resolves a report-relative attachment path against the working directory first, then
     * the project root: Playwright resolves outputDir from the config file, so the path it
     * prints is relative to that folder even when the process ran somewhere else.
     */
    fun resolve(path: String, bases: List<File>): File? {
        val candidate = File(path)
        if (candidate.isAbsolute) return candidate.canonicalFile.takeIf { it.isFile }
        for (base in bases) {
            try {
                val resolved = File(base, path).canonicalFile
                if (resolved.isFile) return resolved
            } catch (_: Exception) {
                // unreadable base - try the next one
            }
        }
        return null
    }
}
