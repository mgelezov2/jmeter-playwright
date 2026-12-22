# Install

1. Copy both jars into JMeter's `lib/ext/` **with JMeter closed** — replacing a jar under a
   running JMeter corrupts its open `ZipFile` index, and the next read fails with
   `ZipException: invalid LOC header (bad signature)`. Restart JMeter after any jar change:

   ```bash
   cp dist/jmeter-playwright-0.4.2.jar dist/bpm-jmeter-plugin-1.0.2.jar "$JMETER_HOME/lib/ext/"
   ```

2. In the Playwright project, change one import line in each spec:

   ```diff
   - import { test, expect } from '@playwright/test';
   + import { test, expect } from '../bpm.fixture';
   ```

   `bpm.fixture.ts` is generated next to `playwright.config.ts` by the sampler on every run.

3. Thread Group → add **Playwright Test Sampler** and set **Test Directory** to the folder holding
   the specs (or to the project folder — the sampler finds the nearest `package.json` /
   `playwright.config.*` above it and installs the fixture there). The other fields map to the
   Playwright CLI: *Playwright Config*, *Extra CLI Options*, *Worker Count*, *Repeat Each Test*,
   *Timeout*, *Test Filter* (`--grep`), *Inverted Test Filter* (`--grep-invert`), *Browser*, *Project Name*.

   *Browser* defaults to `chromium`: it runs only that engine and never touches firefox or
   webkit (their binaries are usually absent on a load generator, and Playwright refuses
   `--browser` once a config declares projects, so the sampler passes `--project chromium`
   there and `--browser=chromium` for project-less configs). Set it to `all` to run every
   project in the config again.

4. Same Thread Group → add **BPM Listener**. Nothing to configure: in non-GUI mode it writes
   `bpm-results.jsonl` next to where JMeter runs; in the GUI it fills the results table live.

5. Run. Expect one line per Playwright test in `bpm-results.jsonl` and one table row per test in
   the BPM panel. If the sampler logs

   ```
   WARN BPM: none of the N test(s) in this run produced browser metrics
   ```

   nothing was instrumented: the specs still import `@playwright/test`, or the tests failed before
   the page loaded (missing browser binary, bad `baseURL`).

   Note: point **Test Directory** at the folder holding `playwright.config.ts`, not at `tests/`.
   Playwright only loads a config from its working directory; the sampler warns when it sees a
   config one level up that is being skipped.

   Expect:

   ```
   $ jmeter -n -t plan.jmx -l run.jtl
   ... BPM: published 4 snapshot(s) in variable BPM_Playwright_Snapshots.
   ... BPM: Health — 4 samples collected, 0 failures
   ```

## Requirements

* JMeter 5.6.x
* JDK 17 (both jars are compiled for Java 17)
* Node.js + `npx` with the project's own `@playwright/test` installed and browsers downloaded
  (`npx playwright install`)

## Checksums

```bash
sha256sum -c dist/sha256sums.txt
```
