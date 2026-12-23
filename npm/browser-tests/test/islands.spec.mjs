import { test as base, expect } from '../strict.mjs';
import { network } from '../network.mjs';
import { startServer } from '../server.mjs';

// Islands: elements of a page of the server's that a program in the browser fills (docs/ARCHITECTURE.md 7.6; remote-tests
// TestIslands). The server gives out the program.

const test = base.extend({
  net: async ({}, use) => { const net = await network(); await use(net); net.close(); },
});
const host = page => page.locator('[data-remote-state]');
const notice = page => page.locator('.scala-ee-remote-notice');
const note = page => page.locator('#note textarea');
const isState = (page, state, options) => expect(host(page)).toHaveAttribute('data-remote-state', state, options);
let keys = 0;
const freshKey = info => `${info.project.name}-${info.workerIndex}-${Date.now()}-${keys++}`;
async function open(page, address, query) {
  await page.goto(`${address}/open/island?${query}`);
  await isState(page, 'connected');
  await expect(note(page)).toBeVisible();
}
/** What a paste does, without the clipboard. */
const paste = (page, text) => note(page).evaluate((area, text) => {
  area.focus();
  area.setRangeText(text, area.selectionStart, area.selectionEnd, 'end');
  area.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertFromPaste' }));
}, text);

test('the server gives out what fills the island, and the page saves what is in it', async ({ page, net }, info) => {
  await open(page, net.address, `key=${freshKey(info)}`);
  await expect(note(page)).toHaveValue('Hello');
  await expect(page.locator('#note i')).toHaveText('calm');
  expect(await page.locator('#note').evaluate(note => note.offsetWidth)).toBe(321);
  await page.locator('#merry').click();
  await expect(page.locator('#note i')).toHaveText('merry');
  await note(page).press('End');
  await page.keyboard.type(' you');
  await page.keyboard.press('F4');
  await expect(page.locator('#log')).toHaveText('{"text":"HELLO YOU"}');
  await page.keyboard.type('!');
  await page.locator('#save').click();
  await expect(page.locator('#log')).toHaveText('saved 10 Hello you!');
  // Another one of its kind, and the program only once.
  await page.locator('#toggle').click();
  await expect(note(page)).toHaveCount(0);
  await page.locator('#toggle').click();
  await expect(note(page)).toHaveValue('Hello you!');
  expect(await page.evaluate(() => window.notesLoaded)).toBe(1);
});

test('a very long text goes in parts over a slow line, and nobody loses patience', async ({ page, net }, info) => {
  test.slow();
  await open(page, net.address, `key=${freshKey(info)}`);
  net.latency = 200;
  const text = 'Zwölf Zeichen 🦊 \n'.repeat(60000);
  await paste(page, text);
  await expect(page.locator('#length')).toHaveText(`${text.length + 5}`, { timeout: 15000 });
  // And what follows is short.
  await page.keyboard.type('end');
  await page.locator('#save').click();
  await expect(page.locator('#log')).toContainText(`saved ${text.length + 8}`);
  await isState(page, 'connected');
});

test('what is longer than the application takes ends the page, and stays to be copied', async ({ page, net }, info) => {
  await open(page, net.address, `key=${freshKey(info)}`);
  await paste(page, 'x'.repeat(4.5 * 1024 * 1024));
  await isState(page, 'over', { timeout: 15000 });
  await expect(host(page)).toHaveAttribute('data-remote-reason', 'large');
  await expect(notice(page)).toContainText('too long');
  expect(await note(page).evaluate(area => area.value.length)).toBeGreaterThan(4 * 1024 * 1024);
});

for (const size of ['short', 'long']) test(`a ${size} text in an island survives a restart`, async ({ page, net }, info) => {
  test.slow();
  const port = 4500 + info.workerIndex % 100;
  net.port = port;
  let java = await startServer(port);
  try {
    await open(page, net.address, 'key=restart');
    // What cannot be packed is more than a browser is to keep: only the page itself still has it.
    const long = size === 'long' ? await page.evaluate(() => {
      let text = '';
      for (let i = 0; i < 700000; i++) text += String.fromCharCode(33 + Math.floor(Math.random() * 90));
      return text;
    }) : 'Something new';
    await paste(page, long);
    await expect(page.locator('#length')).toHaveText(`${long.length + 5}`, { timeout: 15000 });
    await page.waitForTimeout(700);
    await java.stop();
    await isState(page, 'lost');
    await page.keyboard.type('late');
    java = await startServer(port);
    await isState(page, 'connected', { timeout: 15000 });
    await expect(page.locator('#length')).toHaveText(`${long.length + 9}`, { timeout: 15000 });
    expect(await note(page).evaluate(area => area.value.length)).toBe(long.length + 9);
    await expect(notice(page)).toBeHidden();
    await expect(note(page)).toBeFocused();
    // Where the user was writing.
    await page.keyboard.type('r');
    expect(await note(page).evaluate(area => area.value.indexOf('later'))).toBe(long.length + 5);
    await page.keyboard.press('Backspace');
    await expect(page.locator('#length')).toHaveText(`${long.length + 9}`);
    await expect(page.locator('#note i')).toHaveText('calm');
    if (size === 'long') {
      await page.waitForTimeout(3000);
      await page.reload();
      await expect(notice(page)).toContainText('Not everything');
      await expect(note(page)).toHaveValue('Hello');
    }
  } finally { await java.stop(); }
});

test('in a page of the browser\'s own the island is filled as well', async ({ page }, info) => {
  const key = freshKey(info);
  // In a frame of its own, with an address of its own.
  await page.goto(`http://127.0.0.1:4193/client?${encodeURIComponent(`/open/island?key=${key}`)}`);
  await expect(note(page)).toHaveValue('Hello');
  await expect(page.locator('#note i')).toHaveText('calm');
  await expect.poll(() => page.locator('#note').evaluate(note => note.offsetWidth)).toBe(321);
  // And as a route of an application that has a router and a head.
  await page.goto(`http://127.0.0.1:4193/shell/island?key=${key}`);
  await expect(note(page)).toHaveValue('Hello');
  await expect.poll(() => page.locator('#note').evaluate(note => note.offsetWidth)).toBe(321);
  await note(page).press('End');
  await page.keyboard.type('!');
  await page.locator('#save').click();
  await expect(page.locator('#log')).toHaveText('saved 6 Hello!');
  await page.locator('#shell-other').click();
  await expect(note(page)).toHaveCount(0);
  await page.goBack();
  await expect(note(page)).toHaveValue('Hello!');
  expect(await page.evaluate(() => window.notesLoaded)).toBe(1);
});
