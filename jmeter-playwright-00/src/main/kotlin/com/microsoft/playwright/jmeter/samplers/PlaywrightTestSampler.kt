package com.microsoft.playwright.jmeter.samplers

import com.microsoft.playwright.jmeter.bpm.BpmFixtureInstaller
import com.microsoft.playwright.jmeter.bpm.BpmMetricsTransport
import com.microsoft.playwright.jmeter.junit.JUnitDeserializer
import org.apache.jmeter.samplers.AbstractSampler
import org.apache.jmeter.samplers.Entry
import org.apache.jmeter.samplers.SampleResult
import org.apache.jmeter.threads.JMeterContextService
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit


class PlaywrightTestSampler : AbstractSampler() {
    private val log = LoggerFactory.getLogger(PlaywrightTestSampler::class.java)

    var testDirectory: File?
        get() {
            val prop = getPropertyAsString(TEST_DIRECTORY, "")
            return if (prop.isNullOrEmpty()) {
                null
            } else File(prop)
        }
        set(value) {
            if (value == null) {
                setProperty(TEST_DIRECTORY, "")
            } else setProperty(TEST_DIRECTORY, value.toString())
        }

    var extraOptions: String
        get() = getPropertyAsString(EXTRA_OPTIONS, "")
        set(value) {
            setProperty(EXTRA_OPTIONS, value)
        }

    var configFile: File?
        get() {
            val prop = getPropertyAsString(CONFIG_FILE, "")
            return if (prop.isNullOrEmpty()) {
                null
            } else File(prop)
        }
        set(value) {
            if (value == null) {
                setProperty(CONFIG_FILE, "")
            } else setProperty(CONFIG_FILE, value.toString())
        }

    var workerCount: Int
        get() = getPropertyAsInt(WORKER_COUNT, 0)
        set(value) {
            setProperty(WORKER_COUNT, value)
        }

    var repeatEach: Int
        get() = getPropertyAsInt(REPEAT_EACH, 0)
        set(value) {
            setProperty(REPEAT_EACH, value)
        }

    var timeout: Int
        get() = getPropertyAsInt(TIMEOUT, 30000)
        set(value) {
            setProperty(TIMEOUT, value)
        }

    var grep: String
        get() = getPropertyAsString(GREP, "")
        set(value) {
            setProperty(GREP, value)
        }

    var grepInvert: String
        get() = getPropertyAsString(GREP_INVERT, "")
        set(value) {
            setProperty(GREP_INVERT, value)
        }

    /**
     * Browser to run with: `chromium` (default), `firefox`, `webkit`, or `all`.
     *
     * Chrome is the default because a headless load generator almost always has one engine
     * installed, and a config with three projects otherwise fails two thirds of its runs with
     * "Executable doesn't exist".
     */
    var browser: String
        get() = getPropertyAsString(BROWSER, DEFAULT_BROWSER)
        set(value) {
            setProperty(BROWSER, value)
        }

    var project: String
        get() = getPropertyAsString(PROJECT, "")
        set(value) {
            setProperty(PROJECT, value)
        }

    /**
     * Publish browser metrics captured by the BPM fixture to the BPM listener (and install
     * the fixture into the project if it is missing). On by default: without it a BPM
     * listener on the thread has nothing to read.
     */
    var bpmMetrics: Boolean
        get() = getPropertyAsBoolean(BPM_METRICS, true)
        set(value) {
            setProperty(BPM_METRICS, value)
        }

    override fun sample(entry: Entry?): SampleResult {
        val sampleStartTime = System.currentTimeMillis()

        // Clear before anything can fail: a stale payload from the previous iteration
        // would otherwise be re-emitted by the listener as if it described this run.
        if (bpmMetrics) clearBpmVariable()

        // Validate the working directory BEFORE touching npx. A stale, missing or
        // file-shaped path is a configuration error, not a test failure, and must be
        // reported as a readable sampler message instead of a JVM IOException.
        val workingDir = testDirectory
            ?: return failure("No test directory configured",
                "Set 'Test Directory' to the folder that contains playwright.config.ts (or the test files).")
        if (!workingDir.exists())
            return failure("Test directory does not exist: ${workingDir.absolutePath}",
                "The configured test directory does not exist. Fix the path or copy the project to this machine.")
        if (!workingDir.isDirectory)
            return failure("Test directory is not a directory: ${workingDir.absolutePath}",
                "npx cannot be started in a path that is a file. Select the folder, not a test file.")

        // Never let npx silently download a Playwright build: it picks the newest
        // release, which can require a newer Node.js than the machine runs, and the run
        // then dies with 'no report produced' for a reason that has nothing to do with
        // the tests. Resolve the CLI the project actually installed.
        val cli = resolvePlaywrightCli(workingDir)
            ?: return failure(
                "Playwright is not installed in ${workingDir.absolutePath}",
                "No node_modules/.bin/playwright exists in that folder or any parent, and 'playwright' is not on PATH.\n" +
                    "Run `npm install` in the folder that holds package.json, then retry.\n" +
                    "Without a local install, npx downloads the newest Playwright release, which needs Node.js 20+ and produces no report."
            )
        warnAboutUnusedConfig(workingDir)

        // Install the fixture BEFORE the run: an instrumented spec imports it, so it has
        // to exist by the time Playwright loads the specs, not after the tests finished.
        if (bpmMetrics) BpmFixtureInstaller.ensure(BpmFixtureInstaller.projectRoot(workingDir), log)

        val junitXml = try {
            runNpxPlaywrightTest(workingDir, cli, extraOptions)
        } catch (e: PlaywrightLaunchException) {
            return failure("Playwright could not be started: ${e.message}", e.stackTraceToString())
        } catch (e: IOException) {
            return failure("Playwright could not be started: ${e.message}", e.stackTraceToString())
        }
        val sampleEndTime = System.currentTimeMillis()

        val testsuites = try {
            JUnitDeserializer().deserialize(junitXml)
        } catch (e: Exception) {
            return failure("Playwright returned no JUnit XML report",
                "Playwright exited without writing a JUnit report. Output was:\n${junitXml.take(4000)}")
        }
        log.info("Ran ${testsuites.tests} tests in ${testsuites.time} seconds in ${testsuites.name}.")

        // Hand the browser metrics to any listener on this thread before returning: the
        // listener fires for this sampler run, and a JMeter variable set here is visible
        // to it (a SampleResult cannot carry a payload - it is not a TestElement).
        if (bpmMetrics) {
            BpmMetricsTransport.publish(JMeterContextService.getContext().variables, testsuites, workingDir, log)
        }

        if (testsuites.testsuite.size > 1) {
            val sampleResult = PlaywrightTestSampleResult(testsuites, sampleStartTime, sampleEndTime)

            for (suite in testsuites.testsuite) {
                val suiteResult = PlaywrightTestSuiteSampleResult(suite)
                for (case in suite.testcase) {
                    suiteResult.addSubResult(PlaywrightTestCaseSampleResult(case, suite), false)
                }
                sampleResult.addSubResult(suiteResult, false)
            }
            return sampleResult
        } else if (testsuites.testsuite.size == 1) {
            val suiteResult = PlaywrightTestSuiteSampleResult(testsuites.testsuite[0])
            for (case in testsuites.testsuite[0].testcase) {
                suiteResult.addSubResult(PlaywrightTestCaseSampleResult(case, testsuites.testsuite[0]), false)
            }
            return suiteResult
        } else {
            return PlaywrightTestEmptySampleResult(sampleStartTime, sampleEndTime)
        }
    }

    /**
     * Removes the metrics variable so a listener cannot re-read last iteration's payload.
     * Safe to call outside a JMeter thread (unit tests, tooling): there is simply no context.
     */
    private fun clearBpmVariable() {
        try {
            JMeterContextService.getContext().variables?.remove(BpmMetricsTransport.VARIABLE)
        } catch (_: Exception) {
            // no thread context - nothing to clear
        }
    }

    private fun failure(message: String, detail: String): SampleResult {
        log.error(message)
        val result = SampleResult()
        result.sampleLabel = name     // without a label the failure shows up blank in the JTL / Results Tree
        result.sampleStart()          // setStartTime() is protected; sampleStart()/sampleEnd() are the public API
        result.isSuccessful = false
        result.responseCode = "500"
        result.setResponseMessage(message)
        result.setResponseData(detail, "UTF-8")
        result.sampleEnd()
        return result
    }

    /**
     * Whether the config Playwright will load declares `projects`, which decides how a browser
     * filter can be expressed: `--project <name>` when projects exist, `--browser <name>` when
     * they do not (Playwright rejects `--browser` in the first case).
     */
    internal fun configDeclaresProjects(workingDir: File): Boolean {
        val configured = configFile?.takeIf { it.isFile }
        val names = listOf("ts", "mts", "cts", "mjs", "cjs", "js").map { "playwright.config.$it" }
        val config = configured ?: names.map { File(workingDir, it) }.firstOrNull { it.isFile } ?: return false
        if (config.length() > 1_000_000) return false
        return try {
            // `projects:` at the start of a line, or inline as `{ projects: [` — both are common.
            Regex("(^|[\\s,{(])projects\\s*:").containsMatchIn(config.readText())
        } catch (e: Exception) {
            log.warn("Playwright: could not read {} to inspect projects: {}", config.absolutePath, e.message)
            false
        }
    }

    /**
     * Playwright only auto-loads playwright.config.* from the working directory. Pointing the
     * sampler at a subfolder therefore silently drops the project's config (projects, baseURL,
     * reporters), so say so instead of producing inexplicable "wrong" results.
     */
    private fun warnAboutUnusedConfig(workingDir: File) {
        if (configFile != null) return
        val names = listOf("ts", "mts", "mjs", "cjs", "js").map { "playwright.config.$it" }
        if (names.any { File(workingDir, it).isFile }) return
        var dir = workingDir.canonicalFile.parentFile
        while (dir != null) {
            val found = names.map { File(dir, it) }.firstOrNull { it.isFile }
            if (found != null) {
                log.warn(
                    "No Playwright config in ${workingDir.absolutePath}; found ${found.absolutePath} above it. " +
                        "Playwright only loads a config from the working directory, so that config is NOT being used - " +
                        "set 'Playwright Config' to point at it, or set 'Test Directory' to ${dir.absolutePath}."
                )
                return
            }
            dir = dir.parentFile
        }
    }

    /** Runs `<playwright> test` in [workingDir] and returns the JUnit XML written to stdout. */
    private fun runNpxPlaywrightTest(workingDir: File, cli: String, extraOptions: String): String {
        val parts = buildArgs(cli, extraOptions, workingDir)
        log.info("Launching ${parts.joinToString(" ")} in directory ${workingDir.absolutePath}.")

        val process = ProcessBuilder(parts)
            .directory(workingDir)
            .start()

        // Drain stderr on its own thread: reading stdout to EOF while the child is
        // blocked writing to a full stderr pipe deadlocks on large reports.
        val stderr = StringBuilder()
        val drain = Thread {
            try {
                process.errorStream.bufferedReader().forEachLine {
                    if (stderr.length < 200_000) stderr.appendLine(it)
                }
            } catch (_: IOException) {
            }
        }.apply {
            isDaemon = true
            name = "playwright-stderr"
            start()
        }

        val stdout = process.inputStream.bufferedReader().readText()
        val finished = if (timeout > 0) {
            process.waitFor(timeout.toLong() + PROCESS_GRACE_MILLIS, TimeUnit.MILLISECONDS)
        } else {
            process.waitFor()
            true
        }
        if (!finished) {
            process.destroyForcibly()
            throw PlaywrightLaunchException("playwright test did not finish in time")
        }
        drain.join(5_000)

        if (stderr.isNotEmpty()) log.error("npx stderr: ${stderr.toString().take(20_000)}")
        if (stdout.isBlank())
            throw PlaywrightLaunchException(
                "playwright exited with code ${process.exitValue()}, no report produced. stderr: ${stderr.toString().takeLast(4000)}"
            )
        return stdout
    }

    internal fun buildArgs(cli: String, extraOptions: String, workingDir: File): List<String> {
        val parts = mutableListOf(cli, "test", "--reporter", "junit")
        if (workerCount > 0) parts.add("--workers=$workerCount")
        if (repeatEach > 0) parts.add("--repeat-each=$repeatEach")
        if (timeout > 0) parts.add("--timeout=$timeout")
        if (grep.isNotEmpty()) {
            parts.add("--grep")
            parts.add(grep)
        }
        if (grepInvert.isNotEmpty()) {
            parts.add("--grep-invert")
            parts.add(grepInvert)
        }
        val config = configFile
        if (config != null && config.exists()) {
            parts.add("--config=${config.absolutePath}")
        }
        if (project.isNotEmpty()) {
            parts.add("--project")
            parts.add(project)
        } else {
            val selected = browser.trim().lowercase()
            if (selected.isNotEmpty() && selected != "all") {
                // Playwright refuses --browser outright once the config declares projects
                // ("Cannot use --browser option when configuration file defines projects"),
                // so there the project name carries the browser, and a project-less config
                // takes --browser.
                if (configDeclaresProjects(workingDir)) {
                    parts.add("--project")
                    parts.add(selected)
                } else {
                    parts.add("--browser=$selected")
                }
            }
        }
        parts.addAll(splitCommandLine(extraOptions))
        return parts
    }

    companion object {
        private const val TEST_DIRECTORY = "Playwright.testDirectory"
        private const val EXTRA_OPTIONS = "Playwright.extraOptions"
        private const val CONFIG_FILE = "Playwright.configFile"
        private const val WORKER_COUNT = "Playwright.workerCount"
        private const val REPEAT_EACH = "Playwright.repeatEach"
        private const val TIMEOUT = "Playwright.timeout"
        private const val GREP = "Playwright.grep"
        private const val GREP_INVERT = "Playwright.grepInvert"
        private const val PROJECT = "Playwright.project"
        private const val BROWSER = "Playwright.browser"
        private const val BPM_METRICS = "Playwright.bpmMetrics"

        private const val PROCESS_GRACE_MILLIS = 60_000L
        private const val DEFAULT_BROWSER = "chromium"

        internal fun isWindows(): Boolean =
            System.getProperty("os.name").lowercase(Locale.ROOT).startsWith("windows")

        private fun cliName(): String = if (isWindows()) "playwright.cmd" else "playwright"

        /**
         * Finds the Playwright CLI the project installed, walking up from [workingDir] the
         * way npm resolves packages (a sampler often points at `.../project/tests`), then
         * falling back to PATH. Returns null when Playwright is not installed at all.
         */
        internal fun resolvePlaywrightCli(workingDir: File): String? {
            val name = cliName()
            var dir: File? = workingDir.canonicalFile
            while (dir != null) {
                val candidate = File(File(dir, "node_modules${File.separator}.bin"), name)
                if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
                dir = dir.parentFile
            }
            return System.getenv("PATH").orEmpty()
                .split(File.pathSeparator)
                .filter { it.isNotBlank() }
                .map { File(it, name) }
                .firstOrNull { it.isFile && it.canExecute() }
                ?.absolutePath
        }

        /** Splits a free-text CLI option string into argv, honouring single and double quotes. */
        internal fun splitCommandLine(input: String): List<String> {
            val out = mutableListOf<String>()
            val current = StringBuilder()
            var quote: Char? = null
            var started = false
            for (c in input) {
                when {
                    quote != null -> if (c == quote) quote = null else current.append(c)
                    c == '\'' || c == '"' -> {
                        quote = c
                        started = true
                    }
                    c.isWhitespace() -> if (started) {
                        out.add(current.toString())
                        current.setLength(0)
                        started = false
                    }
                    else -> {
                        current.append(c)
                        started = true
                    }
                }
            }
            if (started) out.add(current.toString())
            return out
        }
    }
}

class PlaywrightLaunchException(message: String, cause: Throwable? = null) : Exception(message, cause)
