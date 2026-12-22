package com.microsoft.playwright.jmeter.bpm

import com.fasterxml.jackson.databind.ObjectMapper
import com.microsoft.playwright.jmeter.junit.JUnitDeserializer
import org.apache.jmeter.threads.JMeterVariables
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.io.File

class BpmMetricsTransportTest {

    private val log = LoggerFactory.getLogger(BpmMetricsTransportTest::class.java)
    private val mapper = ObjectMapper()

    private fun report(vararg testcases: Pair<String, String?>): String {
        val cases = testcases.joinToString("\n") { (name, attachment) ->
            val out = if (attachment == null) "" else
                "<system-out><![CDATA[\n[[ATTACHMENT|$attachment]]\n]]></system-out>"
            """<testcase name="$name" classname="metrics.spec.ts" time="0.6">$out</testcase>"""
        }
        return """<testsuites tests="${testcases.size}">
            <testsuite name="metrics.spec.ts" hostname="chromium" tests="${testcases.size}" failures="0" time="0.6">
            $cases
            </testsuite></testsuites>"""
    }

    private fun snapshotFile(dir: File, relative: String = "test-results/metrics/bpm-metrics-1.json"): File {
        val file = File(dir, relative)
        file.parentFile.mkdirs()
        val resource = javaClass.classLoader.getResource("bpm-snapshot.json")!!
        file.writeBytes(resource.readBytes())
        return file
    }

    @Test
    fun `a run whose specs are not instrumented publishes nothing and says why`(@TempDir dir: File) {
        val vars = JMeterVariables()

        // Two tests, no attachment: exactly what an un-instrumented suite produces.
        val published = BpmMetricsTransport.publish(
            vars, JUnitDeserializer().deserialize(report("has title" to null, "test" to null)), dir, log)

        assertEquals(0, published)
        assertNull(vars.get(BpmMetricsTransport.VARIABLE), "no payload must be left for the listener")
    }

    @Test
    fun `the JUnit model exposes the attachment paths Playwright writes`() {
        val suites = JUnitDeserializer().deserialize(report("get started link" to "test-results/a.json"))
        val case = suites.testsuite[0].testcase[0]
        assertEquals(listOf("test-results/a.json"), BpmMetricsTransport.attachmentPaths(case))
    }

    @Test
    fun `a real Playwright junit report yields the attachment path`() {
        // Captured from `playwright test --reporter junit` on this machine, not hand written.
        val xml = javaClass.classLoader.getResource("real-junit-with-attachments.xml")!!.readText()
        val suites = JUnitDeserializer().deserialize(xml)
        val paths = BpmMetricsTransport.attachmentPaths(suites.testsuite[0].testcase[0])

        assertEquals(1, paths.size)
        assertTrue(paths[0].endsWith(".json"), "attachment path was: ${paths[0]}")
        assertEquals("chromium", suites.testsuite[0].hostname, "project comes from the suite hostname")
    }

    @Test
    fun `publishes one entry per test with its label, project and vitals`(@TempDir dir: File) {
        snapshotFile(dir)
        val suites = JUnitDeserializer().deserialize(
            report("get started link" to "test-results/metrics/bpm-metrics-1.json")
        )
        val vars = JMeterVariables()

        val published = BpmMetricsTransport.publish(vars, suites, dir, log)

        assertEquals(1, published)
        assertNotNull(vars.get(BpmMetricsTransport.VARIABLE))
        val entries = mapper.readTree(vars.get(BpmMetricsTransport.VARIABLE))
        assertEquals(1, entries.size())
        val entry = entries[0]
        assertEquals(BpmMetricsTransport.SCHEMA, entry["schema"].asInt())
        assertEquals("get started link", entry["label"].asText())
        assertEquals("metrics.spec.ts", entry["suite"].asText())
        assertEquals("chromium", entry["project"].asText())
        assertTrue(entry.has("webVitals") && entry.has("runtime") && entry.has("resources") && entry.has("console"))
        // The real snapshot's numbers must survive the trip untouched.
        assertEquals(172.0, entry["webVitals"]["lcp"].asDouble())
        assertEquals(49, entry["resources"].size())
        // time="0.6" in the report must reach BPM as milliseconds, and a passing test as true.
        assertEquals(600L, entry["durationMs"].asLong())
        assertEquals(true, entry["success"].asBoolean())
    }

    @Test
    fun `a failing test is published as failed with the report's duration`(@TempDir dir: File) {
        snapshotFile(dir)
        val xml = """
            <testsuites tests="1"><testsuite name="metrics.spec.ts" hostname="chromium" tests="1" failures="1">
            <testcase name="fails on purpose" classname="metrics.spec.ts" time="2.5">
            <failure type="AssertionError" message="expected 2 to be 1">stack</failure>
            <system-out><![CDATA[[[ATTACHMENT|test-results/metrics/bpm-metrics-1.json]]]]></system-out>
            </testcase></testsuite></testsuites>""".trimIndent()
        val vars = JMeterVariables()

        assertEquals(1, BpmMetricsTransport.publish(vars, JUnitDeserializer().deserialize(xml), dir, log))
        val entry = mapper.readTree(vars.get(BpmMetricsTransport.VARIABLE))[0]
        assertEquals(false, entry["success"].asBoolean(), "a failing test must not be reported as success")
        assertEquals(2500L, entry["durationMs"].asLong())
    }

    @Test
    fun `two tests produce two entries in report order`(@TempDir dir: File) {
        snapshotFile(dir, "test-results/metrics/a.json")
        snapshotFile(dir, "test-results/metrics/b.json")
        val suites = JUnitDeserializer().deserialize(
            report(
                "first" to "test-results/metrics/a.json",
                "second" to "test-results/metrics/b.json"
            )
        )
        val vars = JMeterVariables()

        assertEquals(2, BpmMetricsTransport.publish(vars, suites, dir, log))
        val entries = mapper.readTree(vars.get(BpmMetricsTransport.VARIABLE))
        assertEquals("first", entries[0]["label"].asText())
        assertEquals("second", entries[1]["label"].asText())
    }

    @Test
    fun `a stale payload from the previous iteration never survives`(@TempDir dir: File) {
        val vars = JMeterVariables()
        vars.put(BpmMetricsTransport.VARIABLE, "[{\"label\":\"old run\"}]")
        val suites = JUnitDeserializer().deserialize(report("no metrics" to null))

        assertEquals(0, BpmMetricsTransport.publish(vars, suites, dir, log))
        assertNull(vars.get(BpmMetricsTransport.VARIABLE))
    }

    @Test
    fun `an attachment that is not on disk is skipped without failing the run`(@TempDir dir: File) {
        val suites = JUnitDeserializer().deserialize(report("gone" to "test-results/metrics/missing.json"))
        val vars = JMeterVariables()

        assertEquals(0, BpmMetricsTransport.publish(vars, suites, dir, log))
        assertNull(vars.get(BpmMetricsTransport.VARIABLE))
    }

    @Test
    fun `a json attachment that is not a bpm snapshot is ignored`(@TempDir dir: File) {
        val other = File(dir, "test-results/metrics/screenshot.json")
        other.parentFile.mkdirs()
        other.writeText("{\"kind\":\"screenshot-metadata\"}")
        val suites = JUnitDeserializer().deserialize(
            report("screenshot test" to "test-results/metrics/screenshot.json")
        )
        val vars = JMeterVariables()

        assertEquals(0, BpmMetricsTransport.publish(vars, suites, dir, log))
        assertNull(vars.get(BpmMetricsTransport.VARIABLE))
    }

    @Test
    fun `an attachment printed relative to the config folder is still found from a subfolder`(@TempDir dir: File) {
        // Sampler pointed at .../project/tests; Playwright writes and prints
        // test-results/... relative to .../project (where playwright.config.ts lives).
        File(dir, "playwright.config.ts").writeText("export default {}")
        val tests = File(dir, "tests").apply { mkdirs() }
        snapshotFile(dir, "test-results/metrics/bpm-metrics-1.json")
        val suites = JUnitDeserializer().deserialize(
            report("nested" to "test-results/metrics/bpm-metrics-1.json")
        )
        val vars = JMeterVariables()

        assertEquals(1, BpmMetricsTransport.publish(vars, suites, tests, log))
        assertEquals("nested", mapper.readTree(vars.get(BpmMetricsTransport.VARIABLE))[0]["label"].asText())
    }

    @Test
    fun `absolute attachment paths are read as they are`(@TempDir dir: File) {
        val file = snapshotFile(dir)
        val suites = JUnitDeserializer().deserialize(report("absolute" to file.absolutePath))
        val vars = JMeterVariables()

        assertEquals(1, BpmMetricsTransport.publish(vars, suites, dir, log))
        assertEquals("absolute", mapper.readTree(vars.get(BpmMetricsTransport.VARIABLE))[0]["label"].asText())
    }
}
