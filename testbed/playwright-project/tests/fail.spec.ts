import { test, expect } from '../bpm.fixture';

test('fails on purpose after loading the page', async ({ page }) => {
  await page.goto('https://playwright.dev/');
  await expect(page).toHaveTitle(/ThisTitleDoesNotExist/);
});
