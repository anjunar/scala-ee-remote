import { test, expect } from '@playwright/test';

// A chart of Scala EE UI in a page on a server: what the program makes of it is SVG, a change is as small as what has
// changed, and nothing is told of what the stylesheet does alone.

const connected = page => page.waitForSelector('html[data-ui-remote=connected]');
// Of Scala EE UI's Chart.css what gives the places a size: how a chart looks is tested there.
const layout = `.ui-chart-plot { position: relative; height: 200px }
.ui-chart-series, .ui-chart-slots { position: absolute; inset: 0; width: 100%; height: 100% }
.ui-chart-slots { display: grid }`;
const open = async page => {
  await page.goto('/remote/chart');
  await connected(page);
  await page.addStyleTag({ content: layout });
};
const settled = page => page.waitForFunction(async () => {
  const before = remoteFixtures.told(0).length + remoteFixtures.heard(0).length;
  await new Promise(resolve => setTimeout(resolve, 40));
  return before === remoteFixtures.told(0).length + remoteFixtures.heard(0).length;
});
/** Runs `act` on the server and answers what the browser was told of it. */
const heardOf = async (page, act, ...args) => {
  await settled(page);
  const before = await page.evaluate(() => remoteFixtures.heard(0).length);
  await page.evaluate(([name, args]) => remoteFixtures[name](...args), [act, args]);
  await settled(page);
  return page.evaluate(from => remoteFixtures.heard(from), before);
};
/** Every element of the chart with its name, its namespace and its attributes: the order of those says nothing. */
const drawn = page => page.evaluate(() => [...document.querySelectorAll('.ui-chart, .ui-chart *')].map(element => [
  element.nodeName, element.namespaceURI, element.childElementCount ? '' : element.textContent,
  ...[...element.attributes].map(one => one.name === 'style' ? `style=${element.style.cssText}` : `${one.name}=${one.value}`).sort(),
].join(' ')));

test.beforeEach(async ({ page }) => {
  page.failures = [];
  page.on('pageerror', error => page.failures.push(String(error)));
});
test.afterEach(async ({ page }) => expect(page.failures).toEqual([]));

test('a bar that comes later is one of SVG, as those of the first answer are', async ({ page }) => {
  await open(page);
  await expect(page.locator('.ui-chart-plot rect.ui-chart-bar')).toHaveCount(4);
  await page.evaluate(() => remoteFixtures.addMonth('May', 170, 150));
  await expect(page.locator('.ui-chart-slot')).toHaveCount(5);
  const bars = await page.evaluate(() => [...document.querySelectorAll('.ui-chart-plot rect.ui-chart-bar')]
    .map(bar => [bar instanceof SVGRectElement, bar.getBoundingClientRect().height > 0]));
  expect(bars).toEqual(Array(5).fill([true, true]));
});

test('a line that is shown again is made anew, with its namespace, and the page outlives its server', async ({ page }) => {
  await open(page);
  const before = await drawn(page);
  await page.evaluate(() => remoteFixtures.showPlan(false));
  await expect(page.locator('.ui-chart-line')).toHaveCount(0);
  await page.evaluate(() => remoteFixtures.showPlan(true));
  await expect(page.locator('.ui-chart-plot .ui-chart-line path')).toHaveCount(2);
  expect(await page.evaluate(() => [...document.querySelectorAll('.ui-chart svg, .ui-chart svg *')]
    .every(element => element instanceof SVGElement))).toBe(true);
  expect(await page.evaluate(() => [...document.querySelectorAll('.ui-chart li, .ui-chart span, .ui-chart-slot')]
    .every(element => element instanceof HTMLElement))).toBe(true);
  expect(await drawn(page)).toEqual(before);
  await page.evaluate(() => { remoteFixtures.restart(); });
  await connected(page);
  await settled(page);
  expect(await drawn(page)).toEqual(before);
});

test('a new value is told as what it changes, and the other elements stay', async ({ page }) => {
  await open(page);
  await page.evaluate(() => { window.before = [...document.querySelectorAll('.ui-chart *')]; });
  const heard = await heardOf(page, 'sell', 1, 104);
  expect(heard.flatMap(text => JSON.parse(text).do.map(([kind, , what]) => [kind, Object.keys(what).sort()])))
    .toEqual([['a', ['height', 'y']], ['a', ['aria-label', 'data-tip']]]);
  // B-UI12 of Scala EE UI.
  expect(Buffer.byteLength(heard.join(''))).toBeLessThanOrEqual(300);
  expect(await page.evaluate(() => {
    const now = [...document.querySelectorAll('.ui-chart *')];
    return now.length === before.length && now.every((element, index) => element === before[index]);
  })).toBe(true);
  await expect(page.locator('.ui-chart-slot').nth(1)).toHaveAttribute('data-tip', 'Feb\nRevenue 104\nPlan 105');
});

test('the pointer and the window move without a word to the server', async ({ page }) => {
  await open(page);
  await settled(page);
  const before = await page.evaluate(() => remoteFixtures.told(0).length);
  for (const slot of await page.locator('.ui-chart-slot').all()) await slot.hover();
  await page.setViewportSize({ width: 500, height: 600 });
  await page.setViewportSize({ width: 900, height: 700 });
  await settled(page);
  expect(await page.evaluate(() => remoteFixtures.told(0).length)).toBe(before);
});

test('an arrow key is one event and one answer, and a place is picked by Enter and by a click', async ({ page }) => {
  await open(page);
  const slots = page.locator('.ui-chart-slot');
  await slots.first().focus();
  await settled(page);
  const before = await page.evaluate(() => [remoteFixtures.told(0).length, remoteFixtures.heard(0).length]);
  await page.keyboard.press('ArrowRight');
  await expect(slots.nth(1)).toBeFocused();
  await settled(page);
  const after = await page.evaluate(() => [remoteFixtures.told(0).length, remoteFixtures.heard(0).length]);
  expect([after[0] - before[0], after[1] - before[1]]).toEqual([1, 1]);
  await page.keyboard.press('Enter');
  await slots.nth(3).click();
  await expect.poll(() => page.evaluate(() => remoteFixtures.sent())).toEqual(['picked Feb', 'picked Apr']);
});
