# Capturing Playwright metrics with BPM — feasibility and design

**Status:** proposal, evidence-backed (prototype run on this host, 2026-12-09)
**Scope:** `BPM-jmeter-plugin` (listener) + `jmeter-playwright-00` (Playwright Test Sampler)
**Author:** Hermes agent - Pal Palych

---

## 0. Verdict in one paragraph

Yes, BPM can be extended to profile Playwright runs, but **not by teaching BPM to "talk to
Playwright"** — Playwright executes in a separate Node.js process that BPM has no handle on.
The workable design is two-sided and cheap, because BPM already isolates browser access behind
a small interface: a **Playwright fixture captures the metrics inside the browser process** and
writes one JSON file per test; the sampler hands those files to the JVM as a JMeter variable;
BPM **replays the snapshot** through its existing collectors. Measured here: the entire BPM
pipeline (4 collectors, derived metrics, 0–100 score, improvement-area classification) ran
unchanged on real Playwright data, and both BPM tests for it pass (`0.540 s`). The listener
needs **~350 lines**, the sampler **~250 lines**, plus a **~150-line** TypeScript fixture that
users add to their project.

---

## 1. How BPM works today

BPM is a JMeter `SampleListener` that, for every sample event, asks a shared `BpmCollector` for a
`BpmResult` and then writes it to JSONL, the live table and the HTML report.

The collector's only route to the browser is one object:

```java
// core/CdpCommandExecutor.java — 62 lines, the entire browser surface BPM depends on
Object  executeScript(String script);
Map<String,Object> executeCdpCommand(String method, Map<String,Object> params);
void    enableDomain(String domain);
void    close();
```

The production implementation is `ChromeCdpCommandExecutor`, built from a Selenium `WebDriver`
that the **WebDriver Sampler** stored in JMeter variables under the key `Browser`
(`BpmConstants.VAR_BROWSER`, line 18):

```java
// core/BpmCollector.java:138 — the only place a browser enters BPM
Object browserObj = vars.getObject(BpmConstants.VAR_BROWSER);
...
CdpCommandExecutor executor = ChromeCdpCommandExecutor.fromBrowserObject(browserObj); // :248
```

Everything after that is source-agnostic. `collectFromSession()` (`BpmCollector.java:322`)
runs four collectors against the executor plus a `MetricsBuffer`:

| Collector | Call it makes | Payload |
|---|---|---|
| `WebVitalsCollector` | `executeScript(JsSnippets.COLLECT_WEB_VITALS)` | `{lcp, cls, fcp, ttfb}` |
| `NetworkCollector` | drains buffer filled by `COLLECT_RESOURCE_TIMING` | `[{url, duration, transferSize, ttfb, status}]` |
| `RuntimeCollector` | `executeCdpCommand("Performance.getMetrics")` | `{metrics:[{name,value}]}` |
| `ConsoleCollector` | drains buffer filled by `DRAIN_CONSOLE_BUFFER` | `[{level, text}]` |

`DerivedMetricsCalculator` then produces render time, server/client ratio, stability category,
**performance score (0–100)** and **improvement area**. None of that logic is Selenium-aware.

There is a hard gate in front of all this (`BpmCollector.java:168`): if
`org.openqa.selenium.chrome.ChromeDriver` is not on the classpath, BPM shows
"⚠ Selenium/WebDriver Support plugin not found" and collects nothing. The Plugins-Manager
descriptor also hard-declares `plugin.installed.dependencies=jpgc-webdriver`.

---

## 2. Why the WebDriver route cannot be reused

The Playwright Test Sampler runs the tests as a **child process**:

```
npx playwright test --reporter junit --workers=1 … --config=…
```

(verified in a real JMeter run, `evidence/bpm-replay/plan-I.log`). The browser is owned by that
Node process. There is no `WebDriver`, no `Page`, no CDP socket — nothing in the JVM that BPM
could call `executeScript` on. Two consequences:

1. **BPM cannot start collecting on its own.** Some code must run *inside* the Playwright
   process, next to the page.
2. **The only thing that can cross the process boundary is data**, so the design has to define
   a payload, not an API call.

A second, non-obvious constraint discovered while probing (and the reason a naive design would
fail): **`SampleResult` in JMeter 5.6.3 is not a `TestElement`.**

```
$ javap -classpath lib/ext/ApacheJMeter_core.jar org.apache.jmeter.samplers.SampleResult
public class org.apache.jmeter.samplers.SampleResult implements java.io.Serializable,
       java.lang.Cloneable, org.apache.jmeter.gui.Searchable {
```

So `sampleResult.setProperty(...)` does not exist — you cannot attach a custom property (e.g.
"here is the metrics JSON for this test") to a sample. The transport must be JMeter
**variables** (or files). This was verified by attempting it inside JMeter and reading the
`MissingMethodException` (`evidence/bpm-replay/plan-J.log`, earlier iteration).

A third fact that shapes the per-test story: a listener receives **one** event per sampler run,
not one per test. Probe (`plan-I-listener-probe.jmx`):

```
EVENT label=[Playwright test run] success=true subs=2 parent=[none] class=PlaywrightTestSampleResult
```

The whole suite→case tree is nested inside that single event, so BPM must walk
`result.getSubResults()` to emit one BPM row per test.

---

## 3. Design

```
┌─ npx playwright test (Node process) ──────────────┐         ┌─ JMeter JVM ────────────────────┐
│  bpm-fixture.ts (auto fixture)                     │         │  PlaywrightTestSampler           │
│   • addInitScript: LCP/CLS observers               │         │   • parses JUnit (existing)      │
│   • page.on: console, pageerror, response status    │         │   • reads each [[ATTACHMENT|…]]  │
│   • after test (try/finally):                      │         │   • vars.put(BPM_SNAPSHOTS,json) │
│       page.evaluate  → webVitals, resources        │  JSON   │                                  │
│       CDP session    → Performance.getMetrics      │ ──────► │  BpmListener.sampleOccurred      │
│       writes <testId>.json + attaches it           │  files  │   • walks sub-results            │
└────────────────────────────────────────────────────┘         │   • matches snapshot by label    │
                                                                │  BpmCollector (replay path)      │
                                                                │   PlaywrightSnapshotExecutor     │
                                                                │   → same 4 collectors, same score│
                                                                └──────────────────────────────────┘
```

### 3.1 Capture side (Playwright project)

A single **auto fixture** wraps every test. It is the only piece of user-visible setup, and it
is one import line per spec file (or a codemod, see §7).

- `page.addInitScript()` installs `PerformanceObserver`s for `largest-contentful-paint` and
  `layout-shift` **before** the page's own scripts, so LCP/CLS survive navigation.
- `page.on('console' | 'pageerror' | 'response')` collects JS errors and HTTP statuses
  (resource timing has no status field — that mapping is why `page.on('response')` is needed).
- After the test, **inside `try/finally`** so failures are still profiled: `page.evaluate` for
  navigation timing + resource entries, and `context.newCDPSession(page)` +
  `Performance.enable`/`Performance.getMetrics` for the runtime tier (chromium only).
- Writes `bpm-metrics.json` and attaches it, which makes Playwright itself record the path.

### 3.2 Transport

Verified end-to-end here:

1. Playwright embeds the attachment path in the JUnit XML it already emits:

```xml
<testcase name="get started link" classname="metrics.spec.ts" time="0.594">
  <system-out><![CDATA[
  [[ATTACHMENT|test-results/…/attachments/bpm-metrics-1f3c….json]]
  ]]></system-out>
</testcase>
```

   On stdout (the sampler's current mode) the path is relative to the working directory, which
   the sampler already sets to the test directory — so resolution is trivial.
2. The sampler reads those files and puts **one JSON array** into a thread variable:

```java
vars.put("BPM_Playwright_Snapshots", json);   // [ {label, titlePath, project, webVitals, runtime, resources, console}, … ]
```

3. `BpmListener.sampleOccurred` reads the variable, walks the sub-result tree, matches each
   case to its snapshot (by label; `classname` equals `titlePath[0]`, `name` equals `title`),
   and asks the collector for one `BpmResult` per test. The variable is **cleared after
   consumption** so a later HTTP sampler in the same thread cannot replay stale data.

Probe proving a variable written by the sampler is visible in `sampleOccurred` of the same
event (`plan-J-subresult-property-probe.jmx`):

```
PROBE events label=[playwright-run] snapshots=[[{"title":"test-alpha","lcp":172},{"title":"test-beta","lcp":204}]] subResults=1
```

For large suites there is a file-mode variant: the sampler writes the array to a temp file and
puts only the path in the variable. Same contract, no JMeter-variable size pressure.

### 3.3 Replay side (BPM)

The trick that keeps this small: do **not** add a second profiling pipeline. Implement
`CdpCommandExecutor` on top of the snapshot and the existing pipeline runs untouched.

```java
public final class PlaywrightSnapshotExecutor implements CdpCommandExecutor {
    @Override public Object executeScript(String script) {
        if (JsSnippets.COLLECT_WEB_VITALS.equals(script))       return snapshot.safeWebVitals();
        if (JsSnippets.COLLECT_RESOURCE_TIMING.equals(script))   return resourcesJson;      // {"resources":[…]}
        if (JsSnippets.DRAIN_CONSOLE_BUFFER.equals(script))      return snapshot.safeConsole();
        if (JsSnippets.CHECK_OBSERVERS_PRESENT.equals(script))   return true;               // fixture already did it
        return null;                                                                        // inject/marker: no-ops
    }
    @Override public Map<String,Object> executeCdpCommand(String method, Map<String,Object> p) {
        return JsSnippets.CDP_METHOD_PERFORMANCE_GET_METRICS.equals(method)
            ? snapshot.safeRuntime() : Map.of();
    }
    @Override public void enableDomain(String d) { }
    @Override public void close() { }
}
```

Because `CdpSessionManager.transferBufferedEvents()` calls `COLLECT_RESOURCE_TIMING` through
the same interface, the network waterfall fills itself — no changes to `CdpSessionManager`,
`MetricsBuffer`, any collector, `DerivedMetricsCalculator`, `BpmResult`, the GUI table, the SLA
colouring, CSV/JSONL or the HTML report.

---

## 4. The data contract

Exactly the four payloads BPM already parses (real captured record, `prototype/playwright/sample-metrics/`):

```json
{
  "testId": "57ef374cf88f7974a124-db8b0286dea8af2841b8",
  "title": "get started link",
  "titlePath": ["metrics.spec.ts", "get started link"],
  "project": "chromium",
  "status": "passed",
  "webVitals": { "lcp": 172, "cls": 0.00011364444096883138, "fcp": 172, "ttfb": 102 },
  "runtime": { "metrics": [ { "name": "JSHeapUsedSize", "value": 1234567 }, … 36 entries ] },
  "resources": [ { "url": "https://playwright.dev/js/redirection.js",
                   "duration": 42, "transferSize": 2029, "ttfb": 137, "status": 200 }, … 49 entries ],
  "console": [ { "level": "error", "text": "bpm-console-probe" } ]
}
```

Field-level agreement with the collectors (read from source, then verified by running):

| Snapshot field | Consumed by | Code |
|---|---|---|
| `webVitals.{lcp,cls,fcp,ttfb}` | `WebVitalsCollector` | `:92-95` |
| `runtime.metrics[].{name,value}` | `RuntimeCollector` | `:86-91` |
| `resources[].{url,duration,transferSize,ttfb,status}` | `NetworkCollector` | `:82-89` |
| `console[].{level,text}` | `MetricsBuffer` → `ConsoleCollector` | `MetricsBuffer:30, :61` |

Version the contract with a `"schema": 1` field so BPM can reject/ignore future shapes.

---

## 5. Changes required

### BPM (`BPM-jmeter-plugin`) — additive, no collector changes

| File | Change | ≈LOC |
|---|---|---|
| `core/PlaywrightSnapshot.java` | new — Jackson model of the contract | 80 |
| `core/PlaywrightSnapshotExecutor.java` | new — `CdpCommandExecutor` over a snapshot | 90 |
| `core/BpmCollector.java` | route: if `vars` holds snapshots → replay path; return `List<BpmResult>` (one per test) | 60 |
| `core/BpmListener.java` | loop over the list; JSONL/table/aggregates per test | 40 |
| `util/BpmConstants.java` | `VAR_PLAYWRIGHT_SNAPSHOTS`, `PROP_…`, schema version, info-bar texts | 15 |
| `core/BpmCollector.java:217-232` | Selenium availability becomes *one of two sources*, not a global off-switch | 20 |
| `META-INF/jmeter-plugins.properties` | drop the hard `jpgc-webdriver` dependency (keep as optional) | 1 |
| tests | snapshot replay + routing + regression | 120 |

### Sampler (`jmeter-playwright-00`)

| File | Change | ≈LOC |
|---|---|---|
| `PlaywrightTestSampler.kt` | parse `[[ATTACHMENT|…]]` per testcase, read files, `vars.put(...)`, clear afterwards | 120 |
| `PlaywrightTestCaseSampleResult.kt` | carry the snapshot label/key through the tree | 30 |
| `BpmFixtureInstaller.kt` (new, optional) | write `bpm-fixture.ts` into the project + rewrite imports (`--bpm-instrument`) | 100 |
| tests | JUnit-with-attachment parsing, tree matching, missing-file tolerance | 90 |

### User project

One import line per spec (`from '../bpm-fixture'` instead of `@playwright/test`), or run the
installer once.

---

## 6. What is proven, and what is not

**Proven by execution on this host**

| Claim | Evidence |
|---|---|
| A Playwright fixture can capture all four tiers | `prototype/playwright/sample-metrics/*.json`: LCP 172 ms, CLS 0.0001, FCP 172, TTFB 102, 36 CDP metrics, 49 resources with HTTP statuses, console + pageerror entries |
| Capture survives a **failing** test | `tests/fail.spec.ts` record has `status: "failed"` with full metrics (try/finally) |
| JUnit XML carries the attachment path | `evidence/bpm-replay/junit-with-attachments.xml` |
| A listener sees the whole tree in one event | `evidence/bpm-replay/plan-I.log` |
| A sampler-written variable is visible to the listener on that event | `evidence/bpm-replay/plan-J.log` |
| BPM's collectors work unchanged on Playwright data | `PlaywrightSnapshotReplayTest` — 2 tests, 0 failures, 0.540 s: `assertEquals(49, network.totalRequests())`, `assertEquals(172L, vitals.lcp())`, score in 0–100 |
| BPM builds on this host | `mvn -B -q clean compile` → exit 0, 3.0 s with a warm repository (Maven 3.9.9 installed to scratch — the repo ships no wrapper) |

**Not proven yet (honest list)**

- `BpmCollector`/`BpmListener` routing and the per-test loop are **designed, not written** —
  only the collectors were driven end-to-end.
- No run through a real JMeter + BPM listener yet (bpm plugin jar not rebuilt here).
- Firefox/WebKit: `newCDPSession` is chromium-only. WebVitals, resources and console will
  still work (they are `page.evaluate`-based); **runtime tier will be null** — the score must
  degrade gracefully, which the model already allows.
- Multi-page/multi-context tests: the prototype snapshots the default `page` fixture only.
- Windows, and Playwright ≥ 1.60 (Node 20+), untested.

---

## 7. Alternatives considered

| Option | Why rejected |
|---|---|
| **Teach BPM to attach to the Playwright browser over CDP** | Playwright launches Chromium with `--remote-debugging-pipe`, not a TCP port; adding a port conflicts with its transport. No stable endpoint to attach to. |
| **Rewrite the sampler on the Playwright *Java* API** so BPM gets a `Page` object | Would give a native `CdpCommandExecutor` implementation, but throws away `npx playwright test` (parallelism, sharding, reporters, fixtures, Trace Viewer) and forces a JVM-side re-implementation of the runner. Large, risky, no user benefit. |
| **Parse Playwright's trace (`--trace on`) instead of a fixture** | Trace files hold network and timing events, but no LCP/CLS and no runtime metrics; also forces trace overhead on every run. Viable only as a no-touch fallback for the network tier. |
| **Second reporter (`--reporter=json`)** | Not needed: the JUnit XML already carries attachment paths. Keeps the sampler's single-report parse. |
| **Custom property on `SampleResult`** | Impossible — `SampleResult` is not a `TestElement` in 5.6.3 (§2). |

---

## 8. Risks and mitigations

| Risk | Mitigation |
|---|---|
| Users must edit spec imports | Ship `--bpm-instrument` codemod; document a one-line change; keep a no-touch experimental `NODE_OPTIONS=--require` shim for CJS projects |
| JMeter variable size for big suites | Cap `resources` (top 200 by duration) and console entries (100) in the fixture; optional file-mode transport |
| Stale replay on the next sample | Variable consumed and cleared per event; one-shot semantics tested |
| Metrics attributed to the wrong test | Match on `titlePath`+`project`, and let the sampler set the same label on the sample it attaches — assert in an integration test with a 3-test suite |
| Non-chromium runs look "broken" (score ignores runtime) | BPM's model already allows null tiers; add an info-bar note "runtime tier unavailable for firefox/webkit" |
| Overhead per test | ~5–10 ms evaluate + ~5 ms CDP; the fixture never blocks the test; measure in the acceptance suite |
| Contract drift between repos | `"schema": 1` in every snapshot; BPM ignores unknown fields, warns on unknown major version |

---

## 9. Effort

| Phase | Content | Estimate |
|---|---|---|
| P0 | Spike (this document): fixture, contract, replay proof | **done** |
| P1 | Sampler transport + fixture installer + tests | 1 day |
| P2 | BPM replay routing, per-test results, info-bar, tests | 1.5 days |
| P3 | Integration test in real JMeter, non-chromium degradation, docs | 1 day |

Roughly **3.5 days** for a reviewed, tested feature; the risky parts (contract shapes, replay,
transport) are already validated.

---

## 10. Acceptance criteria

1. A JMeter plan running the Playwright sampler with BPM enabled produces **one BPM row per
   Playwright test**, labelled with the test title (not the suite).
2. Values match the fixture's own record: LCP/FCP/TTFB/CLS within the same run, resource count
   equal to the fixture's `resources.length`, heap/DOM nodes non-zero.
3. A failing Playwright test still yields a BPM row with its metrics and a failed status.
4. A plan with BPM removed produces byte-identical JTL output to today (BPM stays a pure
   observer).
5. A run with `firefox` reports vitals/network/console, null runtime, and does not error.
6. `mvn test` in BPM and `./gradlew test` in the sampler are green.

---

## 11. Decisions (settled by the owner)

| # | Question | Decision |
|---|---|---|
| 1 | Coupling | **No compile coupling.** BPM must not compile against the Playwright plugin; the contract is a JMeter variable plus a versioned JSON `schema`. BPM stays independently installable. |
| 2 | Granularity | **One BPM row per test.** The listener must walk `result.getSubResults()`; a suite-level row is not produced. |
| 3 | Instrumentation | **One-line import change** in user specs is acceptable. No monkey-patching. |
| 4 | Fixture ownership | **The sampler repo** ships and versions the fixture. |

Still to be decided before implementation:

- Non-chromium: accept null runtime tier (score ignores it), or refuse to score at all?
- Large suites: inline variable payload (capped) or always file-mode transport?

### Consequence of decision 2 — a real trap

JMeter's `SampleResult.addSubResult(child)` **rewrites the child's label** to `parent-N`
(`storeSubResult(child, true)`); the one-arg overload takes the rename flag from
`isRenameSampleLabel()`, default on. The Playwright sampler only keeps its test names because
it calls the two-argument form with `false` — `PlaywrightTestSampler.kt:137,139,145`.

So the BPM side must not assume labels are stable by accident: either keep relying on the
sampler's `addSubResult(x, false)` (fragile if that line ever changes) or, better, have the
sampler put the correlation key into the snapshot itself (`titlePath` + `project`) and match on
that, using the label only as a display string.

---

## Appendix A — artefacts

```
prototype/playwright/bpm-fixture.ts                     working capture fixture (Playwright 1.51)
prototype/playwright/sample-metrics/*.json              real captured records (pass, fail, console)
prototype/bpm/PlaywrightSnapshot.java                   contract model
prototype/bpm/PlaywrightSnapshotExecutor.java           replay executor (compiles)
prototype/bpm/PlaywrightSnapshotReplayTest.java         2 passing tests
prototype/bpm/playwright-snapshot.json                  test resource
evidence/bpm-replay/TEST-…ReplayTest.xml                surefire result: 2 tests, 0 failures
evidence/bpm-replay/junit-with-attachments.xml          JUnit output carrying [[ATTACHMENT|…]]
evidence/bpm-replay/plan-I.log                          one listener event with the whole tree
evidence/bpm-replay/plan-J.log                          variable transport proof
```

Reproduce the replay proof:

```bash
cd /home/***/.hermes/profiles/pal-palych/cache/scratch/bpm-proto
/home/***/.hermes/profiles/pal-palych/cache/scratch/apache-maven-3.9.9/bin/mvn \
  -B -Dtest=PlaywrightSnapshotReplayTest test
```
