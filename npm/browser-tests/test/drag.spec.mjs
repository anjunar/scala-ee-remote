import { test, expect } from '@playwright/test';

// What is dragged (ARCHITECTURE 16.15): the columns of a table and windows, in a page of the browser's own and in one on a
// server, 20 milliseconds away. The user sees no difference, and the page knows in the end where everything is.

const settled = page => page.waitForFunction(async () => {
  const now = () => [listFixtures.told(0).length, listFixtures.heard(0).length, document.querySelector('#root').innerHTML].join();
  const before = now();
  await new Promise(resolve => setTimeout(resolve, 200));
  return before === now();
}, null, { polling: 1 });

const styles = `
  .ui-window { box-sizing: border-box; border: 1px solid; background: white }
  .ui-window__header { height: 30px; display: flex; justify-content: space-between }
  .ui-window__handle { position: absolute; width: 10px; height: 10px }
  .ui-window__handle--n, .ui-window__handle--s { left: 20px; right: 20px; width: auto }
  .ui-window__handle--e, .ui-window__handle--w { top: 20px; bottom: 20px; height: auto }
  .ui-window__handle--n, .ui-window__handle--ne, .ui-window__handle--nw { top: -5px }
  .ui-window__handle--s, .ui-window__handle--se, .ui-window__handle--sw { bottom: -5px }
  .ui-window__handle--e, .ui-window__handle--ne, .ui-window__handle--se { right: -5px }
  .ui-window__handle--w, .ui-window__handle--nw, .ui-window__handle--sw { left: -5px }
  .ui-table-header-cell { box-sizing: border-box; position: relative }`;

const middle = async at => { const box = await at.boundingBox(); return [box.x + box.width / 2, box.y + box.height / 2]; };
const take = async (page, at) => { await page.mouse.move(...await middle(at)); await page.mouse.down(); };
/** Takes what is there by `x` and `y`, or to the edge of the browser's window, and lets go. */
const drag = async (page, at, x, y) => {
  const [left, top] = await middle(at);
  await take(page, at);
  await page.mouse.move(Math.max(1, left + x / 2), top + y / 2);
  await page.mouse.move(Math.max(1, left + x), top + y);
  await page.mouse.up();
  await settled(page);
};

for (const place of ['local', 'remote']) test.describe(place, () => {
  test.beforeEach(async ({ page }) => {
    page.failures = [];
    page.on('pageerror', error => page.failures.push(String(error)));
    await page.goto('/');
    await page.waitForFunction(() => window.listFixtures);
    await page.addStyleTag({ content: styles });
  });
  test.afterEach(async ({ page }) => expect(page.failures).toEqual([]));

  const open = async (page, kind, delay = 20) => {
    await page.evaluate(([place, kind, delay]) => {
      const root = document.querySelector('#root');
      if (place === 'local') listFixtures.local(root, kind); else listFixtures.remote(root, kind, delay);
    }, [place, kind, delay]);
    await page.waitForSelector('#frame > *');
    await settled(page);
  };
  const header = (page, name) => page.locator('[role=columnheader]', { hasText: name });
  const edge = (page, name) => header(page, name).locator('[role=separator]');
  /** The columns as the page has them, and as they are seen, in their order. */
  const columns = page => page.evaluate(() => {
    const seen = [...document.querySelectorAll('.ui-table-header-cell-leaf')].map(cell => ({ text: `${cell.textContent} ${Math.round(cell.getBoundingClientRect().width)}`, x: cell.getBoundingClientRect().x }));
    if (document.querySelector('.ui-table-view').dir === 'rtl') seen.reverse(); else seen.sort((a, b) => a.x - b.x);
    return { known: [...listFixtures.columns()], seen: seen.map(cell => cell.text) };
  });
  const are = async (page, ...expected) => expect(await columns(page)).toEqual({ known: expected, seen: expected });

  test('a column is as wide as its edge is dragged, within its bounds', async ({ page }) => {
    await open(page, 'table');
    await drag(page, edge(page, 'Name'), 60, 3);
    await are(page, 'Number 100', 'Name 260', 'Done 150', 'Size 150', 'Actions 300');
    expect(await page.locator('.ui-table-cell').nth(1).evaluate(cell => cell.getBoundingClientRect().width)).toBe(260);
    await drag(page, edge(page, 'Name'), -500, 0);
    const least = (await columns(page)).known[1];
    expect(Number(least.split(' ')[1])).toBeLessThan(80);
    await are(page, 'Number 100', least, 'Done 150', 'Size 150', 'Actions 300');
    // The header was not clicked.
    await expect(header(page, 'Number')).not.toHaveAttribute('aria-sort');
  });

  test('a click on the edge of a column changes nothing, and two fit it to what is in it', async ({ page }) => {
    await open(page, 'table');
    await edge(page, 'Name').click();
    await settled(page);
    await are(page, 'Number 100', 'Name 200', 'Done 150', 'Size 150', 'Actions 300');
    await edge(page, 'Name').dblclick();
    await settled(page);
    const { known, seen } = await columns(page);
    expect(known).toEqual(seen);
    const widest = await page.evaluate(() => Math.max(...[...document.querySelectorAll('[aria-colindex="2"]')].map(cell => {
      const range = document.createRange();
      range.selectNodeContents(cell);
      return range.getBoundingClientRect().width;
    })));
    const width = Number(known[1].split(' ')[1]);
    expect(width).toBeLessThan(120);
    expect(width).toBeGreaterThanOrEqual(Math.floor(widest));
  });

  test('columns that share the room give no more than they have', async ({ page }) => {
    await open(page, 'shared-table');
    const before = (await columns(page)).known.map(text => Number(text.split(' ')[1]));
    await drag(page, edge(page, 'Name'), 50, 0);
    const after = (await columns(page)).known.map(text => Number(text.split(' ')[1]));
    expect(after).toEqual([before[0], before[1] + 50, before[2] - 50, before[3], before[4]]);
    await drag(page, edge(page, 'Name'), 400, 0);
    const { known, seen } = await columns(page);
    const last = known.map(text => Number(text.split(' ')[1]));
    expect(seen.map(text => Number(text.split(' ')[1]))).toEqual(last.map(Math.round));
    expect(last[1] + last[2]).toBeCloseTo(before[1] + before[2], 5);
    expect(last[2]).toBeLessThan(80);
  });

  test('a group of columns shares what its edge gives', async ({ page }) => {
    await open(page, 'grouped-table');
    await drag(page, page.locator('.ui-table-header-cell-group [role=separator]'), 40, 0);
    await are(page, 'Number 100', 'Name 200', 'Done 170', 'Size 170', 'Actions 300');
  });

  test('a table from right to left', async ({ page }) => {
    await open(page, 'rtl-table');
    await drag(page, edge(page, 'Name'), -60, 0);
    expect((await columns(page)).known).toEqual(['Number 100', 'Name 260', 'Done 150', 'Size 150', 'Actions 300']);
    expect(await header(page, 'Name').evaluate(cell => cell.getBoundingClientRect().width)).toBe(260);
    await drag(page, header(page, 'Number'), -250, 0);
    expect((await columns(page)).known).toEqual(['Name 260', 'Number 100', 'Done 150', 'Size 150', 'Actions 300']);
  });

  test('a column is taken to another place by its header', async ({ page }) => {
    await open(page, 'loaded-table');
    const names = async () => (await columns(page)).seen.map(text => text.split(' ')[0]).join(' ');
    const [x, y] = await middle(header(page, 'Number'));
    await take(page, header(page, 'Number'));
    await page.mouse.move(x + 3, y);
    await expect(page.locator('.ui-table-column-dragging')).toHaveCount(0);
    await page.mouse.move(x + 220, y);
    await expect(header(page, 'Number')).toHaveClass(/ui-table-column-dragging/);
    await expect(header(page, 'Done')).toHaveClass(/ui-table-column-drop-before/);
    await page.mouse.up();
    await settled(page);
    expect(await names()).toBe('Name Number Done Size Actions');
    await expect(page.locator('.ui-table-column-dragging, .ui-table-column-drop-before')).toHaveCount(0);
    // What moved it did not sort it, and a click does.
    await expect(header(page, 'Number')).not.toHaveAttribute('aria-sort');
    await header(page, 'Number').click();
    await settled(page);
    await expect(header(page, 'Number')).toHaveAttribute('aria-sort', 'ascending');
    // Back again, and beyond the last one that is seen.
    await drag(page, header(page, 'Number'), -200, 0);
    expect(await names()).toBe('Number Name Done Size Actions');
    await page.locator('.ui-table-viewport').evaluate(box => { box.scrollLeft = 1000; });
    await settled(page);
    await drag(page, header(page, 'Done'), 420, 0);
    expect(await names()).toBe('Number Name Size Actions Done');
  });

  test('Escape, and letting go somewhere else, leave a column where it is', async ({ page }) => {
    await open(page, 'table');
    const [x, y] = await middle(header(page, 'Number'));
    await take(page, header(page, 'Number'));
    await page.mouse.move(x + 200, y);
    await page.keyboard.press('Escape');
    await expect(page.locator('.ui-table-column-dragging, .ui-table-column-drop-before')).toHaveCount(0);
    await page.mouse.move(x + 210, y);
    await page.mouse.up();
    await drag(page, header(page, 'Number'), 200, 150);
    await are(page, 'Number 100', 'Name 200', 'Done 150', 'Size 150', 'Actions 300');
  });

  // The viewport is 600 by 400 pixels at 8, 8.
  const openWindow = async (page, isCentered, growsAlone = false) => {
    await open(page, 'windows');
    await page.evaluate(([isCentered, growsAlone]) => listFixtures.openWindow(isCentered, growsAlone), [isCentered, growsAlone]);
    await page.waitForSelector('.ui-window');
    await settled(page);
    return page.locator('.ui-window');
  };
  const isAt = async (page, left, top, width, height) => {
    expect(await page.evaluate(() => {
      const box = document.querySelector('.ui-window').getBoundingClientRect();
      const around = document.querySelector('.ui-window').parentElement.getBoundingClientRect();
      return [box.x - around.x, box.y - around.y, box.width, box.height];
    })).toEqual([left, top, width, height]);
    const known = await page.evaluate(() => [...listFixtures.window()]);
    expect(known.slice(0, 3)).toEqual([left, top, width]);
  };

  test('a window opens where it belongs, and is moved by its header as far as it stays in sight', async ({ page }) => {
    const window = await openWindow(page, true);
    await isAt(page, 100, 100, 400, 200);
    const bar = window.locator('.ui-window__header');
    await drag(page, bar, 40, 30);
    await isAt(page, 140, 130, 400, 200);
    await drag(page, bar, -400, 500);
    await isAt(page, 8, 192, 400, 200);
    // A button in it is no place to take it by.
    await drag(page, window.locator('.ui-window__header button'), 50, -50);
    await page.evaluate(() => listFixtures.moveWindow(33));
    await settled(page);
    await expect(window).toHaveCount(1);
    await isAt(page, 33, 192, 400, 200);
  });

  test('a window is made larger and smaller at its edges and corners', async ({ page }) => {
    const window = await openWindow(page, true);
    const at = name => window.locator(`.ui-window__handle--${name}`);
    await drag(page, at('se'), 50, 40);
    await isAt(page, 100, 100, 450, 360);
    await drag(page, at('e'), 500, 0);
    await isAt(page, 100, 100, 492, 360);
    await drag(page, at('w'), -40, 10);
    await isAt(page, 60, 100, 532, 360);
    await drag(page, at('nw'), 300, -20);
    await isAt(page, 232, 80, 360, 380);
  });

  test('a window that is as high as its content stays in the middle, until the user has moved it', async ({ page }) => {
    const window = await openWindow(page, true, true);
    const top = async () => (await window.boundingBox()).y - 8;
    const height = async () => (await window.boundingBox()).height;
    const first = await height();
    expect(Math.abs(await top() - (400 - first) / 2)).toBeLessThanOrEqual(1);
    await page.evaluate(() => listFixtures.fillWindow(6));
    await settled(page);
    expect(await height()).toBe(first + 100);
    expect(Math.abs(await top() - (300 - first) / 2)).toBeLessThanOrEqual(1);
    await drag(page, window.locator('.ui-window__header'), 20, -60);
    const moved = await top();
    await page.evaluate(() => listFixtures.fillWindow(3));
    await settled(page);
    expect(await top()).toBe(moved);
    expect((await page.evaluate(() => [...listFixtures.window()])).slice(0, 2)).toEqual([120, moved]);
  });

  test('a window that does not fit any more comes back into sight', async ({ page }) => {
    await page.setViewportSize({ width: 700, height: 500 });
    const window = await openWindow(page, false);
    await isAt(page, 72, 72, 400, 200);
    await drag(page, window.locator('.ui-window__header'), 100, 90);
    await isAt(page, 172, 162, 400, 200);
    await page.setViewportSize({ width: 500, height: 300 });
    await settled(page);
    await isAt(page, 84, 84, 400, 200);
  });
});

/** What the server has heard of the column with this number, since it had been told `from` messages. */
const told = (page, from, column) => page.evaluate(([from, column]) => listFixtures.told(from).flatMap(text => JSON.parse(text).news ?? [])
  .filter(news => news.length === 4 && news[1] === column).map(news => news.slice(2)), [from, column]);

test('what is dragged follows the pointer, and not the server\'s answer', async ({ page }) => {
  await page.goto('/');
  await page.waitForFunction(() => window.listFixtures);
  await page.addStyleTag({ content: styles });
  await page.evaluate(() => listFixtures.remote(document.querySelector('#root'), 'table', 20));
  await page.waitForSelector('.ui-table-header-cell');
  await settled(page);
  await page.evaluate(() => listFixtures.delay(150));
  const name = page.locator('.ui-table-header-cell').nth(1);
  const width = () => name.evaluate(cell => Math.round(cell.getBoundingClientRect().width));
  const from = await page.evaluate(() => listFixtures.told(0).length);
  const [x, y] = await middle(name.locator('[role=separator]'));
  await page.mouse.move(x, y);
  await page.mouse.down();
  const seen = [];
  const begun = Date.now();
  for (let i = 1; i <= 40; i++) {
    await page.mouse.move(x + i * 3, y);
    await page.waitForTimeout(15);
    seen.push(await width() - 200 - i * 3);
  }
  await page.mouse.up();
  const most = (Date.now() - begun) / 100 + 2;
  // Not once did an answer to an earlier place throw it back.
  expect(seen.filter(difference => difference !== 0)).toEqual([]);
  await settled(page);
  expect(await width()).toBe(320);
  expect((await page.evaluate(() => [...listFixtures.columns()]))[1]).toBe('Name 320');
  // Of forty moves the server hears one in a tenth of a second, and the last for certain.
  const news = await told(page, from, 2);
  expect(news.length).toBeLessThan(most);
  expect(news.at(-1)).toEqual([0, 320]);
});

test('a window that the user has in their hands is moved by nobody else', async ({ page }) => {
  await page.goto('/');
  await page.waitForFunction(() => window.listFixtures);
  await page.addStyleTag({ content: styles });
  await page.evaluate(() => listFixtures.remote(document.querySelector('#root'), 'windows', 20));
  await page.waitForSelector('#frame > *');
  await page.evaluate(() => listFixtures.openWindow(true, false));
  await page.waitForSelector('.ui-window');
  await settled(page);
  const left = () => page.locator('.ui-window').evaluate(element => element.style.left);
  const [x, y] = await middle(page.locator('.ui-window__header'));
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x + 30, y);
  await page.evaluate(() => listFixtures.moveWindow(20));
  await settled(page);
  expect(await left()).toBe('130px');
  await page.mouse.up();
  await settled(page);
  expect([await left(), await page.evaluate(() => listFixtures.window()[0])]).toEqual(['130px', 130]);
  await page.evaluate(() => listFixtures.moveWindow(20));
  await expect.poll(left).toBe('20px');
});

test('what is dragged without a connection is where it was put once there is one', async ({ page }) => {
  await page.goto('/');
  await page.waitForFunction(() => window.listFixtures);
  await page.addStyleTag({ content: styles });
  await page.evaluate(() => listFixtures.remote(document.querySelector('#root'), 'table', 20));
  await page.waitForSelector('.ui-table-header-cell');
  await settled(page);
  await page.evaluate(() => listFixtures.cut(false));
  await expect(page.locator('html')).toHaveAttribute('data-ui-remote', 'lost');
  await drag(page, page.locator('.ui-table-header-cell').nth(1).locator('[role=separator]'), 50, 0);
  await drag(page, page.locator('.ui-table-header-cell').nth(2).locator('[role=separator]'), 30, 0);
  await drag(page, page.locator('.ui-table-header-cell').first(), 250, 0);
  await page.evaluate(() => listFixtures.reach());
  await expect(page.locator('html')).toHaveAttribute('data-ui-remote', 'connected', { timeout: 20000 });
  await settled(page);
  expect(await page.evaluate(() => [...listFixtures.columns()])).toEqual(['Name 250', 'Number 100', 'Done 180', 'Size 150', 'Actions 300']);
});
