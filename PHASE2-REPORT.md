# Phase 2 — BPM consumes Playwright snapshots

**Status: complete and verified in JMeter 5.6.3, headless and in the GUI.**
Sources under `/home/***/git/` untouched (sampler `eb50a03`, BPM `9433f91`, 0 modified).

## What was added to BPM

| File | Change |
|---|---|
| `core/PlaywrightSnapshot.java` | New. Jackson record mirroring the fixture payload (webVitals, runtime, resources, console). No reference to the Playwright plugin. |
| `core/PlaywrightSnapshotExecutor.java` | New. A `CdpCommandExecutor` that answers `executeScript` / `executeCdpCommand` from a snapshot instead of a live CDP session. |
| `core/BpmCollector.java` | New `collectAllIfNeeded(vars, sample)` → `List<BpmResult>`. Present payload: one row per entry, cached per sample. Absent: unchanged WebDriver path. |
| `core/BpmListener.java` | `sampleOccurred` loops over the results instead of assuming one. |
| `util/BpmConstants.java` | `VAR_PLAYWRIGHT_SNAPSHOTS`, `VAR_BPM_RESULTS`, `PLAYWRIGHT_SCHEMA = 1`, `INFO_PLAYWRIGHT`. |
| tests | `PlaywrightSnapshotReplayTest` (2), `BpmCollectorPlaywrightTest` (6) |

The collectors, `DerivedMetricsCalculator`, scoring, SLA classification, JSONL/JSON/CSV/HTML
output, the report and the GUI table are **unchanged** — they receive a different executor.

## Contract consumed

```json
[{"schema":1,"label":"get started link","project":"chromium","durationMs":891,
  "success":true,"webVitals":{…},"runtime":{…},"resources":[…],"console":[…]}, …]
```
* One entry = one test. `durationMs` and `success` come from the JUnit report, per test —
  the sampler itself only knows the duration of the whole run.
* Unknown `schema` → the whole payload is skipped with one warning (no mis-read).
* Rows are named by test; the project is appended only when one run covers several projects
  (`checkout [chromium]`, `checkout [firefox]`).

## Gates — measured

| Gate | Result |
|---|---|
| BPM unit tests | **296 tests, 0 failures/errors** (8 new: 2 replay, 6 payload) |
| Sampler unit tests | **33 tests, 0 failures** |
| Headless JMeter run | 4 tests, `published 4 snapshot(s)`, `BPM: Health — 4 samples collected, 0 failures` |
| JSONL rows | **4 rows, one per test** — labels, per-test durations 871/5445/485/904 ms, `ok=True/False`, LCP, network, score |
| GUI | BPM table shows **4 rows + TOTAL**: `captures console errors and page errors`, `fails on purpose after loading the page`, `has title`, `get started link` |
| Failing test | row present, `samplerSuccess=false`, score still computed (page health ≠ test outcome) |
| Duplicate jar removed | old `bpm-jmeter-plugin-v1.0.1.jar` moved to `evidence/`, re-ran headless → still 4 rows |

Evidence: `evidence/p2-bpm-results.jsonl`, `p2-bpm-results-gui.jsonl`, `p2b-jmeter.log`,
`p2b.jtl`, `jmeter-plans/plan-P2-bpm.jmx`, GUI screenshots in the scratch dir.

## What changed for the user, in one sentence

Point the Playwright Test Sampler at a test folder, keep the BPM Listener on the thread group,
and the BPM table gets one row per Playwright test with the same columns a WebDriver sample
produces — after changing **one import line** in each spec (`from '@playwright/test'` →
`from '../bpm.fixture'`).

## Still open (Phase 3)

* File-mode transport for suites whose combined snapshots exceed a few MiB in a variable.
* Firefox/WebKit: vitals + network + console work; the runtime tier needs CDP (Chromium only).
* Page-less (API-only) tests would launch a browser through the auto-fixture; needs an opt-out
  per test rather than per project.
* The sampler's own JTL still shows one row per run, not per test — by design; correlation to
  individual tests is via the BPM rows.
