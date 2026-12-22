import { test, expect } from '@playwright/test';

// Pages of somebody who is signed in, and an HTTP session that ends (docs/ARCHITECTURE.md 7.2).
const server = 'http://127.0.0.1:4193';
const isState = (page, state, options) => expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-state', state, options);
const login = (page, seconds) => page.goto(`${server}/login?user=ada${seconds ? `&seconds=${seconds}` : ''}`);
const LOGIN = 'You are no longer signed in.';

test('who types stays signed in for longer than the session lasts, and who does nothing does not', async ({ page }) => {
  test.setTimeout(40000);
  await login(page, 3);
  await page.goto(server + '/desk');
  await isState(page, 'connected');
  const asked = [];
  page.on('request', request => { if (request.url().endsWith('/alive')) asked.push(Date.now()); });
  await page.locator('#notes').focus();
  const until = Date.now() + 8000;
  while (Date.now() < until) { await page.keyboard.type('a'); await page.waitForTimeout(200); }
  await isState(page, 'connected');
  // Not for each key.
  expect(asked.length).toBeGreaterThan(4);
  expect(asked.length).toBeLessThan(12);
  const last = Date.now();
  await isState(page, 'over', { timeout: 15000 });
  expect(Date.now() - last).toBeGreaterThan(2500);
  await expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-reason', 'login');
  await expect(page.locator('.scala-ee-remote-notice')).toContainText(LOGIN);
  // What was written is still there, to be copied.
  expect((await page.locator('#notes').inputValue()).length).toBeGreaterThan(20);
});

test('signing out ends all pages of the browser', async ({ page, context }) => {
  await login(page);
  const others = [await context.newPage(), await context.newPage()];
  for (const other of others) { await other.goto(server + '/desk'); await isState(other, 'connected'); }
  await page.goto(server + '/logout');
  for (const other of others) {
    await isState(other, 'over');
    await expect(other.locator('.scala-ee-remote-notice')).toContainText(LOGIN);
  }
});
