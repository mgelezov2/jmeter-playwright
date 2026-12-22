package com.microsoft.playwright.jmeter.bpm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.io.File

class BpmFixtureInstallerTest {

    private val log = LoggerFactory.getLogger(BpmFixtureInstallerTest::class.java)

    @Test
    fun `the fixture lands at the project root even when the sampler points at a subfolder`(@TempDir dir: File) {
        val tests = File(dir, "tests").apply { mkdirs() }
        File(dir, "playwright.config.ts").writeText("export default {}")

        assertEquals(dir.canonicalFile, BpmFixtureInstaller.projectRoot(tests))
        assertEquals(dir.canonicalFile, BpmFixtureInstaller.ensure(BpmFixtureInstaller.projectRoot(tests), log)!!.parentFile.canonicalFile)
    }

    @Test
    fun `a folder with no project markers is used as it is`(@TempDir dir: File) {
        assertEquals(dir.canonicalFile, BpmFixtureInstaller.projectRoot(dir))
    }

    @Test
    fun `the fixture template is packaged in the jar`() {
        val template = BpmFixtureInstaller.template()
        assertNotNull(template)
        assertTrue(template!!.contains(BpmFixtureInstaller.MARKER))
    }

    @Test
    fun `installs the fixture into the project folder`(@TempDir dir: File) {
        val installed = BpmFixtureInstaller.ensure(dir, log)

        assertNotNull(installed)
        assertEquals(File(dir, BpmFixtureInstaller.FILE_NAME), installed)
        assertTrue(installed!!.isFile)
        assertEquals(BpmFixtureInstaller.template(), installed.readText())
    }

    @Test
    fun `an up to date fixture is not rewritten`(@TempDir dir: File) {
        val installed = BpmFixtureInstaller.ensure(dir, log)!!
        installed.setLastModified(1_000_000_000_000L)
        val stamp = installed.lastModified()

        BpmFixtureInstaller.ensure(dir, log)

        assertEquals(stamp, installed.lastModified(), "ensure() rewrote a fixture that was already current")
    }

    @Test
    fun `a file the plugin did not generate is never overwritten`(@TempDir dir: File) {
        val foreign = File(dir, BpmFixtureInstaller.FILE_NAME)
        foreign.writeText("// hand written by the team\n")

        val result = BpmFixtureInstaller.ensure(dir, log)

        assertNull(result)
        assertEquals("// hand written by the team\n", foreign.readText())
    }

    @Test
    fun `the shipped fixture captures on failure and keeps playwright exports`() {
        val template = BpmFixtureInstaller.template()!!

        assertTrue(template.contains("finally"), "capture must run in a finally block so failing tests are profiled")
        assertTrue(template.contains("testInfo.attach"), "the snapshot is delivered as a JUnit attachment")
        assertTrue(template.contains("export * from '@playwright/test'"), "specs must keep every other playwright export")
        assertTrue(template.contains("export const test"), "specs import the extended test")
        assertTrue(template.contains("newCDPSession"), "runtime metrics come from CDP")
        assertFalse(template.contains("TODO"), "ship a finished fixture, not a sketch")
    }
}
