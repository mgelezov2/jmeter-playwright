import { test, expect } from '../bpm-fixture';

test('captures console errors and page errors', async ({ page }) => {
  await page.goto('https://playwright.dev/');
  await page.evaluate(() => console.error('bpm-console-probe'));
  await page.evaluate(() => { (window as any).setTimeout(() => { throw new Error('bpm-pageerror-probe'); }, 0); });
  await page.waitForTimeout(300);
  await expect(page).toHaveTitle(/Playwright/);
});
