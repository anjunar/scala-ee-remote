import { test, expect } from '@playwright/test';

// Islands in a page of a server's (ARCHITECTURE 16.13): `test-note` of RemoteFixtures, a text to edit that a program in the
// browser fills, and beside it a field of its own that is nobody's business.

const connected = page => page.waitForSelector('html[data-ui-remote=connected]');
const editor = page => page.locator('#note > div');
const keys = page => page.evaluate(() => remoteFixtures.keys());
const held = page => page.evaluate(() => remoteFixtures.note());
const told = (page, from = 0) => page.evaluate(from => remoteFixtures.told(from), from);
async function open(page, delay = 0) {
  await page.goto('/remote/island?wait');
  await page.waitForFunction(() => window.remoteFixtures);
  await page.evaluate(delay => { remoteFixtures.defineNote(); remoteFixtures.start(delay); }, delay);
  await connected(page);
  await expect(editor(page)).toHaveText('Hello');
}
/** What a paste does, without the clipboard. */
const paste = (page, text) => editor(page).evaluate((div, text) => {
  div.focus();
  div.textContent = text;
  div.dispatchEvent(new InputEvent('input', { bubbles: true }));
}, text);

test.beforeEach(async ({ page }) => {
  page.failures = [];
  page.on('pageerror', error => page.failures.push(String(error)));
});
test.afterEach(async ({ page }) => expect(page.failures).toEqual([]));

test('an island gets what the page gives it, and tells its events', async ({ page }) => {
  await open(page);
  await expect(page.locator('#note i')).toHaveText('calm');
  await page.click('#merry');
  await expect(page.locator('#note i')).toHaveText('merry');
  await editor(page).press('End');
  await page.keyboard.press('F4');
  await expect.poll(() => keys(page)).toEqual(['in', 'shouted HELLO']);
  await page.click('#toggle');
  await expect(page.locator('#note')).toHaveCount(0);
  await page.click('#toggle');
  await expect(editor(page)).toHaveText('Hello');
  await page.click('#ask');
  await expect(editor(page)).toBeFocused();
  await page.click('#fix');
  await expect(editor(page)).toHaveAttribute('contenteditable', 'false');
});

test('a program that comes after the page finds what was said, and what was there before it stays', async ({ page }) => {
  await page.goto('/remote/island?wait');
  await page.waitForFunction(() => window.remoteFixtures);
  await page.evaluate(() => remoteFixtures.start(0));
  await connected(page);
  await page.evaluate(() => remoteFixtures.defineNote());
  await expect(editor(page)).toHaveText('Hello');
  // One that is there before the page has nothing yet: the page's text is not lost for what is typed into that.
  await page.goto('/remote/island?wait');
  await page.waitForFunction(() => window.remoteFixtures);
  await page.evaluate(() => { remoteFixtures.defineNote(); });
  await paste(page, 'early');
  await page.evaluate(() => { window.filled = document.querySelector('#note > div'); remoteFixtures.start(0); });
  await connected(page);
  await expect(editor(page)).toHaveText('Hello');
  expect(await page.evaluate(() => [filled.isConnected, remoteFixtures.notes()])).toEqual([true, 1]);
});

test('its text goes to the page after a pause, or with what the user does next', async ({ page }) => {
  await open(page);
  await editor(page).press('End');
  const [before, from] = await page.evaluate(() => [remoteFixtures.writes(), remoteFixtures.told(0).length]);
  await page.keyboard.type(' you all', { delay: 20 });
  expect(await held(page)).toBe('Hello');
  await expect.poll(() => held(page)).toBe('Hello you all');
  expect(await page.evaluate(() => remoteFixtures.writes()) - before).toBe(1);
  expect((await told(page, from)).filter(text => text.includes('"input"'))).toHaveLength(1);
  expect(await page.evaluate(() => remoteFixtures.isDirty())).toBe(true);
  // Without leaving the island: no pause is over by then.
  await page.keyboard.type('!');
  await page.keyboard.press('F4');
  expect(await held(page)).toBe('Hello you all!');
  await page.keyboard.type('!');
  await page.click('#save');
  await expect.poll(() => page.evaluate(() => remoteFixtures.sent())).toEqual(['Hello you all!!']);
  expect(await keys(page)).toEqual(['in', 'shouted HELLO YOU ALL!', 'out']);
});

test('what happens in an island is its program\'s first, and the page hears the rest', async ({ page }) => {
  await open(page);
  const typed = page.locator('#note > input');
  await typed.fill('mine');
  await typed.press('Escape');
  await expect.poll(() => keys(page)).toEqual(['in', 'closed']);
  // It has kept that key for itself.
  await paste(page, 'Hello...');
  await page.keyboard.press('Escape');
  await page.focus('#beside');
  await page.keyboard.press('a');
  await expect.poll(() => keys(page)).toEqual(['in', 'closed', 'out', 'around a']);
  expect((await told(page)).filter(text => text.includes('mine'))).toEqual([]);
  expect(await held(page)).toBe('Hello...');
});

test('what comes too often is told once in its interval, the last for certain', async ({ page }) => {
  await open(page);
  await editor(page).evaluate(async div => {
    for (let x = 1; x <= 40; x++) {
      div.dispatchEvent(new PointerEvent('pointermove', { bubbles: true, clientX: x }));
      await new Promise(resolve => setTimeout(resolve, 10));
    }
  });
  await expect.poll(async () => (await keys(page)).at(-1)).toBe('at 40');
  const all = await keys(page);
  expect(all[0]).toBe('at 1');
  expect(all.length).toBeLessThan(8);
});

test('a long text is told once, and then what is new in it', async ({ page }) => {
  await open(page, 20);
  const text = 'Zwölf Zeichen 🦊 '.repeat(6000);
  await paste(page, text);
  await expect.poll(() => held(page), { timeout: 10000 }).toBe(text);
  const parts = (await told(page)).filter(part => /^[+=]/.test(part));
  expect(parts.length).toBeGreaterThan(5);
  const from = (await told(page)).length;
  await paste(page, `${text.slice(0, 50000)}🐻${text.slice(50000)}`);
  await expect.poll(() => held(page)).toBe(`${text.slice(0, 50000)}🐻${text.slice(50000)}`);
  await paste(page, 'short');
  await expect.poll(() => held(page)).toBe('short');
  expect((await told(page, from)).every(message => message.length < 200)).toBe(true);
});

test('of a long text that the page has given the first change is told as every later one', async ({ page }) => {
  const text = 'Zwölf Zeichen 🦊 '.repeat(6000);
  await page.goto('/remote/island?wait');
  await page.waitForFunction(() => window.remoteFixtures);
  await page.evaluate(text => { remoteFixtures.defineNote(); remoteFixtures.draft(text); remoteFixtures.start(20); }, text);
  await connected(page);
  await expect(editor(page)).toHaveText(text);
  const first = (await told(page)).length;
  await paste(page, `${text.slice(0, 70000)}!${text.slice(70000)}`);
  await expect.poll(() => held(page)).toBe(`${text.slice(0, 70000)}!${text.slice(70000)}`);
  // One that comes into the page later is no other.
  await page.click('#toggle');
  await expect(page.locator('#note')).toHaveCount(0);
  await page.click('#toggle');
  await expect(editor(page)).toHaveText(text);
  await paste(page, `${text}.`);
  await expect.poll(() => held(page)).toBe(`${text}.`);
  expect((await told(page, first)).every(message => message.length < 200)).toBe(true);
});

test('a page that is made again takes the island as it is, with its cursor', async ({ page }) => {
  await open(page);
  await editor(page).press('End');
  await page.keyboard.type(' you');
  await page.click('#merry');
  await editor(page).press('End');
  await page.keyboard.press('ArrowLeft');
  await page.keyboard.type('late');
  await page.evaluate(() => { window.filled = document.querySelector('#note > div'); remoteFixtures.restart(); remoteFixtures.cut(true); });
  await page.waitForFunction(() => remoteFixtures.pagesMade() === 1);
  await connected(page);
  await expect.poll(() => held(page)).toBe('Hello yolateu');
  await page.keyboard.type('r');
  await expect(editor(page)).toHaveText('Hello yolateru');
  await expect.poll(() => held(page)).toBe('Hello yolateru');
  expect(await page.evaluate(() => [filled.isConnected, remoteFixtures.notes()])).toEqual([true, 1]);
  await expect(page.locator('#note i')).toHaveText('calm');
});

test('more than the page takes is told once, and stays to be copied', async ({ page }) => {
  test.slow();
  await open(page);
  await paste(page, 'x'.repeat(4.5 * 1024 * 1024));
  await page.waitForSelector('html[data-ui-remote=over]', { timeout: 20000 });
  const made = await page.evaluate(() => remoteFixtures.told(0).length);
  await page.evaluate(() => window.dispatchEvent(new Event('online')));
  await page.waitForTimeout(600);
  expect(await page.evaluate(() => [remoteFixtures.told(0).length, document.querySelector('#note > div').textContent.length])).toEqual([made, 4.5 * 1024 * 1024]);
});

test('where the server has no room for a long text now, it stays and is told again after a while', async ({ page }) => {
  await open(page);
  await page.evaluate(() => { Math.random = () => 0; remoteFixtures.end(1013); });
  await page.waitForSelector('html[data-ui-remote=lost]');
  const before = await page.evaluate(() => remoteFixtures.told(0).length);
  await paste(page, 'x'.repeat(3000));
  await page.waitForTimeout(1500);
  expect(await page.evaluate(() => remoteFixtures.told(0).length)).toBe(before);
  await connected(page);
  await expect.poll(() => held(page)).toBe('x'.repeat(3000));
});
