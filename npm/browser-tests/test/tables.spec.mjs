import { test as base, expect } from '../strict.mjs';
import { network } from '../network.mjs';

// Tables and lists that scroll in the browser and have their rows on the server, and columns that the user drags
// (remote-tests TestTables). The network takes 100 ms there and back.

const test = base.extend({
  net: async ({}, use) => { const net = await network(); net.latency = 100; await use(net); net.close(); },
});
const connected = page => expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-state', 'connected');
const viewport = page => page.locator('.ui-table-viewport, .ui-virtual-list-viewport');
const row = (page, number) => page.locator('[role=row]').filter({ has: page.getByText(`Person ${number}`, { exact: true }) });
async function open(page, net, path) {
  await page.goto(`${net.address}/open/${path}`);
  await connected(page);
  await expect(page.getByText('Person 0', { exact: path !== 'list' }).first()).toBeVisible();
}
/** Whether the viewport shows rows everywhere, and which. */
const seen = page => viewport(page).evaluate(viewport => {
  const area = viewport.getBoundingClientRect();
  const rows = [...viewport.querySelectorAll('.ui-table-row-slot, .ui-virtual-list-cell')].map(row => ({ rect: row.getBoundingClientRect(), text: row.textContent }))
    .filter(({ rect }) => rect.bottom > area.top + 1 && rect.top < area.top + viewport.clientHeight - 1).sort((a, b) => a.rect.top - b.rect.top);
  let to = area.top + 1;
  for (const { rect } of rows) if (rect.top <= to + 1) to = Math.max(to, rect.bottom);
  return {
    isFull: to >= area.top + viewport.clientHeight - 1, numbers: rows.map(({ text }) => +(/Person (\d+)/.exec(text)?.[1] ?? -1)),
    top: viewport.scrollTop,
  };
});
const isSettled = async page => {
  await expect.poll(async () => { const { isFull, numbers } = await seen(page); return isFull && !numbers.includes(-1); }).toBe(true);
  return seen(page);
};

test('a table of 5000 rows scrolls, and asks for what is seen', async ({ page, net }) => {
  await open(page, net, 'tables');
  await expect(page.locator('.ui-virtualized-footer')).toHaveCount(0);
  const nodes = await page.locator('[role=gridcell]').count();
  for (const top of [600, 5000, 80000, 159000, 40]) {
    await viewport(page).evaluate((viewport, top) => { viewport.scrollTop = top; }, top);
    const { numbers, top: now } = await isSettled(page);
    expect(now).toBe(top);
    expect(Math.abs(numbers[0] - Math.floor(top / 32))).toBeLessThanOrEqual(1);
  }
  await viewport(page).evaluate(viewport => { viewport.scrollTop = 1e9; });
  expect((await isSettled(page)).numbers.at(-1)).toBe(4999);
  // The browser has the rows that are seen, and some around them.
  expect(await page.locator('[role=gridcell]').count()).toBeLessThan(nodes * 3);
  expect(+await page.locator('#asked').textContent()).toBeLessThan(16);
  await expect(page.locator('.ui-table-view')).toHaveAttribute('aria-rowcount', '5001');
});

test('a table over a database of 100,000 rows goes anywhere, in any order', async ({ page, net }) => {
  await page.goto(`${net.address}/open/tasks`);
  await connected(page);
  const shows = async (first, last) => {
    await expect(page.getByText(`Task ${String(last).padStart(7, '0')}`, { exact: true })).toBeVisible();
    const { isFull } = await seen(page);
    expect(isFull).toBe(true);
    await expect(page.getByText(`Task ${String(first).padStart(7, '0')}`, { exact: true })).toBeInViewport();
  };
  await shows(1, 10);
  await page.click('#end');
  await shows(99991, 100000);
  await page.click('#middle');
  await shows(50001, 49995);
  await page.getByRole('columnheader', { name: 'Title' }).click(); // as they are
  await shows(1, 10);
  await page.getByRole('columnheader', { name: 'Title' }).click();
  await shows(100000, 99991);
  // Of 100,000 rows the page has asked for some hundred, and the browser has three screens.
  expect(+await page.locator('#asked').textContent()).toBeLessThan(10);
  expect(await page.locator('.ui-table-row-slot').count()).toBeLessThan(60);
  await expect(page.locator('.ui-table-view')).toHaveAttribute('aria-rowcount', '100001');
});

test('the wheel, and the header goes with the columns', async ({ page, net }) => {
  await open(page, net, 'tables');
  await viewport(page).hover();
  for (let turn = 0; turn < 12; turn++) { await page.mouse.wheel(0, 240); await page.waitForTimeout(40); }
  expect((await isSettled(page)).numbers[0]).toBeGreaterThan(60);
  await viewport(page).evaluate(viewport => { viewport.scrollLeft = 60; });
  await page.waitForTimeout(50);
  const [head, cell] = await page.evaluate(() => ['[role=columnheader]', '[role=gridcell]'].map(name => document.querySelector(name).getBoundingClientRect().left));
  expect(Math.abs(head - cell)).toBeLessThan(1.5);
});

test('rows of their own heights stay where they are while others come', async ({ page, net }) => {
  test.slow();
  await open(page, net, 'rows');
  await isSettled(page);
  const place = number => row(page, number).evaluate(row => row.getBoundingClientRect().top);
  for (let step = 0; step < 14; step++) {
    const down = step < 9;
    const { numbers } = await isSettled(page);
    // A row that is seen before and after.
    const kept = numbers[down ? numbers.length - 2 : 1];
    const before = await place(kept);
    const distance = await viewport(page).evaluate((viewport, by) => { const from = viewport.scrollTop; viewport.scrollBy(0, by); return viewport.scrollTop - from; }, down ? 180 : -180);
    await page.waitForTimeout(300);
    expect(Math.abs(await place(kept) - (before - distance)), `row ${kept} in step ${step}`).toBeLessThan(2);
    await isSettled(page);
  }
  await page.locator('#go').click();
  await expect(row(page, 3000)).toBeInViewport();
  await isSettled(page);
});

for (const [kind, what] of [['grown', 'the window'], ['boxed', 'a box around it']]) {
  test(`a table without a height is scrolled by ${what}`, async ({ page, net }) => {
    test.slow();
    await open(page, net, kind);
    // What shows the rows, and which of them it shows.
    const by = distance => page.evaluate(distance => {
      const box = document.querySelector('#boxed') ?? document.documentElement;
      const from = box.scrollTop;
      box.scrollTop += distance;
      return box.scrollTop - from;
    }, distance);
    const shown = () => page.evaluate(() => {
      const box = document.querySelector('#boxed')?.getBoundingClientRect() ?? { top: 0, bottom: innerHeight };
      const table = document.querySelector('.ui-table-viewport').getBoundingClientRect();
      const [top, bottom] = [Math.max(box.top, table.top), Math.min(box.bottom, table.bottom)];
      const rows = [...document.querySelectorAll('.ui-table-row-slot')].map(row => ({ rect: row.getBoundingClientRect(), text: row.textContent }))
        .filter(({ rect }) => rect.bottom > top + 1 && rect.top < bottom - 1).sort((a, b) => a.rect.top - b.rect.top);
      let to = top + 1;
      for (const { rect } of rows) if (rect.top <= to + 1) to = Math.max(to, rect.bottom);
      return { isFull: to >= bottom - 1, numbers: rows.map(({ text }) => +(/Person (\d+)/.exec(text)?.[1] ?? -1)) };
    });
    const settled = async () => {
      await expect.poll(async () => { const { isFull, numbers } = await shown(); return isFull && !numbers.includes(-1); }).toBe(true);
      return (await shown()).numbers;
    };
    expect((await settled())[0]).toBe(0);
    await by(60000);
    expect((await settled())[0]).toBeGreaterThan(1000);
    expect(await page.locator('.ui-table-row-slot').count()).toBeLessThan(120); // those of the window, and some 25 on either side
    // Rows that nobody has seen come in above, and are higher than thought.
    const place = number => row(page, number).evaluate(row => row.getBoundingClientRect().top);
    for (let step = 0; step < 8; step++) {
      const kept = (await settled())[1];
      const before = await place(kept);
      const distance = await by(-180);
      await page.waitForTimeout(300);
      expect(Math.abs(await place(kept) - (before - distance)), `row ${kept} in step ${step}`).toBeLessThan(2);
    }
    await by(1e9);
    await expect.poll(async () => { await by(1e9); return (await settled()).at(-1); }).toBe(4999);
    await page.locator('#go').evaluate(button => button.click());
    await expect(row(page, 3000)).toBeInViewport();
    expect(await settled()).toContain(3000);
    await by(-1e9);
    await expect.poll(async () => (await settled())[0]).toBe(0);
  });
}

test('a column is dragged without a jerk, and the server knows its width then', async ({ page, net }) => {
  await open(page, net, 'tables');
  const handle = page.locator('[role=separator]').nth(1);
  const header = page.locator('[role=columnheader]').nth(1);
  const cell = page.locator('[role=gridcell]').nth(1);
  const width = target => target.evaluate(it => it.getBoundingClientRect().width);
  const from = await width(header);
  expect(from).toBe(180);
  await page.evaluate(() => {
    window.widths = [];
    const header = document.querySelectorAll('[role=columnheader]')[1], cell = document.querySelectorAll('[role=gridcell]')[1];
    const look = () => { widths.push([header.getBoundingClientRect().width, cell.getBoundingClientRect().width]); requestAnimationFrame(look); };
    look();
  });
  const box = await handle.boundingBox();
  const at = { x: box.x + box.width / 2, y: box.y + box.height / 2 };
  await page.mouse.move(at.x, at.y);
  await page.mouse.down();
  for (let by = 4; by <= 160; by += 4) {
    await page.mouse.move(at.x + by, at.y);
    // At once, and not after the server's answer.
    expect(await width(header)).toBeCloseTo(from + by, 0);
    await page.waitForTimeout(8);
  }
  await page.mouse.up();
  await expect(page.locator('#widths')).toContainText('Name 340');
  await page.waitForTimeout(300);
  expect(await width(header)).toBe(340);
  expect(await width(cell)).toBe(340);
  const widths = await page.evaluate(() => widths);
  for (let index = 1; index < widths.length; index++) expect(widths[index][0], 'never back').toBeGreaterThanOrEqual(widths[index - 1][0]);
  widths.forEach(([head, body], index) => expect(Math.abs(head - body), `in ${index} of ${widths.length}`).toBeLessThan(0.6));
  expect(widths.length).toBeGreaterThan(10);

  // As far as the column goes, and by the keyboard.
  await handle.focus();
  await page.keyboard.press('ArrowLeft');
  await expect(page.locator('#widths')).toContainText('Name 330');
  await page.keyboard.press('Enter');
  await expect(page.locator('#widths')).not.toContainText('Name 330');
  expect(await width(header)).toBeLessThan(150);
});

test('a column goes to another place, and one is hidden by the menu', async ({ page, net }) => {
  await open(page, net, 'tables');
  const headers = page.locator('[role=columnheader]');
  const [from, to] = [await headers.nth(0).boundingBox(), await headers.nth(2).boundingBox()];
  await page.mouse.move(from.x + 20, from.y + 10);
  await page.mouse.down();
  await page.mouse.move(from.x + 60, from.y + 10, { steps: 4 });
  await page.mouse.move(to.x + to.width - 20, to.y + 10, { steps: 6 });
  await page.mouse.up();
  await expect(page.locator('#widths')).toHaveText('Name 180, Town 160, Number 100, Note 260');
  await expect(page.locator('[role=row]').nth(1).locator('[role=gridcell]').first()).toHaveText('Person 0');

  await page.locator('.ui-table-column-menu-button').click();
  await expect(page.getByRole('menuitemcheckbox', { name: 'Name' })).toBeFocused();
  await page.getByRole('menuitemcheckbox', { name: 'Town' }).click();
  await expect(headers).toHaveCount(3);
  await page.keyboard.press('Escape');
  await expect(page.locator('[role=menu]')).toHaveCount(0);
  await expect(page.locator('.ui-table-column-menu-button')).toBeFocused();
});

test('a row is selected with the pointer and the keys, and comes into sight', async ({ page, net }) => {
  await open(page, net, 'tables');
  await row(page, 3).locator('[role=gridcell]').nth(1).click();
  await expect(page.locator('#selected')).toHaveText('3');
  await expect(page.locator('.ui-table-view')).toBeFocused();
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('ArrowDown');
  await expect(page.locator('#selected')).toHaveText('5');
  await expect(row(page, 5)).toHaveAttribute('aria-selected', 'true');
  await page.keyboard.press('End');
  await expect(row(page, 4999)).toBeInViewport();
  await expect(page.locator('#selected')).toHaveText('4999');
  await page.keyboard.press('Home');
  await expect(row(page, 0)).toBeInViewport();
  await page.locator('#go').click();
  await expect(row(page, 3000)).toBeInViewport();
  await isSettled(page);
});

test('a list scrolls as well', async ({ page, net }) => {
  await open(page, net, 'list');
  await isSettled(page);
  for (const top of [900, 60000, 20]) {
    await viewport(page).evaluate((viewport, top) => { viewport.scrollTop = top; }, top);
    await isSettled(page);
  }
  await page.locator('#go').click();
  await expect(page.locator('.ui-virtual-list-cell').filter({ hasText: 'Person 3000:' })).toBeInViewport();
  await isSettled(page);
});
