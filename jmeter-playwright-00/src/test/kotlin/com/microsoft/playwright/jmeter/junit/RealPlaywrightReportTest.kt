package com.microsoft.playwright.jmeter.junit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Parses a JUnit report captured from a real `npx playwright test --reporter junit` run,
 * i.e. the exact command line the sampler builds, to prove the report contract holds.
 */
class RealPlaywrightReportTest {
    @Test
    fun `real playwright junit report deserializes`() {
        val xml = javaClass.getResource("/real_playwright_junit.xml")!!.readText()
        val suites = JUnitDeserializer().deserialize(xml)
        assertEquals(2, suites.tests)
        assertEquals(1, suites.failures)
        assertEquals(1, suites.testsuite.size)
        assertEquals(2, suites.testsuite[0].testcase.size)
        assertEquals("smoke passes", suites.testsuite[0].testcase[0].name)
        assertTrue(suites.testsuite[0].testcase[1].failure.isNotEmpty())
    }

    @Test
    fun `samples carry a label so JMeter reports are readable`() {
        val suites = JUnitDeserializer().deserialize(javaClass.getResource("/real_playwright_junit.xml")!!.readText())
        val suite = com.microsoft.playwright.jmeter.samplers.PlaywrightTestSuiteSampleResult(suites.testsuite[0])
        val case = com.microsoft.playwright.jmeter.samplers.PlaywrightTestCaseSampleResult(
            suites.testsuite[0].testcase[1], suites.testsuite[0])
        assertTrue(suite.sampleLabel.isNotBlank(), "suite sample label must not be blank")
        assertEquals("smoke fails on purpose", case.sampleLabel)
        assertFalse(case.isSuccessful, "a failing Playwright test must map to a failed sample")
    }
}
