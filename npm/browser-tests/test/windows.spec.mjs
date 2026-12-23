import { test as base, expect } from '../strict.mjs';
import { network } from '../network.mjs';

// Windows that the user moves, and what is edited in place (remote-tests TestTables). 100 ms there and back.

const test = base.extend({
  net: async ({}, use) => { const net = await network(); net.latency = 100; await use(net); net.close(); },
});
async function open(page, net, path) {
  await page.goto(`${net.address}/open/${path}`);
  await expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-state', 'connected');
}
const box = target => target.evaluate(it => { const { left, top, width, height } = it.getBoundingClientRect(); return { left, top, width, height }; });

// Playwright's two clicks are two single ones to a Firefox that it drives over BiDi.
const twice = async target => {
  if (test.info().project.name !== 'firefox') return target.dblclick();
  await target.click();
  await target.dispatchEvent('dblclick', { detail: 2 });
};

test('a window is in the middle, is dragged without a jerk, and is made larger', async ({ page, net }) => {
  await open(page, net, 'windows');
  await page.locator('#open').click();
  const window_ = page.locator('.ui-window');
  await expect(window_).toBeVisible();
  const first = await box(window_);
  const size = await page.evaluate(() => [document.documentElement.clientWidth, document.documentElement.clientHeight]);
  expect(Math.abs(first.left + first.width / 2 - size[0] / 2)).toBeLessThan(12);
  expect(first.width).toBe(520);

  await page.evaluate(() => {
    window.places = [];
    const it = document.querySelector('.ui-window');
    const look = () => { places.push(it.getBoundingClientRect().left); requestAnimationFrame(look); };
    look();
  });
  const at = { x: first.left + 60, y: first.top + 18 };
  await page.mouse.move(at.x, at.y);
  await page.mouse.down();
  for (let by = 5; by <= 150; by += 5) {
    await page.mouse.move(at.x + by, at.y + by / 2);
    expect(Math.abs((await box(window_)).left - first.left - by)).toBeLessThan(1.5);
    await page.waitForTimeout(8);
  }
  await page.mouse.up();
  const moved = await box(window_);
  await expect(page.locator('#place')).toHaveText(await window_.evaluate(it => ['left', 'top', 'width', 'height'].map(name => parseInt(it.style[name])).join(' ')));
  await page.waitForTimeout(300);
  expect(await box(window_)).toEqual(moved);
  const places = await page.evaluate(() => places);
  for (let index = 1; index < places.length; index++) expect(places[index], 'never back').toBeGreaterThanOrEqual(places[index - 1]);

  // Its lower right corner.
  const corner = { x: moved.left + moved.width + 5, y: moved.top + moved.height + 5 };
  await page.mouse.move(corner.x, corner.y);
  await page.mouse.down();
  await page.mouse.move(corner.x + 40, corner.y + 30, { steps: 4 });
  await page.mouse.up();
  await expect(page.locator('#place')).toContainText(' 560 390');
  // What is in it is a page like any other.
  await page.locator('#in-window').fill('hello');
  await page.locator('#to-corner').click();
  await expect.poll(async () => (await window_.evaluate(it => it.style.left + it.style.top))).toBe('10px20px');
  await expect(page.locator('#in-window')).toHaveValue('hello');
  await page.getByRole('button', { name: 'close' }).click();
  await expect(window_).toHaveCount(0);
});

test('a window stays in sight, and in the middle when there is more in it', async ({ page, net }) => {
  await open(page, net, 'windows');
  await page.locator('#open-fitting').click();
  const window_ = page.locator('.ui-window');
  await expect(window_).toBeVisible();
  const middle = async () => { const { top, height } = await box(window_); return top + height / 2; };
  const [first, at] = [await box(window_), await middle()];
  await page.locator('#more').click();
  await expect.poll(async () => (await box(window_)).height).toBeGreaterThan(first.height + 100);
  await expect.poll(async () => Math.abs(await middle() - at)).toBeLessThan(2);
  await page.setViewportSize({ width: 700, height: 500 });
  const isInSight = async () => { const { left, top, width, height } = await box(window_); return left >= 0 && top >= 0 && left + width <= 700 && top + height <= 500; };
  await expect.poll(isInSight).toBe(true);
});

test('the cells of a table are edited in place', async ({ page, net }) => {
  test.slow();
  await open(page, net, 'editors');
  const cell = (row, column) => page.locator('.ui-table-row').nth(row).locator('[role=gridcell]').nth(column);
  const isRow = (index, text) => expect(page.locator(`#row-${index}`)).toHaveText(text);
  await twice(cell(0, 0));
  await expect(page.locator('.ui-table-text-field-cell__editor')).toBeFocused();
  await page.keyboard.type('Grace');
  await page.keyboard.press('Enter');
  await isRow(0, 'Grace false author Backlog 42');
  await expect(page.locator('.ui-table-view').first()).toBeFocused();
  await page.keyboard.press('F2');
  await expect(page.locator('.ui-table-text-field-cell__editor')).toBeFocused();
  await page.keyboard.type('Hedy');
  await page.keyboard.press('Escape');
  await expect(page.locator('.ui-table-text-field-cell__editor')).toHaveCount(0);
  await isRow(0, 'Grace false author Backlog 42');

  await cell(0, 1).locator('input').click();
  await isRow(0, 'Grace true author Backlog 42');

  await twice(cell(0, 2));
  await expect(page.locator('select')).toBeFocused();
  await page.locator('select').selectOption('1');
  await isRow(0, 'Grace true editor Backlog 42');
  await expect(page.locator('.ui-table-view').first()).toBeFocused();

  await twice(cell(1, 3));
  await page.locator('.scalajs-ui-viewport-overlay').getByText('Archive').click();
  await isRow(1, 'Bea false author Archive 42');

  await twice(cell(1, 4));
  await expect(page.locator('.ui-table-text-field-cell__editor')).toBeFocused();
  await page.keyboard.type('many');
  await page.keyboard.press('Enter');
  await expect(page.getByText('A whole number')).toBeVisible();
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type('43');
  await page.keyboard.press('Enter');
  await isRow(1, 'Bea false author Archive 43');
});

test('the list of a combo box is at its field, as wide, and scrolls', async ({ page, net }) => {
  await open(page, net, 'editors');
  const field = page.locator('.ui-combo-box').last();
  await field.click();
  const list = page.locator('.scalajs-ui-viewport-overlay');
  await expect(list.getByText('Fruit 1', { exact: true })).toBeVisible();
  const [at, below] = [await box(field), await box(list)];
  expect(Math.abs(at.left - below.left)).toBeLessThan(2);
  expect(Math.min(Math.abs(at.top + at.height - below.top), Math.abs(below.top + below.height - at.top))).toBeLessThan(12);
  await list.locator('.ui-table-viewport').evaluate(viewport => { viewport.scrollTop = 1e6; });
  await list.getByText('Fruit 200', { exact: true }).click();
  await expect(page.locator('#fruit')).toHaveText('Fruit 200');
  await expect(list).toHaveCount(0);
});

test('the keys of a calendar take the focus into the next month', async ({ page, net }) => {
  await open(page, net, 'editors');
  const focused = () => page.evaluate(() => document.activeElement.getAttribute('data-date'));
  await page.locator('[data-date="2026-12-31"]').focus();
  await page.keyboard.press('ArrowRight');
  await expect.poll(focused).toBe('2027-01-01');
  await page.keyboard.press('PageDown');
  await expect.poll(focused).toBe('2027-02-01');
});

test('a window is where it belongs in a viewport that a style sheet has taken the position from', async ({ page, net }) => {
  await open(page, net, 'windows');
  const place = async position => {
    await page.locator('.scalajs-ui-viewport').evaluate((it, position) => { it.style.position = position; it.style.marginTop = '80px'; }, position);
    await page.locator('#open').click();
    const window_ = page.locator('.ui-window');
    await expect(window_).toBeVisible();
    const at = await box(window_);
    await page.getByRole('button', { name: 'close' }).click();
    await expect(window_).toHaveCount(0);
    return at;
  };
  const there = await place('relative');
  expect(await place('static')).toEqual(there);
});
