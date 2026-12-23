import { test as base, expect } from '../strict.mjs';
import { network } from '../network.mjs';
import { startServer } from '../server.mjs';

// The editor Ember as a field of a page of the server's (docs/ARCHITECTURE.md 7.7; remote-tests TestDocuments).

const test = base.extend({
  net: async ({}, use) => { const net = await network(); await use(net); net.close(); },
  // Nothing of it may fail in silence.
  page: async ({ page }, use) => {
    const errors = [];
    // Firefox says there also that a server is not to be reached.
    page.on('pageerror', error => { if (!String(error).includes('ws://')) errors.push(String(error)); });
    await use(page);
    expect(errors).toEqual([]);
  },
});
const host = page => page.locator('[data-remote-state]');
const surface = page => page.locator('#text [contenteditable=true]').first();
const log = page => page.locator('#log');
const isState = (page, state, options) => expect(host(page)).toHaveAttribute('data-remote-state', state, options);
let keys = 0;
const freshKey = info => `${info.project.name}-${info.workerIndex}-${Date.now()}-${keys++}`;
async function open(page, address, query) {
  await page.goto(`${address}/editors/document?${query}`);
  await isState(page, 'connected');
  await expect(page.locator('#text .ember-ribbon')).toBeVisible();
}
async function write(page, text) {
  await surface(page).click();
  await page.keyboard.type(text);
}

test('a document is written in Ember, and the page saves it', async ({ page, net }, info) => {
  const query = `key=${freshKey(info)}`;
  await open(page, net.address, query);
  await expect(page.locator('#text [role=textbox]').first()).toHaveAccessibleName('The offer');
  await expect(page.locator('#length')).toHaveText('0');
  await write(page, 'Dear Ada, ');
  await page.keyboard.press('Control+b');
  await page.keyboard.type('we offer');
  await page.keyboard.press('Control+b');
  await page.keyboard.type(' a ship.');
  // Saved at once: what has been entered goes before the click.
  await page.locator('#save').click();
  await expect(log(page)).toContainText('Dear Ada,');
  await expect(log(page)).toContainText('<strong>we offer</strong>');
  await expect(log(page)).toContainText(' a ship.');
  // It is there for the next one.
  await open(page, net.address, query);
  await expect(surface(page)).toContainText('Dear Ada, we offer a ship.');
  expect(await surface(page).evaluate(area => [...area.querySelectorAll('*')].filter(e => !e.children.length && Number(getComputedStyle(e).fontWeight) >= 600).map(e => e.textContent).join(''))).toBe('we offer');
  expect(Number(await page.locator('#length').textContent())).toBeGreaterThan(100);
});

test('the page says how the editor is, and the text stays', async ({ page, net }, info) => {
  await open(page, net.address, `key=${freshKey(info)}`);
  await write(page, 'Hello');
  await page.locator('#german').click();
  await expect(page.locator('#text .ember-ribbon')).toHaveAttribute('lang', 'de');
  // As the page gives it the focus: the cursor is where it was, also in another editor of the same document.
  await page.locator('#text').evaluate(text => text.focus());
  await page.keyboard.type(' you');
  await expect(surface(page)).toContainText('Hello you');
  await page.locator('#dark').click();
  await expect(page.locator('#text .ember-ribbon')).toHaveAttribute('data-theme', 'dark');
  await page.locator('#lock').click();
  await expect(page.locator('#text [contenteditable=true]')).toHaveCount(0);
  await page.locator('#lock').click();
  await write(page, 'Oh');
  await page.locator('#save').click();
  await expect(log(page)).toContainText('Oh');
  await page.locator('#clear').click();
  await expect(surface(page)).not.toContainText('Hello');
  await expect(page.locator('#length')).toHaveText('0');
});

test('pages and the whole ribbon', async ({ page, net }, info) => {
  await open(page, net.address, `full=yes&key=${freshKey(info)}`);
  const pages = page.locator('#text .ember-pages').first();
  await expect(pages).toBeVisible();
  await expect(page.locator('#text').getByRole('tab', { name: 'Einfügen' })).toBeVisible();
  // A sheet of paper, in millimetres.
  await expect.poll(() => pages.evaluate(pages => Math.max(...[...pages.querySelectorAll('*')].map(e => e.offsetHeight)))).toBeGreaterThan(900);
  await write(page, 'Ein Angebot');
  await page.locator('#save').click();
  await expect(log(page)).toContainText('Ein Angebot');
});

test('a picture goes to the application, and the document has its address', async ({ page, net }, info) => {
  await open(page, net.address, `key=${freshKey(info)}`);
  await write(page, 'A picture: ');
  const pixel = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');
  const chooser = page.waitForEvent('filechooser');
  await page.locator('#text [data-menu=picture]').click();
  await page.locator('[data-command=picture-file]').click();
  await (await chooser).setFiles({ name: 'Schiff ö.png', mimeType: 'image/png', buffer: pixel });
  await expect(page.locator('#text img')).toHaveAttribute('src', /^\/pictures\/\d+$/);
  const address = await page.locator('#text img').getAttribute('src');
  const answer = await page.request.get(net.address + address);
  expect(decodeURIComponent(answer.headers()['x-file-name'])).toBe('Schiff ö.png');
  expect(await answer.body()).toEqual(pixel);
  await page.locator('#save').click();
  await expect(log(page)).toContainText(address);
});

test('what is no document is not shown, and stays as it is', async ({ page, net }) => {
  await page.goto(`${net.address}/editors/document?bad=yes`);
  await expect(page.locator('#text [role=alert]')).toHaveText('This document cannot be shown.');
  await expect(log(page)).toContainText('failed: ');
  await page.locator('#save').click();
  await expect(log(page)).toContainText('refused: ');
});

for (const kind of ['line', 'full']) test(`a document survives a restart, with what was written meanwhile (${kind})`, async ({ page, net }, info) => {
  test.slow();
  const port = 4600 + info.workerIndex % 100;
  net.port = port;
  let java = await startServer(port);
  try {
    await open(page, net.address, `key=restart${kind === 'full' ? '&full=yes' : ''}`);
    const height = () => page.locator('#text .ember-document-editor__surface').first().evaluate(surface => surface.offsetHeight);
    const before = await height();
    await write(page, 'Before');
    await expect(page.locator('#length')).not.toHaveText('0');
    await page.waitForTimeout(700);
    await java.stop();
    await isState(page, 'lost');
    await page.keyboard.type(' and after');
    java = await startServer(port);
    await isState(page, 'connected', { timeout: 15000 });
    await expect(surface(page)).toContainText('Before and after');
    await expect(page.locator('#text .ember-ribbon')).toBeVisible();
    // It is laid out as before, though it was made where nobody saw it.
    await expect.poll(height).toBe(before);
    expect(await page.locator('#text .ember-ribbon').evaluate(ribbon => ribbon.offsetWidth)).toBeGreaterThan(500);
    expect(await page.locator('#text').evaluate(text => text.contains(document.activeElement))).toBe(true);
    // The user goes on where they were.
    await page.keyboard.type(', again');
    await page.locator('#save').click();
    await expect(log(page)).toContainText('Before and after, again');
  } finally { await java.stop(); }
});

test('in a page of the browser\'s own', async ({ page }, info) => {
  await page.goto(`http://127.0.0.1:4193/shell/document?key=${freshKey(info)}`);
  await expect(page.locator('#text .ember-ribbon')).toBeVisible();
  await write(page, 'From the shell');
  await page.locator('#save').click();
  await expect(log(page)).toContainText('From the shell');
  await page.locator('#shell-other').click();
  await expect(page.locator('#text')).toHaveCount(0);
  await page.goBack();
  await expect(surface(page)).toContainText('From the shell');
});
