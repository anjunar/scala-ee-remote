import { test, expect } from '@playwright/test';

// The virtual lists in a browser (ListFixtures): their components are in the page itself, or on a server whose page the
// browser shows (ARCHITECTURE 16), 20 milliseconds away. A user sees no difference but the time it takes.

const number = text => Number(text.split(' ')[1]);

const viewport = { list: '.ui-virtual-list-viewport', grid: '.ui-data-grid-viewport', table: '.ui-table-viewport' };
// Nothing has changed for a while, which is longer where messages are on their way. A browser tells that something was
// scrolled with its next frame, and some take several frames for a turn of the wheel.
const settled = page => page.waitForFunction(async () => {
  const messages = () => listFixtures.told(0).length + listFixtures.heard(0).length;
  const places = () => [...document.querySelectorAll('#frame *')].map(element => element.scrollTop).filter(top => top > 0).join();
  const now = () => [messages(), listFixtures.loaded().length, places(), document.querySelector('#root').innerHTML].join();
  const frames = async count => { for (let i = 0; i < count; i++) await new Promise(requestAnimationFrame); };
  await frames(2);
  const before = now();
  await new Promise(resolve => setTimeout(resolve, messages() > 0 ? 200 : 90));
  await frames(4);
  return before === now();
}, null, { polling: 1 });
// Turns the wheel over `scroller`, and waits until that has scrolled it. WebKit does it in steps and beside the page's own
// work: it is over when nothing has moved for a third of a second and for ten frames.
const turn = async (page, scroller, by) => {
  const top = () => page.locator(scroller).evaluate(box => box.scrollTop);
  const before = await top();
  await page.mouse.move(300, 200);
  await page.mouse.wheel(0, by);
  await expect.poll(top).not.toBe(before);
  await page.locator(scroller).evaluate(async box => {
    let [at, since, frames] = [box.scrollTop, performance.now(), 0];
    const [begun, places] = [since, [at]];
    while (frames < 10 || performance.now() - since < 330) {
      await new Promise(requestAnimationFrame);
      if (box.scrollTop === at) frames++; else { [at, since, frames] = [box.scrollTop, performance.now(), 0]; places.push(at); }
      if (performance.now() - begun > 10000) {
        const told = listFixtures.told(0), heard = listFixtures.heard(0);
        throw new Error([`The list does not stand still: ${places.length} places, the last ${places.slice(-12)}`,
          'Told:', ...told.slice(-16), 'Heard:', ...heard.slice(-10)].join('\n').slice(0, 12000));
      }
    }
  });
  await settled(page);
};

// What a user sees in the scroller: the texts of the items in it, and whether they lie edge to edge.
const seen = (page, scroller, item) => page.locator(scroller).evaluate((box, item) => {
  const frame = box.getBoundingClientRect();
  const header = box.querySelector('.ui-virtual-list-header-slot, .ui-table-content-header, .ui-data-grid-header-slot');
  const bottom = frame.top + box.clientHeight;
  const items = [...box.querySelectorAll(item)].map(element => ({ text: element.textContent, box: element.getBoundingClientRect() }))
    .filter(({ box }) => box.bottom > frame.top + 0.5 && box.top < bottom - 0.5).sort((a, b) => a.box.top - b.box.top || a.box.left - b.box.left);
  let gap = 0;
  let edge = items[0]?.box.top;
  for (const { box } of items) { gap = Math.max(gap, Math.abs(box.top - edge)); edge = box.bottom; }
  const first = items[0]?.box.top - frame.top;
  const last = items.at(-1)?.box.bottom - bottom;
  return { texts: items.map(item => item.text), gap: Math.round(gap), first: Math.round(first), last: Math.round(last), header: header?.offsetHeight ?? 0 };
}, item);

for (const place of ['local', 'remote']) {
  test.describe(place, () => {
    test.beforeEach(async ({ page }) => {
      page.failures = [];
      page.on('pageerror', error => page.failures.push(String(error)));
      await page.goto('/');
      await page.waitForFunction(() => window.listFixtures);
    });
    test.afterEach(async ({ page }) => expect(page.failures).toEqual([]));

    const open = async (page, kind) => {
      await page.evaluate(([place, kind]) => {
        const root = document.querySelector('#root');
        if (place === 'local') listFixtures.local(root, kind); else listFixtures.remote(root, kind, 20);
      }, [place, kind]);
      await page.waitForSelector('#frame > *');
      await settled(page);
    };
    const scroll = async (page, scroller, top) => {
      await page.locator(scroller).evaluate((box, top) => { box.scrollTop = top; }, top);
      await settled(page);
    };

    test('a list shows the rows that fit, whatever their height, and the next as it is scrolled', async ({ page }) => {
      await open(page, 'list');
      const start = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(start.texts.slice(0, 3)).toEqual(['Entry 0', 'Entry 1', 'Entry 2']);
      expect(start.gap).toBe(0);
      expect(start.first).toBe(0);
      expect(start.last).toBeGreaterThanOrEqual(0);
      // Rows far away are not there, but the scroll bar knows of them.
      expect(await page.locator('.entry').count()).toBeLessThan(120);
      expect(await page.locator(viewport.list).evaluate(box => box.scrollHeight)).toBeGreaterThan(3_900_000);

      // Less than the list is high at a time: Firefox makes no more of one turn.
      for (let i = 0; i < 8; i++) await turn(page, viewport.list, 350);
      const later = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(later.gap).toBe(0);
      expect(later.first).toBeLessThanOrEqual(0);
      expect(later.last).toBeGreaterThanOrEqual(0);
      const [top, known] = await page.locator(viewport.list).evaluate(box => [box.scrollTop, listFixtures.scrollTop()]);
      expect(top).toBeGreaterThan(2300);
      expect(known).toBeCloseTo(top, 0);
    });

    test('a list keeps what is seen in its place when rows above turn out higher', async ({ page, browserName }) => {
      await open(page, 'list');
      await page.evaluate(() => listFixtures.scrollTo(50000));
      await settled(page);
      const there = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(there.texts[0]).toBe('Entry 50000');
      expect(there.first).toBe(0);
      expect(there.gap).toBe(0);
      // Upwards, into rows that nobody has measured yet.
      for (let i = 0; i < 5; i++) {
        const before = await seen(page, viewport.list, '.ui-virtual-list-cell');
        await turn(page, viewport.list, -100);
        const after = await seen(page, viewport.list, '.ui-virtual-list-cell');
        expect(after.gap).toBe(0);
        const passed = number(before.texts[0]) - number(after.texts[0]);
        // WebKit scrolls in steps, and ends a turn of the wheel where the list corrects its place: that may be within a row.
        expect(passed).toBeGreaterThanOrEqual(browserName === 'webkit' ? 0 : 1);
        expect(passed).toBeLessThanOrEqual(4);
      }
      expect(number((await seen(page, viewport.list, '.ui-virtual-list-cell')).texts[0])).toBeLessThan(49998);
    });

    test('a list stands still where the browser scrolls before it tells how high the new rows are', async ({ page, browserName }) => {
      test.skip(place === 'local' || browserName === 'webkit', 'It is about what a page on the server is told, and WebKit does so by itself.');
      await page.addInitScript(() => {
        const Told = window.ResizeObserver;
        window.ResizeObserver = class extends Told {
          constructor(callback) { super((entries, self) => setTimeout(() => callback(entries, self), 40)); }
        };
      });
      await page.reload();
      await page.waitForFunction(() => window.listFixtures);
      await open(page, 'list');
      await page.evaluate(() => listFixtures.scrollTo(50000));
      await settled(page);
      for (let i = 0; i < 12; i++) await turn(page, viewport.list, -35);
      expect((await seen(page, viewport.list, '.ui-virtual-list-cell')).gap).toBe(0);
    });

    test('a list follows the size of its frame, and changes of its items', async ({ page }) => {
      await open(page, 'list');
      await page.evaluate(() => { document.querySelector('#frame').style.height = '900px'; });
      await settled(page);
      const higher = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(higher.texts.length).toBeGreaterThan(15);
      expect(higher.last).toBeGreaterThanOrEqual(0);
      expect(higher.gap).toBe(0);

      await page.evaluate(() => listFixtures.insert(1, 'Added'));
      await settled(page);
      expect((await seen(page, viewport.list, '.ui-virtual-list-cell')).texts.slice(0, 3)).toEqual(['Entry 0', 'Added', 'Entry 1']);

      await scroll(page, viewport.list, 2_000_000);
      await page.evaluate(() => listFixtures.shorten(40));
      await settled(page);
      const end = await seen(page, viewport.list, '.ui-virtual-list-cell');
      // 40 entries are left, of which the list may stand a little above the end: rows below may turn out higher.
      expect(number(end.texts.at(-1))).toBeGreaterThan(30);
      expect(number(end.texts.at(-1))).toBeLessThanOrEqual(38);
      expect(end.last).toBeGreaterThanOrEqual(0);
      expect(end.gap).toBe(0);
    });

    test('a list with a header', async ({ page }) => {
      await open(page, 'headed');
      const start = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(start.header).toBe(100);
      expect(start.first).toBe(100);
      await page.evaluate(() => listFixtures.scrollTo(1000));
      await settled(page);
      const there = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(there.texts[0]).toBe('Entry 1000');
      expect(there.first).toBe(0);
    });

    test('a list that pages', async ({ page }) => {
      await open(page, 'paged');
      const texts = () => page.locator('.entry').allTextContents();
      expect(await texts()).toEqual([0, 1, 2, 3, 4, 5, 6, 7].map(i => `Entry ${i}`));
      await page.click('.ui-virtualized-page-button >> text=Next');
      await settled(page);
      expect((await texts())[0]).toBe('Entry 8');
      await page.locator('.ui-virtualized-page-button >> text=Next').press('Space');
      await settled(page);
      expect((await texts())[0]).toBe('Entry 16');
      await expect(page.locator('.ui-virtualized-page-status')).toHaveText('Page 3 of 12500');
    });

    test('a list that loads what it shows', async ({ page }) => {
      await page.evaluate(() => listFixtures.loadsTake(30));
      await open(page, 'loaded-list');
      expect((await seen(page, viewport.list, '.ui-virtual-list-cell')).texts[0]).toBe('Entry 0');
      await scroll(page, viewport.list, 100_000);
      const far = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(far.texts[0]).toMatch(/^Entry 2\d\d\d$/);
      expect(far.gap).toBe(0);
      const loads = await page.evaluate(() => listFixtures.loaded());
      // A page on a server asks at once for what a browser of any size will want.
      expect(loads[0]).toBe(place === 'local' ? '0+10' : '0+160');
      expect(loads.length).toBeLessThan(8);
    });

    test('a list that was scrolled is where it was after a reload', async ({ page }) => {
      await open(page, 'kept');
      await page.evaluate(() => listFixtures.scrollTo(3000));
      await settled(page);
      expect((await seen(page, viewport.list, '.ui-virtual-list-cell')).texts[0]).toBe('Entry 3000');
      await page.reload();
      await page.waitForFunction(() => window.listFixtures);
      await open(page, 'kept');
      const again = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(again.texts[0]).toBe('Entry 3000');
      expect(again.gap).toBe(0);
    });

    test('a grid has as many columns as fit', async ({ page }) => {
      await open(page, 'grid');
      const columns = () => page.locator('.ui-data-grid-cell').evaluateAll(cells => new Set(cells.map(cell => cell.offsetLeft)).size);
      expect(await columns()).toBe(3);
      await page.evaluate(() => { document.querySelector('#frame').style.width = '1000px'; });
      await settled(page);
      expect(await columns()).toBe(5);
      await page.evaluate(() => listFixtures.scrollTo(5000));
      await settled(page);
      expect((await seen(page, viewport.grid, '.ui-data-grid-cell')).texts[0]).toBe('Entry 5000');
      expect(await page.locator('.ui-data-grid-cell').count()).toBeLessThan(120);
    });

    test('a table with 100,000 rows', async ({ page }) => {
      await open(page, 'table');
      const rows = () => seen(page, viewport.table, '.ui-table-row-slot');
      expect((await rows()).texts[0]).toBe('0Entry 0truesmallLog');
      await scroll(page, viewport.table, 1_600_000);
      const there = await rows();
      expect(there.texts[0]).toMatch(/^50000Entry/);
      expect(there.gap).toBe(0);
      expect(there.last).toBeGreaterThanOrEqual(0);
      expect(await page.locator('.ui-table-row').count()).toBeLessThan(70);
      await page.evaluate(() => listFixtures.rename(50001, 'Another name'));
      await settled(page);
      expect((await rows()).texts[1]).toContain('Another name');
    });

    test('a table with rows of different heights', async ({ page }) => {
      await open(page, 'tall');
      const rows = () => seen(page, viewport.table, '.ui-table-row-slot');
      expect((await rows()).gap).toBe(0);
      await page.evaluate(() => listFixtures.scrollTo(7000));
      await settled(page);
      const there = await rows();
      // It is brought in at the lower edge, before anybody knows how high the rows above it are.
      expect(Number.parseInt(there.texts.at(-1))).toBeGreaterThan(6990);
      expect(Number.parseInt(there.texts.at(-1))).toBeLessThanOrEqual(7000);
      expect(there.gap).toBe(0);
      expect(there.last).toBeGreaterThanOrEqual(0);
    });

    test("a table's header goes along sideways", async ({ page }) => {
      await open(page, 'table');
      const edges = () => page.evaluate(() => {
        const left = selector => [...document.querySelectorAll(selector)].map(cell => Math.round(cell.getBoundingClientRect().left));
        return { header: left('.ui-table-header-cell'), row: left('.ui-table-row-slot .ui-table-cell').slice(0, 5) };
      });
      const before = await edges();
      expect(before.header).toEqual(before.row);
      await page.locator(viewport.table).evaluate(box => { box.scrollLeft = 170; });
      await settled(page);
      const after = await edges();
      expect(after.row[0]).toBe(before.row[0] - 170);
      expect(after.header).toEqual(after.row);
      await page.evaluate(() => listFixtures.scrollToColumn(0));
      await settled(page);
      expect(await edges()).toEqual(before);
    });

    test('a table loads and sorts', async ({ page }) => {
      await page.evaluate(() => listFixtures.loadsTake(30));
      await open(page, 'loaded-table');
      const rows = () => seen(page, viewport.table, '.ui-table-row-slot');
      expect((await rows()).texts[0]).toMatch(/^0Entry 0/);
      await scroll(page, viewport.table, 32_000);
      expect((await rows()).texts[0]).toMatch(/^1000Entry/);
      await page.click('.ui-table-header-cell >> text=Number');
      await settled(page);
      await page.click('.ui-table-header-cell >> text=Number');
      await settled(page);
      await expect(page.locator('.ui-table-header-cell').first()).toHaveAttribute('aria-sort', 'descending');
      const sorted = await rows();
      expect(sorted.texts[0]).toMatch(/^4999Entry/);
      expect(sorted.first).toBe(0);
    });

    test("a table's rows are selected by click and by key", async ({ page }) => {
      await open(page, 'table');
      const row = number => page.locator('.ui-table-row').filter({ hasText: `Entry ${number}t` }).or(page.locator('.ui-table-row').filter({ hasText: `Entry ${number}f` }));
      await scroll(page, viewport.table, 3200);
      await row(103).locator('.ui-table-cell').nth(1).click();
      await settled(page);
      expect(await page.evaluate(() => listFixtures.selected())).toEqual([103]);
      await expect(row(103)).toHaveClass(/ui-table-row-selected/);
      await row(105).locator('.ui-table-cell').nth(1).click({ modifiers: ['Shift'] });
      await settled(page);
      expect(await page.evaluate(() => listFixtures.selected())).toEqual([103, 104, 105]);
      // A control in a row is not the row.
      await row(107).locator('button').click();
      await settled(page);
      expect(await page.evaluate(() => listFixtures.selected())).toEqual([103, 104, 105]);
      expect(await page.evaluate(() => listFixtures.log())).toEqual(['pressed 107']);

      await page.locator('.ui-table-view').focus();
      for (let i = 0; i < 20; i++) await page.keyboard.press('ArrowDown');
      await settled(page);
      expect(await page.evaluate(() => listFixtures.selected())).toEqual([125]);
      await expect(row(125)).toBeInViewport();
      await page.keyboard.press('End');
      await settled(page);
      expect(await page.evaluate(() => listFixtures.focused())).toBe(99999);
      expect((await seen(page, viewport.table, '.ui-table-row-slot')).texts.at(-1)).toMatch(/^99999Entry/);
      const active = await page.locator('.ui-table-view').getAttribute('aria-activedescendant');
      await expect(row(99999).locator(`[id="${active}"]`)).toHaveText('Entry 99999');

      await row(99998).locator('.ui-table-cell').first().dblclick();
      await settled(page);
      expect(await page.evaluate(() => listFixtures.log())).toEqual(['pressed 107', 'opened 99998']);
    });

    test("a table's cells are edited", async ({ page }) => {
      await open(page, 'edited');
      const cell = (row, column) => page.locator('.ui-table-row-slot').nth(row).locator('.ui-table-cell').nth(column);
      await cell(1, 1).dblclick();
      await settled(page);
      const field = page.locator('.ui-table-text-field-cell__editor');
      await expect(field).toBeFocused();
      expect(await field.evaluate(input => input.value.slice(input.selectionStart, input.selectionEnd))).toBe('Entry 1');
      await page.keyboard.type('Ada');
      await page.keyboard.press('Enter');
      await settled(page);
      expect(await page.evaluate(() => listFixtures.entry(1))).toBe('Ada|false|small');
      await expect(page.locator('.ui-table-view')).toBeFocused();

      await page.keyboard.press('F2');
      await settled(page);
      await expect(field).toBeFocused();
      await page.keyboard.type('Grace');
      await page.keyboard.press('Escape');
      await settled(page);
      expect(await page.evaluate(() => listFixtures.entry(1))).toBe('Ada|false|small');
      await expect(field).toHaveCount(0);

      await cell(1, 2).locator('input').click();
      await settled(page);
      expect(await page.evaluate(() => listFixtures.entry(1))).toBe('Ada|true|small');

      await cell(1, 3).dblclick();
      await settled(page);
      await cell(1, 3).locator('select').selectOption('2');
      await settled(page);
      expect(await page.evaluate(() => listFixtures.entry(1))).toBe('Ada|true|large');
      await expect(cell(1, 3)).toHaveText('large');
    });

    test("a table's columns change their width and their order by key", async ({ page }) => {
      await open(page, 'table');
      const widths = () => page.locator('.ui-table-header-cell').evaluateAll(cells => cells.map(cell => `${cell.textContent} ${cell.offsetWidth}`));
      expect(await widths()).toEqual(['Number 100', 'Name 200', 'Done 150', 'Size 150', 'Actions 300']);
      await page.locator('.ui-table-column-resize-handle').first().press('ArrowRight');
      await settled(page);
      expect((await widths())[0]).toBe('Number 110');
      await page.locator('.ui-table-header-cell').nth(1).press('Alt+Shift+ArrowRight');
      await settled(page);
      expect((await widths()).map(text => text.split(' ')[0])).toEqual(['Number', 'Done', 'Name', 'Size', 'Actions']);
    });

    test("a table's columns are chosen in a menu", async ({ page }) => {
      await open(page, 'menu');
      const headers = () => page.locator('.ui-table-header-cell').allTextContents();
      const trigger = page.locator('.ui-table-column-menu-button');
      const items = page.locator('.ui-table-column-menu-item');
      await trigger.click();
      await expect(items).toHaveText(['Number', 'Name', 'Done', 'Size', 'Actions']);
      await expect(items.first()).toBeFocused();
      await page.addStyleTag({ content: '.scalajs-ui-viewport-overlay { position: fixed }' });
      const boxes = async () => [await trigger.boundingBox(), await page.locator('.ui-table-column-menu-panel').boundingBox()];
      // Without a style sheet the button is at the left edge, where the menu has no room to end where the button does.
      expect((await boxes())[1].x).toBe(8);
      expect((await boxes())[1].y).toBeGreaterThanOrEqual((await boxes())[0].y + (await boxes())[0].height);
      await page.keyboard.press('ArrowDown');
      await expect(items.nth(1)).toBeFocused();
      await page.keyboard.press('Space');
      await settled(page);
      expect(await headers()).toEqual(['Number', 'Done', 'Size', 'Actions']);
      await expect(items.nth(1)).toHaveAttribute('aria-checked', 'false');
      await items.nth(1).click();
      await settled(page);
      expect(await headers()).toEqual(['Number', 'Name', 'Done', 'Size', 'Actions']);
      await page.keyboard.press('Escape');
      await expect(items).toHaveCount(0);
      await expect(trigger).toBeFocused();
      await page.addStyleTag({ content: '.ui-table-column-menu { position: absolute; left: 500px; top: 0; z-index: 9 }' });
      await trigger.click();
      await expect(items).toHaveCount(5);
      const [button, popup] = await boxes();
      expect(Math.abs(button.x + button.width - popup.x - popup.width)).toBeLessThan(5);
      await page.locator('.ui-table-row-slot').nth(2).locator('.ui-table-cell').first().click();
      await expect(items).toHaveCount(0);
    });

    test('a cell is chosen from a list', async ({ page }) => {
      await open(page, 'menu');
      const cell = page.locator('.ui-table-row-slot').nth(1).locator('.ui-table-cell').nth(3);
      await cell.dblclick();
      await page.locator('.ui-combo-box__dropdown .ui-combo-box__item').getByText('medium').click();
      await settled(page);
      expect(await page.evaluate(() => listFixtures.entry(1))).toBe('Entry 1|false|medium');
      await expect(page.locator('.ui-combo-box')).toHaveCount(0);
      await expect(cell).toHaveText('medium');
      // Escape closes the list first, and then the editor.
      await cell.dblclick();
      await expect(page.locator('.ui-combo-box__dropdown .ui-combo-box__item')).toHaveCount(3);
      await page.keyboard.press('Escape');
      await expect(page.locator('.ui-combo-box__dropdown .ui-combo-box__item')).toHaveCount(0);
      await expect(page.locator('.ui-combo-box')).toBeFocused();
      await page.keyboard.press('Escape');
      await expect(page.locator('.ui-combo-box')).toHaveCount(0);
      await expect(page.locator('.ui-table-view')).toBeFocused();
    });

    test('a list that loads is where it was after a reload', async ({ page }) => {
      await page.evaluate(() => listFixtures.loadsTake(30));
      await open(page, 'kept-loaded');
      await scroll(page, viewport.list, 100_000);
      const before = await seen(page, viewport.list, '.ui-virtual-list-cell');
      await page.reload();
      await page.waitForFunction(() => window.listFixtures);
      await page.evaluate(() => listFixtures.loadsTake(30));
      await open(page, 'kept-loaded');
      const again = await seen(page, viewport.list, '.ui-virtual-list-cell');
      expect(Math.abs(number(again.texts[0]) - number(before.texts[0])), await page.evaluate(([before, again]) =>
        [`${before.texts} and then ${again.texts}`, 'Told:', ...listFixtures.told(0).slice(-16), 'Heard:', ...listFixtures.heard(0).slice(-10)].join('\n').slice(0, 12000),
      [before, again])).toBeLessThanOrEqual(1);
      expect(again.gap).toBe(0);
    });

    test('Tab leaves a table', async ({ page }) => {
      await open(page, 'edited');
      await page.locator('.ui-table-row-slot').nth(1).locator('input[type=checkbox]').focus();
      await page.keyboard.press('Tab');
      await settled(page);
      expect(await page.evaluate(() => document.activeElement.textContent)).toBe('Log');
      await page.keyboard.press('Shift+Tab');
      await settled(page);
      expect(await page.evaluate(() => document.activeElement.type)).toBe('checkbox');
    });
  });
}

test.describe('far away', () => {
  test.beforeEach(async ({ page }) => {
    page.failures = [];
    page.on('pageerror', error => page.failures.push(String(error)));
    await page.goto('/');
    await page.waitForFunction(() => window.listFixtures);
  });
  test.afterEach(async ({ page }) => expect(page.failures).toEqual([]));

  const open = async (page, kind, delay) => {
    await page.evaluate(([kind, delay]) => listFixtures.remote(document.querySelector('#root'), kind, delay), [kind, delay]);
    await page.waitForSelector('#frame > *');
    // Nothing is on its way any more.
    await page.waitForFunction(async delay => {
      const messages = () => listFixtures.told(0).length + listFixtures.heard(0).length;
      const before = messages();
      await new Promise(resolve => setTimeout(resolve, 3 * delay + 60));
      return before === messages();
    }, delay, { polling: 1 });
  };
  const rows = page => seen(page, viewport.table, '.ui-table-row-slot');
  const to = (page, top) => page.locator(viewport.table).evaluate((box, top) => { box.scrollTop = top; }, top);
  const at = page => page.locator(viewport.table).evaluate(box => box.scrollTop);

  test('the next rows are there before the server knows that they are wanted', async ({ page }) => {
    await open(page, 'table', 150);
    // Three quarters of what is seen, and the answer takes a third of a second.
    for (const top of [270, 540, 810]) {
      await to(page, top);
      const now = await rows(page);
      expect(now.first).toBeLessThanOrEqual(0);
      expect(now.last).toBeGreaterThanOrEqual(0);
      expect(now.gap).toBe(0);
      await page.waitForTimeout(450);
    }
  });

  test('a list that is scrolled fast tells the newest place, not each', async ({ page }) => {
    await open(page, 'table', 60);
    const before = await page.evaluate(() => listFixtures.told(0).length);
    await page.locator(viewport.table).evaluate(async box => {
      for (let i = 1; i <= 40; i++) { box.scrollTop = i * 5000; await new Promise(requestAnimationFrame); }
    });
    await expect.poll(async () => (await rows(page)).texts[0]).toMatch(/^6250Entry/);
    const told = (await page.evaluate(from => listFixtures.told(from), before)).filter(text => text.includes('"scroll"'));
    expect(told.length).toBeGreaterThan(1);
    expect(told.length).toBeLessThan(15);
  });

  test('what the server scrolls it is not told again', async ({ page }) => {
    await open(page, 'table', 10);
    const before = await page.evaluate(() => listFixtures.told(0).length);
    await page.evaluate(() => listFixtures.scrollTo(5000));
    await expect.poll(async () => (await rows(page)).texts.at(-1)).toMatch(/^5000Entry/);
    expect(await page.evaluate(() => listFixtures.scrollTop())).toBe(await at(page));
    await page.waitForTimeout(100);
    expect((await page.evaluate(from => listFixtures.told(from), before)).filter(text => text.includes('"scroll"'))).toEqual([]);
  });

  test('a list that is scrolled without a connection shows the rows once there is one', async ({ page }) => {
    await open(page, 'table', 10);
    await page.evaluate(() => listFixtures.cut(false));
    await page.waitForTimeout(50);
    await to(page, 64_000);
    await page.waitForTimeout(100);
    expect((await rows(page)).texts).toEqual([]);
    await page.evaluate(() => listFixtures.reach());
    await expect.poll(async () => (await rows(page)).texts[0]).toMatch(/^2000Entry/);
    expect(await at(page)).toBe(64_000);
  });

  for (const kind of ['table', 'loaded-table']) {
    test(`a ${kind} is where it was after the server has started anew`, async ({ page }) => {
      await open(page, kind, 10);
      await to(page, 32_000);
      await expect.poll(async () => (await rows(page)).texts[0]).toMatch(/^1000Entry/);
      const pages = await page.evaluate(() => listFixtures.pages());
      await page.evaluate(() => listFixtures.restart());
      await expect.poll(() => page.evaluate(() => listFixtures.pages())).toBeGreaterThan(pages);
      await page.waitForTimeout(300);
      await expect.poll(async () => (await rows(page)).texts[0]).toMatch(/^1000Entry/);
      expect((await rows(page)).gap).toBe(0);
      expect(await at(page)).toBe(32_000);
      // And it goes on from there.
      await to(page, 35_200);
      await expect.poll(async () => (await rows(page)).texts[0]).toMatch(/^1100Entry/);
    });
  }

  test('100,000 rows cost as much as fifty', async ({ page }) => {
    await open(page, 'table', 10);
    const size = await page.evaluate(() => listFixtures.heard(0).join('').length);
    expect(size).toBeLessThan(150_000);
    const before = await page.evaluate(() => listFixtures.heard(0).length);
    await to(page, 1_600_000);
    await expect.poll(async () => (await rows(page)).texts[0]).toMatch(/^50000Entry/);
    await page.waitForTimeout(100);
    expect(await page.evaluate(from => listFixtures.heard(from).join('').length, before)).toBeLessThan(150_000);
    expect(await page.locator('.ui-table-row').count()).toBeLessThan(70);
  });
});
