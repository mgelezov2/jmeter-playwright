# JMeter × Playwright — browser performance metrics in BPM

Run the test-automation team's **existing TypeScript `@playwright/test` suites from JMeter**, and get
**one BPM performance row per Playwright test** — LCP, CLS, FCP, TTFB, network resources and status
codes, CDP runtime metrics and console messages — without porting a single test.

Nothing about the way the suites are written changes: the browser stays inside Playwright's own
Node.js process, JMeter drives it as a load generator, and BPM profiles the page it produced.

---

## Attribution and provenance

This work builds directly on two open-source projects, both Apache-2.0:

| Upstream | Author | What came from it | Base commit used here |
|---|---|---|---|
| [jmeter-playwright](https://github.com/tonybaloney/jmeter-playwright) | **Anthony Shaw** — [@tonybaloney](https://github.com/tonybaloney) | The JMeter sampler (`PlaywrightTestSampler`), the `npx playwright test` launch, the JUnit report deserializer that turns a Playwright run into SampleResults, the Gradle project layout and the JMX wiring. | `8bd12bc` (on top of upstream `a6b06e4`) |
| [BPM-jmeter-plugin](https://github.com/sagaraggarwal86/BPM-jmeter-plugin) | **[@sagaraggarwal86](https://github.com/sagaraggarwal86)** | The BPM listener, the Web-Vitals / network / CDP-runtime / console collectors, `DerivedMetricsCalculator`, the scoring model and SLA classification, the JSONL/JSON/CSV/HTML outputs and the results GUI. | `9433f91` (v1.0.2) |

The Playwright sampler is **not** reimplemented here — it is Anthony Shaw's plugin with fixes and a
metrics transport added. The BPM listener is **not** reimplemented either — it is
@sagaraggarwal86's plugin with a second data source added. Both upstreams remain independently
installable and neither compiles against the other.

## Authorship

Code in this directory — the additions, the fixes and the integration — was created by
**Michael Gelezov** working with the **Hermes agent** and the **DeepSeek LLM**.

## Free for use

This work is **free for use**: use it, modify it, redistribute it, commercially or otherwise, no fee
and no permission needed. It is released under the [Apache License 2.0](LICENSE), the same licence as
both upstream projects, which is the only condition attached — keep the notices and the licence text.
It comes with **no warranty** of any kind.

---

## How it works

```
JMeter thread
└── Playwright Test Sampler                      (Node process)
    ├── installs  bpm.fixture.ts  at the project root
    ├── runs      npx playwright test <dir>       → Chromium → the real page
    ├── reads     junit.xml                       → one <testcase> per test
    └── publishes variable BPM_Playwright_Snapshots  → [ {test}, {test}, … ]
            │
            ▼
        BPM Listener                              (JVM)
        └── PlaywrightSnapshotExecutor answers the collectors' four CDP/JS calls from the payload
            └── one BpmResult per test  →  table, JSONL, JSON, CSV, HTML report, score, SLA
```

The payload is a **JMeter variable**, so it is the entire contract: BPM never links to the sampler,
and the sampler never links to BPM.

## Directory contents

| Path | What it is |
|---|---|
| `dist/*.jar` | **The two build artefacts** — install these |
| `dist/sha256sums.txt` | Checksums of both jars |
| `dist/INSTALL.md` | Install and run, in ten lines |
| `jmeter-playwright-00/` | Sampler source (Kotlin, Gradle) — upstream + fixes + metrics transport |
| `BPM-jmeter-plugin/` | Listener source (Java 17, Maven) — upstream + Playwright snapshot path |
| `prototype/` | The throwaway prototype that proved the payload shape before it was wired in |
| `jmeter-plans/` | `plan-P1-transport.jmx` (transport only), `plan-P2-bpm.jmx` (sampler + BPM listener), `plan-ui-test-auto.jmx` (the real team suite) |
| `testbed/playwright-project/` | A real `@playwright/test` project used to verify the fixture (`npm ci` before running it — `node_modules` is not committed) |
| `evidence/` | JMeter logs, JSONL output, screenshots, checksums from the verification runs |
| `docs/PROPOSAL-playwright-metrics-in-bpm.md` | The design proposal, including the rejected alternatives |
| `PHASE1-REPORT.md`, `PHASE2-REPORT.md` | What was built, and what was measured |

## Install

1. Copy `dist/jmeter-playwright-0.4.2.jar` and `dist/bpm-jmeter-plugin-1.0.2.jar` into
   `$JMETER_HOME/lib/ext/`, then restart JMeter.
2. In the Playwright project, change **one import line in each spec**:

   ```diff
   - import { test, expect } from '@playwright/test';
   + import { test, expect } from '../bpm.fixture';
   ```

   The sampler writes `bpm.fixture.ts` into the project root itself on every run — it is generated,
   not committed, and it re-exports everything from `@playwright/test`.

3. Add **Playwright Test Sampler** and **BPM Listener** to a Thread Group, point the sampler at the
   test directory (or the project folder), run.

## Verified, not asserted

| Check | Result |
|---|---|
| Sampler unit tests | 40 tests, 0 failures |
| BPM unit tests | 296 tests, 0 failures (8 of them new) |
| Real JMeter run, headless | 4 Playwright tests → 4 snapshots → **4 BPM rows**, 0 collection failures |
| Same, using exactly `dist/*.jar` | re-verified after the final build: 4 rows, `sha256sum -c` OK |
| Real JMeter run, GUI | BPM table shows 4 rows + TOTAL, overall score 98 (Good 4, Needs work 0, Poor 0) |
| Deliberately failing test | appears as a row with `samplerSuccess=false`, score still computed |
| Real team suite (`ui-test-auto/playwright_test`) | with *Browser* = `all`: 9 runs → 3 rows, plus a warning naming the 6 runs that produced nothing (firefox/webkit binaries not installed). With the default `chromium`: **3 runs, 3 rows, sample green** — Playwright is given `--project chromium`, since it rejects `--browser` once a config declares projects |
| Fixture type-check | 0 diagnostics under `strict` in a real `@playwright/test` project |
| Repeated iterations | no accumulation, no stale payload |
| Un-instrumented suite | `BPM: none of the 9 test(s) in this run produced browser metrics…` — a warning, not silence |

Row identity comes from the payload (`titlePath` + `project`), never from the JMeter label — when
JMeter nests sub-results it renames them `parent-N`, so labels cannot be trusted for correlation.

## Known limitations

- **Chromium only for the runtime tier.** The JS-heap / DOM-node metrics come from CDP; Firefox and
  WebKit still give vitals, network and console.
- **Variable transport.** Suites whose combined snapshots exceed a few MiB per run would need the
  file-based transport (not implemented).
- **Page-less tests.** An API-only test would still launch a browser through the auto-fixture; an
  opt-out is per project (`Playwright.bpmMetrics=false`), not yet per test.
- **The sampler's own JTL** still has one row per run, not per test. Per-test data lives in BPM.
- **Jars must be copied while JMeter is stopped.** Replacing a jar under a running JVM gives
  `ZipException: invalid LOC header (bad signature)` on the next fixture read; the plugin now says
  "restart JMeter" instead of a raw stack trace.
- **The engine default changed to `chromium`.** The sampler never runs firefox or webkit unless
  *Browser* is set to `all` (or *Project Name* names a different project). A suite that must run
  three engines has to opt in.
- **`Playwright.bpmMetrics` has no GUI checkbox yet** — to switch the transport off you edit the
  `.jmx` and set `Playwright.bpmMetrics=false` on the sampler.
- Tested on Linux, JMeter 5.6.3, Node 18, JDK 17. Windows is untested.

## Build from source

```bash
# sampler — Gradle wrapper included
cd jmeter-playwright-00 && ./gradlew clean build          # → build/libs/jmeter-playwright-0.4.2.jar

# listener — Java 17 + Maven 3.9 (no wrapper upstream)
cd BPM-jmeter-plugin && mvn clean package                 # → target/bpm-jmeter-plugin-1.0.2.jar
```

`JAVA_HOME` must point at JDK 17 for both.

## Licence

[Apache License 2.0](LICENSE) — see [NOTICE](NOTICE) for the attribution that must travel with it.
