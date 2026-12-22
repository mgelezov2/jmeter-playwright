// Prototype: capture BPM-compatible browser metrics from a Playwright test.
// Mirrors JsSnippets.COLLECT_WEB_VITALS / COLLECT_RESOURCE_TIMING / DRAIN_CONSOLE_BUFFER
// and CDP Performance.getMetrics, so the BPM collector can consume it unchanged.
import { test as base, expect } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';

const INIT_SCRIPT = `
  window.__bpm = { lcp: 0, cls: 0 };
  try {
    new PerformanceObserver(list => {
      for (const e of list.getEntries()) window.__bpm.lcp = e.startTime;
    }).observe({ type: 'largest-contentful-paint', buffered: true });
    new PerformanceObserver(list => {
      for (const e of list.getEntries()) if (!e.hadRecentInput) window.__bpm.cls += e.value;
    }).observe({ type: 'layout-shift', buffered: true });
  } catch (e) {}
`;

type BpmRecord = {
  testId: string;
  title: string;
  titlePath: string[];
  project: string;
  status: string | undefined;
  webVitals: { lcp: number; cls: number; fcp: number; ttfb: number };
  runtime: { metrics: Array<{ name: string; value: number }> };
  resources: Array<{ url: string; duration: number; transferSize: number; ttfb: number; status: number }>;
  console: Array<{ level: string; text: string }>;
};

export const test = base.extend<{ bpm: void }>({
  bpm: [
    async ({ page, context, browserName }, use, testInfo) => {
      await page.addInitScript(INIT_SCRIPT);
      const consoleMessages: Array<{ level: string; text: string }> = [];
      page.on('console', m => consoleMessages.push({ level: m.type(), text: m.text() }));
      page.on('pageerror', e => consoleMessages.push({ level: 'error', text: String(e) }));
      const statusByUrl = new Map<string, number>();
      page.on('response', r => statusByUrl.set(r.url(), r.status()));

      try {
        await use();
      } finally {
        await capture();
      }

      async function capture() {
      let vitals = { lcp: 0, cls: 0, fcp: 0, ttfb: 0 };
      let metrics: Array<{ name: string; value: number }> = [];
      let resources: BpmRecord['resources'] = [];
      try {
        vitals = await page.evaluate(() => {
          const w = window as any;
          const nav = (performance.getEntriesByType('navigation') as PerformanceNavigationTiming[])[0];
          const fcp = (performance.getEntriesByName('first-contentful-paint') as PerformanceEntry[])[0];
          return {
            lcp: w.__bpm?.lcp || 0,
            cls: w.__bpm?.cls || 0,
            fcp: fcp ? fcp.startTime : 0,
            ttfb: nav ? nav.responseStart : 0,
          };
        });
        // evaluate() runs in the page, so the Node-side status map must be passed in
        const statuses = Object.fromEntries(statusByUrl);
        resources = await page.evaluate((statusMap: Record<string, number>) =>
          performance.getEntriesByType('resource').map((r: any) => ({
            url: r.name,
            duration: Math.round(r.duration),
            transferSize: r.transferSize,
            ttfb: Math.round(r.responseStart),
            status: statusMap[r.name] ?? 0,
          })), statuses);
        if (browserName === 'chromium') {
          const cdp = await context.newCDPSession(page);
          await cdp.send('Performance.enable');
          const perf: any = await cdp.send('Performance.getMetrics');
          metrics = perf.metrics;
          await cdp.detach();
        }
      } catch (e) {
        consoleMessages.push({ level: 'error', text: 'BPM capture failed: ' + e });
      }

      const record: BpmRecord = {
        testId: testInfo.testId,
        title: testInfo.title,
        titlePath: testInfo.titlePath,
        project: testInfo.project.name,
        status: testInfo.status,
        webVitals: vitals,
        runtime: { metrics },
        resources,
        console: consoleMessages,
      };
      const outDir = process.env.BPM_OUT_DIR || testInfo.outputDir;
      fs.mkdirSync(outDir, { recursive: true });
      const file = path.join(outDir, `${testInfo.testId}.json`);
      fs.writeFileSync(file, JSON.stringify(record, null, 2));
      await testInfo.attach('bpm-metrics', { path: file, contentType: 'application/json' });
      }
    },
    { auto: true },
  ],
});

export { expect };
