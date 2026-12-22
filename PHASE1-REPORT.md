# Phase 1 — Playwright sampler → BPM transport

**Status: complete and verified end-to-end in JMeter 5.6.3.**
Workspace: `/home/***/hermes_playwright_plugin_and_bpm_listener/`
Sources under `/home/***/git/` were **not** modified (both repos still clean at
`jmeter-playwright-00@eb50a03`, `BPM-jmeter-plugin@9433f91`).

## Scope

The sampler must hand per-test browser metrics to a listener on the same JMeter thread,
with no compile-time coupling in either direction. BPM is not touched in this phase.

## What exists now

| File | Purpose |
|---|---|
| `bpm/BpmMetricsTransport.kt` | Reads `[[ATTACHMENT|…]]` paths from each `<testcase>`, loads the JSON the fixture wrote, and publishes one entry per test in `BPM_Playwright_Snapshots`. Always clears the variable first. |
| `bpm/BpmFixtureInstaller.kt` | Installs `bpm.fixture.ts` from the jar into the project root (nearest ancestor with `package.json`/`playwright.config.*`). Idempotent; never overwrites a file it did not generate. |
| `resources/.../bpm.fixture.ts` | The fixture that ships with the plugin: LCP/CLS/FCP/TTFB, resource timing + statuses, CDP runtime metrics, console/page errors; writes one JSON per test and attaches it; captures in `finally`. |
| `PlaywrightTestSampler.kt` | `Playwright.bpmMetrics` (default `true`), install-before-run, publish-after-parse, clear-before-run. |
| tests | 16 new tests (31 total in the module) |

Contract (as agreed): JSON in a JMeter variable, `schema: 1`, one entry per test:

```json
[{"schema":1,"label":"get started link","classname":"metrics.spec.ts","suite":"metrics.spec.ts",
  "project":"chromium","attachment":"test-results/…json",
  "webVitals":{…},"runtime":{…},"resources":[…],"console":[…]}, …]
```

## Gates — measured, not asserted

| Gate | Result |
|---|---|
| Unit tests | **31 tests, 0 failures/errors** (`BpmFixtureInstallerTest` 7, `BpmMetricsTransportTest` 9, existing 15) |
| Fixture type-checks in a real project | `tsc` API, `strict: true`, 4 files: **0 diagnostics** |
| Fixture installed by the sampler | `BPM: installed fixture …/playwright-project/bpm.fixture.ts` (file deleted before the run) |
| Real run, 1 iteration | `Ran 4 tests`; `BPM: published 4 snapshot(s)`; listener saw **4 entries**, `projects=[chromium ×4]`, `lcp=[280, 188, 216, 264]` |
| Failing test still profiled | The sample was `ok=false` (one spec fails on purpose) and still published all 4 entries |
| Second iteration | Exactly 4 entries again (`lcp=[184, 176, 192, 180]`) — no accumulation, no stale payload |
| Originals untouched | both `/home/***/git` repos: 0 modified, HEADs unchanged |

Jar: `build/libs/jmeter-playwright-0.4.2.jar`, 8 755 299 B, sha256 `288ab26d5c15490a5d31b0a3…`
(backup of the previous jar kept in `evidence/`).

Evidence: `evidence/p1b-jmeter.log`, `p1c-jmeter.log` (two iterations), `p1b.jtl`, `p1c.jtl`,
`jmeter-plans/plan-P1-transport.jmx`, `testbed/playwright-project/` (working test project).

## Defects found and fixed while proving it

1. **Fixture was installed after the run.** An instrumented spec imports it, so the first run
   died with a module-not-found. Installation moved before the CLI call.
2. **Wrong install location.** Installing into `Test Directory` (`…/project/tests`) would make
   `../bpm.fixture` resolve outside the project. The installer now walks up to the project root.
3. **Attachment paths do not resolve against the working directory.** With the sampler pointed at
   `…/project/tests`, Playwright resolved `outputDir` from the config file and printed
   `test-results/…` (relative to the config folder), so all 4 attachments were "not readable".
   The transport now tries the working directory and the project root.
4. **`groovy.json.JsonSlurper` is not in JMeter's bundle** — the probe listener failed to compile.
   Probe rewritten with regex; this is why the BPM side must parse with Jackson, not Groovy JSON.

## Known limits (documented, not hidden)

- Payload travels in a JMeter variable; the transport warns above 8 MiB. Very large suites need
  the file-mode transport (Phase 3).
- Runtime tier is Chromium-only (`newCDPSession`); Firefox/WebKit keep vitals, network, console.
- The auto-fixture requests `page`, so page-less (API-only) tests would also launch a browser.
  `BPM_DISABLE=1` disables capture for such runs.
- One sampler run covers several suites: the sample label is the run (`subs=3`) while the payload
  carries **4** per-test entries. BPM rows must come from the payload, not from the sample tree.

## Next

Phase 2 — BPM side: `PlaywrightSnapshotExecutor` (already prototyped and green in
`prototype/bpm/`), routing that emits one row per payload entry, and the info-bar text.
