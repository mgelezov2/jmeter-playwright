package com.microsoft.playwright.jmeter.samplers

import com.microsoft.playwright.jmeter.ui.PlaywrightFileFilter
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Configuration / GUI contract tests for PlaywrightTestSampler.
 *
 * These encode the behaviour the plugin GUI relies on. They fail on the current
 * implementation and pass once the reported defects are fixed.
 */
class SamplerConfigurationTest {

    @Test
    fun `configFile round-trips a configured path`(@TempDir dir: Path) {
        val config = Files.createFile(dir.resolve("playwright.config.ts")).toFile()
        val sampler = PlaywrightTestSampler()
        sampler.configFile = config
        assertEquals(config, sampler.configFile, "a configured file must be returned by the getter")
    }

    @Test
    fun `configFile is null when nothing is configured`() {
        val sampler = PlaywrightTestSampler()
        assertNull(sampler.configFile, "an unset config must be null, not File(\"\")")
    }

    @Test
    fun `testDirectory round-trips a configured directory`(@TempDir dir: Path) {
        val tests = Files.createDirectory(dir.resolve("tests")).toFile()
        val sampler = PlaywrightTestSampler()
        sampler.testDirectory = tests
        assertEquals(tests, sampler.testDirectory)
    }

    @Test
    fun `file filter lets the chooser navigate into directories`(@TempDir dir: Path) {
        val filter = PlaywrightFileFilter()
        val folder = Files.createDirectory(dir.resolve("tests")).toFile()
        val config = Files.createFile(dir.resolve("playwright.config.ts")).toFile()
        val other = Files.createFile(dir.resolve("example.spec.ts")).toFile()

        assertTrue(filter.accept(folder), "rejecting directories makes folders un-navigable in JFileChooser")
        assertTrue(filter.accept(config), "config files must be selectable")
        assertFalse(filter.accept(other), "unrelated files must not be selectable")
        assertFalse(filter.accept(null), "accept(null) must not throw")
    }

    @Test
    fun `sampler fails with a readable message when the directory is missing`(@TempDir dir: Path) {
        val sampler = PlaywrightTestSampler()
        sampler.testDirectory = File(dir.toFile(), "does-not-exist")
        val result = sampler.sample(null)
        assertFalse(result.isSuccessful, "a missing test directory must not be reported as a green sample")
        assertTrue(
            result.responseMessage.contains("does-not-exist", ignoreCase = true),
            "the sample must name the offending path, got: ${result.responseMessage}"
        )
    }

    @Test
    fun `sampler refuses a file where a directory is required`(@TempDir dir: Path) {
        val specFile = Files.createFile(dir.resolve("example.spec.ts")).toFile()
        val sampler = PlaywrightTestSampler()
        sampler.testDirectory = specFile
        val result = sampler.sample(null)
        assertFalse(result.isSuccessful, "a file is not a working directory and must be rejected before npx runs")
        assertTrue(
            result.responseMessage.contains("not a directory", ignoreCase = true),
            "the sample must explain that the path is not a directory, got: ${result.responseMessage}"
        )
    }

    @Test
    fun `resolves the project-local playwright cli from a nested test folder`(@TempDir dir: Path) {
        val bin = Files.createDirectories(dir.resolve("node_modules/.bin")).toFile()
        val name = if (PlaywrightTestSampler.isWindows()) "playwright.cmd" else "playwright"
        val cli = File(bin, name)
        cli.writeText("#!/bin/sh\nexit 0\n")
        assertTrue(cli.setExecutable(true), "fixture must be executable")
        val nested = Files.createDirectories(dir.resolve("tests")).toFile()

        val resolved = PlaywrightTestSampler.resolvePlaywrightCli(nested)

        assertEquals(cli.canonicalPath, resolved?.let { File(it).canonicalPath },
            "the sampler must use the Playwright the project installed, not an npx download")
    }
}
