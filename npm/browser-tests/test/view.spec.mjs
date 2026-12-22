import { test, expect } from '@playwright/test';

// A page of the server's within a page that runs in the browser: the component of scala-ee-remote-player (6.5).
test('a remote page is a component like others', async ({ page }) => {
  await page.goto('http://127.0.0.1:4193/client');
  await expect(page.locator('#about')).toContainText('/open/inside en ');
  await page.locator('#add').click();
  await page.locator('#add').click();
  await page.locator('#local-add').click();
  await expect(page.locator('#count')).toHaveText('2');
  await expect(page.locator('#local-count')).toHaveText('1');
  await page.locator('#toggle').click();
  await expect(page.locator('#about')).toHaveCount(0);
  await expect(page.locator('[data-remote-state]')).toHaveCount(0);
  // Another one, and not what was left of the first.
  await page.locator('#toggle').click();
  await expect(page.locator('#count')).toHaveText('0');
  await page.locator('#add').click();
  await expect(page.locator('#count')).toHaveText('1');
  await expect(page.locator('#local-count')).toHaveText('1');
});
