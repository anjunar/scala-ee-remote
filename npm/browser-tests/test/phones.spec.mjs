import { devices } from '@playwright/test';
import { test as base, expect } from '../strict.mjs';
import { network } from '../network.mjs';

// The same pages on a phone, 100 ms away: a small window, fingers instead of a mouse. Chromium as a Pixel, WebKit as an
// iPhone; Firefox cannot be asked to be one. A finger that moves is the browser's own, which only Chromium takes
// (Input.dispatchTouchEvent): it scrolls where the page lets it.

const phone = name => { const { defaultBrowserType, ...options } = devices[name]; return options; };
const test = base.extend({
  net: async ({}, use) => { const net = await network(); net.latency = 100; await use(net); net.close(); },
  contextOptions: async ({ browserName }, use) => use(browserName === 'webkit' ? phone('iPhone 15') : browserName === 'chromium' ? phone('Pixel 7') : {}),
});
test.skip(({ browserName }) => browserName === 'firefox', 'It has no phones.');

async function open(page, net, path) {
  await page.goto(`${net.address}/open/${path}`);
  await expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-state', 'connected');
}
const box = target => target.evaluate(it => { const { left, top, width, height } = it.getBoundingClientRect(); return { left, top, width, height }; });
// What is wider than the phone makes Chromium's window wider, zoomed out: the phone is what counts.
const isInSight = async (page, target) => {
  const { left, top, width, height } = await box(target);
  const { width: wide, height: high } = page.viewportSize();
  return left >= 0 && top >= 0 && left + width <= wide + 0.5 && top + height <= high + 0.5;
};

/** A finger at the screen. */
async function finger(page) {
  const session = await page.context().newCDPSession(page);
  const touch = (type, ...at) => session.send('Input.dispatchTouchEvent', { type, touchPoints: at });
  return {
    async drag(from, across, down, steps = 12) {
      await touch('touchStart', from);
      for (let step = 1; step <= steps; step++) {
        await touch('touchMove', { x: from.x + across * step / steps, y: from.y + down * step / steps });
        await page.waitForTimeout(12);
      }
      await touch('touchEnd');
    },
  };
}

test('a form is filled in, and nothing is wider than the phone', async ({ page, net }) => {
  await open(page, net, '');
  await page.locator('#name').tap();
  await expect(page.locator('#name')).toBeFocused();
  await page.keyboard.type('Ada');
  await expect(page.locator('#greeting')).toHaveText('Hello Ada');
  await page.locator('#add').tap();
  await expect(page.locator('#count')).toHaveText('1');
  // The connection goes, and the notice is in sight.
  net.cut();
  const notice = page.locator('.scala-ee-remote-notice');
  await expect(notice).toBeVisible();
  expect(await isInSight(page, notice)).toBe(true);
  net.isCut = false;
  await expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-state', 'connected', { timeout: 15000 });
  await page.locator('#add').tap();
  await expect(page.locator('#count')).toHaveText('2');
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(page.viewportSize().width);
});

test('a window has room on the phone, and the list of a combo box too', async ({ page, net }) => {
  await open(page, net, 'windows');
  await page.locator('#open').tap();
  const window_ = page.locator('.ui-window');
  await expect(window_).toBeVisible();
  await expect.poll(() => isInSight(page, window_)).toBe(true);
  await page.locator('#in-window').tap();
  await page.keyboard.type('hello');
  await expect(page.locator('#in-window')).toHaveValue('hello');
  // The phone is turned.
  const size = page.viewportSize();
  await page.setViewportSize({ width: size.height, height: size.width });
  await expect.poll(() => isInSight(page, window_)).toBe(true);
  await page.setViewportSize(size);

  await open(page, net, 'editors');
  await page.locator('.ui-combo-box').last().tap();
  const list = page.locator('.scalajs-ui-viewport-overlay');
  await expect(list.getByText('Fruit 1', { exact: true })).toBeVisible();
  const { left, width } = await box(list);
  expect(left).toBeGreaterThanOrEqual(0);
  expect(left + width).toBeLessThanOrEqual(await page.evaluate(() => document.documentElement.scrollWidth));
  await list.getByText('Fruit 3', { exact: true }).tap();
  await expect(page.locator('#fruit')).toHaveText('Fruit 3');
});

test('a finger moves a window and makes it larger, and scrolls nothing meanwhile', async ({ page, net, browserName }) => {
  test.skip(browserName !== 'chromium', 'The finger is Chromium\'s.');
  await page.setViewportSize({ width: 800, height: 900 });
  await open(page, net, 'windows');
  await page.locator('#open').tap();
  const window_ = page.locator('.ui-window');
  await expect(window_).toBeVisible();
  const hand = await finger(page);
  const first = await box(window_);
  await hand.drag({ x: first.left + 60, y: first.top + 18 }, 80, 60);
  const moved = await box(window_);
  expect(Math.abs(moved.left - first.left - 80)).toBeLessThan(1.5);
  expect(Math.abs(moved.top - first.top - 60)).toBeLessThan(1.5);
  await hand.drag({ x: moved.left + moved.width + 5, y: moved.top + moved.height + 5 }, 40, 30);
  await expect(page.locator('#place')).toContainText(' 560 390');
  expect(await page.evaluate(() => scrollX + scrollY)).toBe(0);
});

test('a finger scrolls a table, makes a column wider and takes one to another place', async ({ page, net, browserName }) => {
  test.skip(browserName !== 'chromium', 'The finger is Chromium\'s.');
  await page.setViewportSize({ width: 800, height: 900 });
  await open(page, net, 'tables');
  const hand = await finger(page);
  const viewport = page.locator('.ui-table-viewport').first();
  await expect(viewport.locator('[role=row]').first()).toBeVisible(); // connected is before the page is seen
  const at = await box(viewport);
  const middle = { x: at.left + 200, y: at.top + at.height - 30 };
  for (let turn = 0; turn < 4; turn++) await hand.drag(middle, 0, -Math.min(300, at.height - 60));
  await expect.poll(() => viewport.evaluate(it => it.scrollTop)).toBeGreaterThan(400);
  // What is seen by then is there.
  await expect.poll(() => viewport.evaluate(it => {
    const { top, bottom } = it.getBoundingClientRect();
    const rows = [...it.querySelectorAll('[role=row]')].map(row => row.getBoundingClientRect()).filter(row => row.bottom > top && row.top < bottom);
    return rows.reduce((sum, row) => sum + Math.min(row.bottom, bottom) - Math.max(row.top, top), 0) / (bottom - top);
  })).toBeGreaterThan(0.9);

  const handle = await box(page.locator('[role=separator]').nth(1));
  await hand.drag({ x: handle.left + handle.width / 2, y: handle.top + handle.height / 2 }, 60, 0);
  await expect(page.locator('#widths')).toContainText('Name 240');

  const headers = page.locator('[role=columnheader]');
  const [from, to] = [await box(headers.nth(0)), await box(headers.nth(2))];
  await hand.drag({ x: from.left + 20, y: from.top + 10 }, to.left + to.width - 20 - from.left - 20, 0, 20);
  await expect(page.locator('#widths')).toHaveText('Name 240, Town 160, Number 100, Note 260');
});
