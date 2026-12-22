# Fix proposal — Playwright Test Sampler: *"cannot run npx"* + empty directory listing

**Repository:** `/home/***/git/jmeter-playwright-00` (fork of tonybaloney/jmeter-playwright)
**Base commit:** `8bd12bc` ("fix test dir value"), version `0.4.2`, working tree clean
**Environment:** Linux, JDK 17.0.21.1, Node v18.19.1, `npx` 9.2.0 (verified on PATH)
**Author:** Hermes agent - Pal Palych · **Date:** 2026-12-09

---

## 1. Summary

`npx` is **not** the problem. The message you quoted is produced by the JVM, not by npx —
it is the `IOException` thrown by `Runtime.exec(args, env, workingDir)` when the *working
directory* handed to it is not a directory:

```
Cannot run program "npx" (in directory "/path/to/tests/example.spec.ts"): error=20, Not a directory
Cannot run program "npx" (in directory "/path/to/missing"):           error=2, No such file or directory
```

Both strings were reproduced on this host (see `evidence/probe-process-launch.txt`).
In other words: Java never gets as far as starting `npx`, so no amount of Node/npm
reinstallation can fix it — the sampler is passing an invalid path.

The two reported symptoms come from two distinct causes, and four further defects were
found while tracing them — **six in total**, all inside the plugin:

| # | Defect | File : line (base commit) |
|---|--------|---------------------------|
| D1 | `configFile` getter is inverted — a configured config file is returned as `null`, and an unset one as `File("")` | `PlaywrightTestSampler.kt:38-49` |
| D2 | Test Directory / Config pickers are **embedded** `JFileChooser`s with control buttons hidden: navigating clears the selection, so nothing is ever stored | `PlaywrightTestSamplerGUI.kt:12-13, 32-51` |
| D3 | `PlaywrightFileFilter` rejects **directories** (and NPEs on `null`) — a filter that rejects folders hides them and makes the chooser un-navigable | `PlaywrightFileFilter.kt:6-10` |
| D4 | No validation before `exec`, and the `IOException` is **swallowed** — the run then crashes in the XML parser instead of reporting the real error | `PlaywrightTestSampler.kt:87-98, 154-158` |
| D5 | stdout is read to EOF, then stderr: pipe deadlock on large reports; no `waitFor`, no exit-code check | `PlaywrightTestSampler.kt:93-94` |
| D6 | `extraOptions` is passed as a **single argv token** (`"--headed --debug"` → one argument) | `PlaywrightTestSampler.kt:150-151` |

A fix for all six is implemented, compiled and unit-tested in a scratch copy; the full
diff is in `evidence/proposed-fix.patch`. **No file in your repository has been modified.**

---

## 2. Symptom 1 — *the directory is listed, but files inside of the directory are not*

The Test Directory picker is an inline `JFileChooser` configured as:

```kotlin
testDirectory.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY   // GUI:38
testDirectory.controlButtonsAreShown = false                       // GUI:39
```

`DIRECTORIES_ONLY` does exactly what it says: the file list contains **only directories**.
Measured on this host with a folder holding `example.spec.ts`, `playwright.config.ts` and
`subdir/` (`evidence/probe-chooser-listing.txt`):

```
[A] DIRECTORIES_ONLY, listing of tests/ = [subdir/]          ← the two files are not shown at all
[A] selectedFile after navigating        = null
```

So "the directory is listed, files inside are not" is not a rendering bug — it is the
selection mode. And because the control buttons are hidden, the *only* thing that can
commit a value is a selection event, which Swing discards when you enter a folder:

```
[B] DIRECTORIES_ONLY after entering subdir → selectedFile = null
[D] plugin would therefore store testDirectory = "" → 'No test directory supplied'
```

That last line is exactly what your own JMeter log recorded on the failed run
(`evidence/jmeter-run-2026-12-06.log`, line 507-509):

```
ERROR o.a.j.t.JMeterThread: Error while processing sampler: 'Playwright Test Sampler'.
java.lang.Exception: No test directory supplied
    at ...PlaywrightTestSampler.sample(PlaywrightTestSampler.kt:90)
```

The Config picker has the mirror-image problem. Its filter rejects directories
(`accept(dir)` → `false`, measured), and `JFileChooser` builds its listing **from the
filter**, so folders disappear:

```
[B] FILES_ONLY+filter, listing of root/  = []                 ← the tests/ folder is invisible
[B] FILES_ONLY+filter, listing of tests/ = [playwright.config.ts]
```

i.e. from the project root you cannot click into `tests/` at all.

---

## 3. Symptom 2 — *"cannot run npx on directory"*

Two ways the sampler ends up feeding a bad path to `exec`:

1. **A file path where a folder is required.** `JFileChooser.setSelectedFile()` does not
   validate the value against the selection mode, so a `.jmx` that carries a file path
   (hand-edited, produced by an older build, or copied from another machine) round-trips
   through the GUI unchanged and is written straight back:
   ```
   [1] setSelectedFile(file) in DIRECTORIES_ONLY → getSelectedFile() = .../example.spec.ts   (isDirectory=false)
   ```
   The sampler then runs `Runtime.exec(..., workingDir = example.spec.ts)` →
   `error=20, Not a directory`. **This is your message.**
2. **A stale path.** The repo's own example plan carries
   `/Users/anthonyshaw/projects/contosotraders-cloudtesting/...`; on this host that is
   `error=2, No such file or directory` — same message shape.

Either way the exception is caught, logged, and discarded (`PlaywrightTestSampler.kt:155-158`),
so the process handle stays `null`, stdout is `""`, and the sampler dies a few lines later in
`JUnitDeserializer` with `JsonParseException: Unexpected EOF in prolog` — which is why the
real cause never reaches the Results Tree.

---

## 4. Defects and proposed fixes

### D1 — inverted `configFile` getter  (`PlaywrightTestSampler.kt:38-49`)

```kotlin
return if (prop.isNullOrEmpty()) {
    File(prop)        // empty property -> File("")   (exists() == false)
} else null           // configured       -> null    <-- always null
```

Consequence: `if (configFile != null && configFile!!.exists())` (line 142) is **never**
true; `--config=` is never passed, so a config selected in the GUI is silently ignored and
Playwright falls back to whatever it auto-discovers in the working directory.

```kotlin
get() {
    val prop = getPropertyAsString(CONFIG_FILE, "")
    return if (prop.isNullOrEmpty()) null else File(prop)
}
```
Same shape as the `testDirectory` getter that was already corrected in `8bd12bc`.

### D2 — replace the embedded choosers with text field + *Browse…*  (`PlaywrightTestSamplerGUI.kt`)

An inline `JFileChooser` inside a sampler panel is the wrong control: it owns navigation,
clears the selection on every directory change, and hides its Approve button. Replace it
with an editable text field (path visible and pasteable, which also fixes the "files inside
not listed" confusion) and a modal chooser that only commits on `APPROVE_OPTION`:

```kotlin
private fun pathPanel(label: String, field: JTextField, mode: Int, filter: FileFilter?, title: String): JPanel {
    val panel = JPanel(BorderLayout(5, 0))
    panel.add(JLabel(label), BorderLayout.WEST)
    val row = JPanel(BorderLayout(5, 0))
    row.add(field, BorderLayout.CENTER)
    val browse = JButton("Browse...")
    browse.addActionListener { choose(field, mode, filter, title) }
    row.add(browse, BorderLayout.EAST)
    panel.add(row, BorderLayout.CENTER)
    return panel
}

private fun choose(field: JTextField, mode: Int, filter: FileFilter?, title: String) {
    val chooser = JFileChooser()
    chooser.dialogTitle = title
    chooser.fileSelectionMode = mode
    if (filter != null) chooser.fileFilter = filter
    val current = field.text.trim()
    if (current.isNotEmpty()) {
        val file = File(current)
        chooser.currentDirectory = if (file.isDirectory) file else file.parentFile
        if (!file.isDirectory) chooser.selectedFile = file
    }
    if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
        field.text = chooser.selectedFile?.absolutePath ?: ""
    }
}
```
`modifyTestElement` / `configure` then read and write the field text, so an empty box means
"not configured" (`null`) and never `File("")`.

### D3 — filter must accept directories  (`PlaywrightFileFilter.kt`)

```kotlin
override fun accept(f: File?): Boolean {
    if (f == null) return false          // was: f!! -> NullPointerException
    if (f.isDirectory) return true       // was: rejected -> folders un-navigable
    return when (f.name.lowercase(Locale.ROOT)) {
        "playwright.config.ts", "playwright.config.mts",
        "playwright.config.mjs", "playwright.config.cjs",
        "playwright.config.js" -> true
        else -> false
    }
}
```

### D4 — validate first, fail with a readable sample  (`PlaywrightTestSampler.kt:87-121`)

```kotlin
val workingDir = testDirectory
    ?: return failure("No test directory configured", "Set 'Test Directory' to the folder containing playwright.config.ts.")
if (!workingDir.exists())
    return failure("Test directory does not exist: ${workingDir.absolutePath}", "Fix the path or copy the project to this machine.")
if (!workingDir.isDirectory)
    return failure("Test directory is not a directory: ${workingDir.absolutePath}", "npx cannot be started in a file path. Select the folder, not a test file.")
```
`failure()` builds a red `SampleResult` (`isSuccessful = false`, `responseMessage` = cause,
`responseData` = detail) instead of throwing, so JMeter's Results Tree shows the sentence
`Test directory is not a directory: /…/example.spec.ts` rather than a stack trace. An
unparseable/absent JUnit report is also turned into a failure sample carrying the first
4 000 characters of Playwright's output.

### D5 — start the process safely  (`PlaywrightTestSampler.kt:123-159`)

```kotlin
val process = ProcessBuilder(parts).directory(workingDir).start()
val drain = Thread { /* stderr -> StringBuilder */ }.apply { isDaemon = true; start() }
val stdout = process.inputStream.bufferedReader().readText()
if (!process.waitFor(timeout + GRACE, MILLISECONDS)) { process.destroyForcibly(); throw ... }
drain.join(5_000)
if (stdout.isBlank()) throw PlaywrightLaunchException("npx exited with ${process.exitValue()}: ${stderr.takeLast(4000)}")
```
This removes the stdout/stderr deadlock, honours a bound, and converts a silent
`exitValue != 0` into an explicit message. `npx.cmd` is used on Windows.

### D6 — tokenize extra options  (`PlaywrightTestSampler.kt:150-151`)

```kotlin
parts.addAll(splitCommandLine(extraOptions))    // quotes honoured: --headed --debug => 2 argv items
```

### Minor (included in the patch)

* logger was `LoggerFactory.getLogger(ThreadGroup::class.java)` → now the sampler class;
* `--timeout=` is only added when `timeout > 0` (a `0` in a legacy `.jmx` meant
  *no timeout*, contradicting the 30 000 ms default in code);
* `--config` uses the absolute path;
* unused `BrowserType` / `JMeterEngineException` imports dropped.

---

## 5. Verification actually performed

All of it on this machine; commands and outputs are in `evidence/`.

| Check | Result |
|---|---|
| Reproduce the exact `npx` error (file / missing working directory) | `error=20, Not a directory` and `error=2, No such file or directory` — `evidence/probe-process-launch.txt` |
| `DIRECTORIES_ONLY` listing / selection behaviour | only `[subdir/]` listed; `selectedFile == null` after navigation — `evidence/probe-chooser-listing.txt`, `probe-selection.txt` |
| `FILES_ONLY` + plugin filter from project root | listing `[]`; `accept(directory) == false`; `accept(null)` → NPE |
| **RED** — 6 new contract tests on **unmodified** `8bd12bc` | **5 failed**, 13 total, with the assertions quoted above — `evidence/test-red-baseline.txt`, `test-red-assertions.txt` |
| **GREEN** — same tests with the proposed patch | **13/13 pass, 0 failures** — `evidence/test-green-fixed.txt` |
| Real Playwright run with the exact argv the sampler builds (`npx playwright test --reporter junit`) | valid JUnit XML; parsed by the plugin's own `JUnitDeserializer` (2 tests, 1 failure) — `evidence/real_playwright_junit.xml` |
| `evidence/proposed-fix.patch` applied to a **pristine** checkout of `8bd12bc` (`git apply --check` → OK), then `./gradlew clean test` | **13/13 pass, BUILD SUCCESSFUL** — `evidence/test-patch-applied.txt` |

**Not executed (explicitly out of scope for a proposal):** a click-through of the new GUI in
a live JMeter window; a run on Windows; a suite that actually launches a browser. These are
listed as the acceptance steps below.

---

## 6. Behaviour before / after

| Situation | Today | With the patch |
|---|---|---|
| Folder selected via picker | property stays `""`, run fails with *"No test directory supplied"* | path stored, run starts |
| Test Directory points at a file | `Cannot run program "npx" (in directory …): error=20`, then `JsonParseException` | red sample: *"Test directory is not a directory: …/example.spec.ts"* |
| Test Directory no longer exists | `error=2`, then `JsonParseException` | red sample: *"Test directory does not exist: …"* |
| Config file selected | silently ignored (`--config` never passed) | `--config=/abs/path` passed |
| Config chooser navigation | folders hidden by the filter | folders listed and enterable |
| Extra CLI options `--headed --debug` | one argv token → npx usage error | two arguments |
| Playwright exits non-zero with no XML | `JsonParseException: Unexpected EOF in prolog` | red sample with exit code + stderr tail |

---

## 7. Environment note (separate from the plugin bug)

Installing the *current* `@playwright/test` on this machine fails at run time with
*"Playwright requires Node.js 20 or higher"* (Node here is v18.19.1). That is a version
mismatch, not the reported defect — the probe suite had to be pinned to
`@playwright/test@1.44.0`. If you upgrade the plugin's target Playwright version, plan the
Node upgrade (or pin the Playwright version in the project under test) at the same time,
otherwise you will see a *different* failure that looks similar ("npx ran, but no report").

---

## 8. How to apply and verify

```bash
cd /home/***/git/jmeter-playwright-00
git checkout -b fix/test-directory-and-npx-launch
git apply /home/***/jmeter_scripts/playwright_plugin_wip/evidence/proposed-fix.patch
./gradlew clean build                       # 13 tests, expected BUILD SUCCESSFUL
cp build/libs/jmeter-playwright-0.4.2.jar /home/***/installed/apache-jmeter-5.6.3/lib/ext/
# restart JMeter
```

Acceptance checks in the GUI:

1. *Test Directory* → **Browse…** → pick the folder that holds `playwright.config.ts`; the
   box shows the absolute path and it survives a save/reload of the `.jmx`.
2. Point the box at a `.ts` file on purpose → run → Results Tree shows
   *"Test directory is not a directory: …"* and the sampler is red, **without** an
   `XmlMapper` stack trace.
3. *Playwright Config* → **Browse…** → the folder tree is navigable and the config file can
   be selected; the log line `Launching npx playwright test --reporter junit --config=…`
   contains the path.
4. *Extra CLI Options* `--headed --debug` → the log line shows them as two arguments.

---

## 9. Contents of this folder

```
PROPOSAL-playwright-directory-npx-fix.md   this document
evidence/proposed-fix.patch                complete unified diff (3 sources + 2 test files)
evidence/SamplerConfigurationTest.kt       the 6 failing-then-passing contract tests
evidence/real_playwright_junit.xml         real report from `npx playwright test --reporter junit`
evidence/jmeter-run-2026-12-06.log         your JMeter log with the "No test directory supplied" run
evidence/probe-process-launch.txt          reproduced exec error messages
evidence/probe-chooser-listing.txt         JFileChooser listings per selection mode / filter
evidence/probe-selection.txt               selection-cleared-on-navigation proof
evidence/test-red-baseline.txt             RED run on unmodified 8bd12bc (5 failures)
evidence/test-red-assertions.txt           the exact failing assertions
evidence/test-green-fixed.txt              GREEN run with the patch (13/13)
evidence/test-patch-applied.txt            patch applied to a pristine checkout, then clean test run
jmeter-plans/*.jmx                         4 runnable plans (A-D) + the in-JMeter GUI probe (E)
evidence/jmeter-runs/*.jtl|*.log           results and logs of the runs quoted in section 10
```

---

## 10. Addendum — applied, built and verified in JMeter (2026-12-09)

The proposal has been executed against your checkout.

**Code.** Branch `fix/test-directory-and-npx-launch`, commit `0190096` on top of `8bd12bc`
(7 files, +371/−92). `./gradlew clean build` → **BUILD SUCCESSFUL, 14 tests, 0 failures**.

**Jar.** `build/libs/jmeter-playwright-0.4.2.jar` (8 739 009 bytes, sha256 `de17c167…`),
installed to `/home/***/installed/apache-jmeter-5.6.3/lib/ext/`. The jar it replaced is
kept beside it as `jmeter-playwright-0.4.2.jar.bak-20261209-173635` (sha256 `a4868cef…`).

**Non-GUI JMeter runs** (plans in `jmeter-plans/`, logs and JTLs in `evidence/jmeter-runs/`):

| Plan | Configuration | Result |
|---|---|---|
| A | valid dir + config file | 0 errors; log line shows `--config=/…/configs/playwright.config.ts` and `Ran 1 tests` → **D1 fixed** |
| B | same dir, no config | 0 errors; `Ran 3 tests` — the difference proves `--config` is now honoured |
| C | dir points at `tests/alpha.spec.ts` | **`500 Test directory is not a directory: …/tests/alpha.spec.ts`** — the reported `cannot run npx` case, now a readable red sample |
| D | dir does not exist | **`500 Test directory does not exist: …/nope`** |

Real JTL from plan B — labels are now populated (parent, suites, test cases):

```
363,Playwright test run        success=true
  5,tests/alpha.spec.ts        success=true
  5,alpha passes               success=true
  3,tests/beta.spec.ts         success=true
  2,beta passes                success=true
  1,beta second                success=true
```

**GUI checked inside JMeter's own runtime** (`plan-E-runtime-probe.jmx`): the class loader
resolves `kotlin-stdlib-1.9.22` from JMeter's `lib/` (no conflict with the 1.8.10 bundled in
the jar), the panel builds with two `Browse...` buttons and the fields named
`Playwright.TestDirectory` / `Playwright.configFile`, `modifyTestElement()` on empty boxes
yields `testDirectory=null, configFile=null`, and after typing paths it yields
`/tmp/typed/by/user` and `/tmp/typed/playwright.config.ts`.

### 10.1 One addition beyond the proposal

While reading the JTLs it became obvious that every row was written with a **blank label** —
`SampleResult.toString()` was overridden but `sampleLabel` never set, so the Results Tree and
every JTL/report showed unnamed rows. Fixed in `PlaywrightTestCaseSampleResult.kt` (suite =
suite name, case = test name, run = "Playwright test run") and in the failure path
(`sampleLabel = name`), with a regression test. This is the only change not described in
sections 1–9.

### 10.2 Observations left as-is (deliberate)

* The sample's `elapsed` is Playwright's own reported test time (the result classes override
  `getTime()`), not the wall-clock duration of `npx`; plan A therefore reports `5 ms` for a
  run that takes ~1 s. Changing this would alter the metrics semantics — your call.
* A single-suite run returns that suite result as the top-level sample (no parent row);
  multi-suite runs get a `Playwright test run` parent. Pre-existing design.
* First run in a fresh project still downloads missing Playwright browsers, which can exceed
  the sampler timeout — unrelated to these fixes.

### 10.3 Still not executed

A human click-through of the Browse dialogs in the JMeter window, and a run on Windows.

---

## 11. Follow-up — `npx` downloading a Playwright the machine cannot run (2026-12-09 17:52)

First run against a real project (`/home/***/git/ui-test-auto/playwright_test`) produced:

```
500 Playwright could not be started: npx exited with code 1, no report produced.
    stderr: npm WARN exec The following package was not found and will be installed: playwright@1.65.2
```

Not a regression — the new error message doing its job. The cause was environmental:

* `playwright_test/` has a `package.json` (`@playwright/test ^1.51.0`) but **no
  `node_modules`**, so `npx playwright` had nothing local to run and fetched the newest
  release, `playwright@1.65.2`.
* That release requires Node.js 20+; the host runs **Node 18.19.1**, so npm refused and
  exited 1 with no report. `package-lock.json` pins 1.51.0, which *does* support Node 18 —
  the lockfile was simply never installed.
* The sampler was pointing at `playwright_test/tests`, so even a successful run would have
  ignored `playwright_test/playwright.config.ts` (Playwright only auto-loads a config from
  the working directory).

**Fix (commit `eb50a03`).** The sampler no longer lets npx pick a version:

```kotlin
internal fun resolvePlaywrightCli(workingDir: File): String? {
    val name = if (isWindows()) "playwright.cmd" else "playwright"
    var dir: File? = workingDir.canonicalFile
    while (dir != null) {                                    // walk up like npm does
        val candidate = File(File(dir, "node_modules/.bin"), name)
        if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
        dir = dir.parentFile
    }
    return System.getenv("PATH").orEmpty()...firstOrNull { it.isFile && it.canExecute() }
}
```

* CLI found → run `<project>/node_modules/.bin/playwright test …` directly.
* CLI missing → failed sample: *"Playwright is not installed in <folder>"* with the
  `npm install` instruction, instead of an npx download of an incompatible version.
* Config in a parent folder while the working directory is a subfolder → WARN naming both
  paths, because that config is silently ignored.

**Environment repaired the same way the plugin now expects:** `npm ci` in `playwright_test`
(installed 1.51.0 from the lockfile) and `npx playwright install chromium`.

**Re-verified against the user's project** (`jmeter-plans/plan-F`, `plan-G`, `plan-H`):

| Plan | Setup | Result |
|---|---|---|
| F | project root + `--config=…/playwright.config.ts` + `--project=chromium` | 6 rows, **0 failures**, 2 953 ms |
| G | the reported setup: Test Directory = `…/playwright_test/tests` | WARN about the ignored config, uses `…/node_modules/.bin/playwright`, 6 rows, **0 failures**, 2 117 ms |
| H | folder with no `node_modules` anywhere | `500 Playwright is not installed in <folder>` in 0 ms — no npm download attempted |

Both F and G ran the real suites (`example.spec.ts`, `test_on_playrights_mock_app.spec.ts`)
green through JMeter. 15 unit tests pass.

**What to do in the JMeter GUI:**

1. Point **Test Directory** at `/home/***/git/ui-test-auto/playwright_test` (the folder with
   `package.json`), not at `tests/`. **Playwright Config** may stay empty — from the project
   root the config is auto-discovered — or set it explicitly.
2. The config declares three projects (chromium, firefox, webkit). Only chromium is
   installed here, so either set **Project Name** = `chromium`, or run
   `cd /home/***/git/ui-test-auto/playwright_test && npx playwright install firefox webkit`.
3. Restart JMeter if it was open while the jar was replaced.

Open question worth deciding: whether the plugin should *ever* fall back to npx's
download-on-demand behaviour. Current behaviour is deliberately strict (local or PATH only).

The patched tree used for the GREEN run lives outside the repository at
`~/.hermes/profiles/pal-palych/cache/scratch/pwbuild` — the red baseline at
`~/.hermes/profiles/pal-palych/cache/scratch/pw-baseline`.
