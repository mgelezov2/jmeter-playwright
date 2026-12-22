package com.microsoft.playwright.jmeter.samplers

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Which engine a run actually executes.
 *
 * A config that declares projects makes Playwright reject `--browser` outright:
 *   Error: Cannot use --browser option when configuration file defines projects.
 * So the browser filter has to be expressed as `--project <name>` there, and as
 * `--browser <name>` only for a project-less config. Getting this wrong is invisible in a
 * smoke test and shows up as `Executable doesn't exist .../firefox-1475/firefox` at run time.
 */
class CommandArgumentsTest {

    private fun args(browser: String, dir: Path, project: String = "") =
        PlaywrightTestSampler().apply {
            this.browser = browser
            this.project = project
        }.buildArgs("playwright", "", dir.toFile())

    @Test
    fun `a config with projects is filtered by project name`(@TempDir dir: Path) {
        Files.writeString(
            dir.resolve("playwright.config.ts"),
            """
            export default defineConfig({
              projects: [
                { name: 'chromium', use: { ...devices['Desktop Chrome'] } },
                { name: 'firefox', use: { ...devices['Desktop Firefox'] } },
              ],
            });
            """.trimIndent()
        )

        val args = args("chromium", dir)
        assertTrue(args.containsAll(listOf("--project", "chromium")), "expected --project chromium, got $args")
        assertFalse(args.any { it.startsWith("--browser") }, "--browser is illegal with projects: $args")
    }

    @Test
    fun `a config without projects takes the browser flag`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("playwright.config.ts"), "export default defineConfig({ testDir: './tests' });")

        val args = args("firefox", dir)
        assertTrue(args.contains("--browser=firefox"), "expected --browser=firefox, got $args")
        assertFalse(args.contains("--project"), "no project filtering is possible here: $args")
    }

    @Test
    fun `no config at all takes the browser flag`(@TempDir dir: Path) {
        val args = args("webkit", dir)
        assertTrue(args.contains("--browser=webkit"), "expected --browser=webkit, got $args")
    }

    @Test
    fun `all means every project, exactly as before`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("playwright.config.ts"), "export default defineConfig({ projects: [{ name: 'chromium' }] });")

        val args = args("all", dir)
        assertFalse(args.any { it.startsWith("--browser") || it == "--project" }, "expected no engine filter: $args")
    }

    @Test
    fun `an explicit project name wins over the browser setting`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("playwright.config.ts"), "export default defineConfig({ projects: [{ name: 'Desktop Chrome' }] });")

        val args = args("chromium", dir, project = "Desktop Chrome")
        assertEquals("Desktop Chrome", args[args.indexOf("--project") + 1], "the explicit project must be used: $args")
        assertFalse(args.any { it.startsWith("--browser") }, "the explicit project already fixes the engine: $args")
    }

    @Test
    fun `chromium is the default so an unset sampler never runs firefox`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("playwright.config.ts"), "export default defineConfig({ projects: [{ name: 'chromium' }] });")

        assertEquals("chromium", PlaywrightTestSampler().browser, "default browser")
        assertTrue(PlaywrightTestSampler().buildArgs("playwright", "", dir.toFile()).contains("chromium"))
    }

    @Test
    fun `the config is found through the configured path even when it is not in the folder`(@TempDir dir: Path) {
        val configDir = Files.createDirectories(dir.resolve("cfg"))
        val config = Files.writeString(configDir.resolve("custom.config.ts"), "export default defineConfig({ projects: [{ name: 'chromium' }] });")
        val work = Files.createDirectories(dir.resolve("tests")).toFile()

        val sampler = PlaywrightTestSampler().apply {
            browser = "chromium"
            configFile = config.toFile()
        }
        val args = sampler.buildArgs("playwright", "", work)
        assertTrue(args.containsAll(listOf("--project", "chromium")), "expected --project chromium, got $args")
    }
}
