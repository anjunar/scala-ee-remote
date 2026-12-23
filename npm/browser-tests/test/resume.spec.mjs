import { test as base, expect } from '../strict.mjs';
import { network } from '../network.mjs';
import { startServer } from '../server.mjs';

// Pages that end and are built again: a restart in the middle of a form, a hidden tab, another release, a reload
// (docs/ARCHITECTURE.md 5.4 and 6.7; remote-tests TestForms).

const test = base.extend({
  net: async ({}, use) => { const net = await network(); await use(net); net.close(); },
});
const host = page => page.locator('[data-remote]');
const notice = page => page.locator('.scala-ee-remote-notice');
const said = page => page.locator('.ui-form-notice');
const isState = (page, state, options) => expect(host(page)).toHaveAttribute('data-remote-state', state, options);
const names = page => page.locator('.contact');
const phones = page => page.locator('.phone');
let keys = 0;
const freshKey = info => `${info.project.name}-${info.workerIndex}-${Date.now()}-${keys++}`;
async function open(page, address, key, path = '/open/client') {
  await page.goto(`${address}${path}?key=${key}`);
  await isState(page, 'connected');
  await expect(page.locator('#search')).toBeVisible();
}
const states = page => page.evaluate(() => Object.keys(sessionStorage).filter(key => key.startsWith('scala-ee-remote.state')).map(key => sessionStorage[key]));
/** The browser hides the page, as another tab in front of it does. */
const hide = (page, isHidden) => page.evaluate(isHidden => {
  Object.defineProperty(document, 'hidden', { configurable: true, get: () => isHidden });
  document.dispatchEvent(new Event('visibilitychange'));
}, isHidden);

/** Two new rows, the second of them half filled in, and the cursor in it. */
async function fillIn(page) {
  await page.locator('#name').fill('Anjunar GmbH');
  await page.locator('#note').fill('calls back\non Friday');
  await page.locator('#password').fill('geheim');
  await phones(page).nth(1).fill('040 22');
  await page.locator('#add').click();
  await expect(names(page)).toHaveCount(3);
  await names(page).nth(2).fill('Edsger');
  await page.locator('#add').click();
  await expect(names(page)).toHaveCount(4);
  await phones(page).nth(3).pressSequentially('0151 12', { delay: 10 });
}
async function isFilledIn(page, last = '0151 12') {
  await expect(page.locator('#name')).toHaveValue('Anjunar GmbH');
  await expect(page.locator('#note')).toHaveValue('calls back\non Friday');
  await expect(names(page)).toHaveCount(4);
  await expect(names(page).nth(2)).toHaveValue('Edsger');
  await expect(phones(page).nth(1)).toHaveValue('040 22');
  await expect(phones(page).nth(3)).toHaveValue(last);
}

test('a restart in the middle of a form: everything is there, and the cursor is where it was', async ({ page, net }, info) => {
  test.slow();
  const port = 4400 + info.workerIndex % 100;
  net.port = port;
  let java = await startServer(port);
  try {
    await open(page, net.address, 'a');
    await fillIn(page);
    await page.locator('#search').fill('Ada');
    await expect(page.locator('#found')).toHaveText("searching 'Ada'");
    await page.evaluate(() => { document.querySelector('#scroller').scrollTop = 123; window.scrollTo(0, 40); window.isKept = true; });
    await phones(page).nth(3).focus();
    await phones(page).nth(3).evaluate(field => field.setSelectionRange(4, 4));
    await java.stop();
    await isState(page, 'lost');
    // What nobody hears until the new server is there.
    await page.keyboard.type('77');
    java = await startServer(port);
    await isState(page, 'connected', { timeout: 15000 });
    await expect(notice(page)).toBeHidden();
    await isFilledIn(page, '015177 12');
    expect(await page.evaluate(() => window.isKept)).toBe(true);
    await expect(phones(page).nth(3)).toBeFocused();
    expect(await phones(page).nth(3).evaluate(field => field.selectionStart)).toBe(6);
    await expect(page.locator('#password')).toHaveValue('geheim');
    await expect(page.locator('#secret')).toHaveText('6');
    await expect(page.locator('#search')).toHaveValue('Ada');
    await expect(page.locator('#found')).toHaveText("searching 'Ada'");
    expect(await page.evaluate(() => [document.querySelector('#scroller').scrollTop, Math.round(scrollY)])).toEqual([123, 40]);
    await expect(host(page).locator('> div')).toHaveCount(2); // the page and the notice
    // The page was there all the time: there is nothing to say.
    await expect(said(page)).toHaveCount(0);
    await page.keyboard.type('8');
    await expect(phones(page).nth(3)).toHaveValue('0151778 12');
    await page.locator('#save').click();
    await expect(page.locator('#log')).toHaveText('saved 4');
    await page.waitForTimeout(700);
    await page.reload();
    await isState(page, 'connected');
    await expect(page.locator('#release')).toHaveText('release 1 version 4');
    await isFilledIn(page, '0151778 12');
    await expect(said(page)).toHaveCount(0);
    // What is no entry of a form is remembered still.
    await expect(page.locator('#search')).toHaveValue('Ada');
  } finally { java.kill(); }
});

test('another release, with a field more and one less, has what still fits', async ({ page, net }, info) => {
  test.slow();
  const port = 4500 + info.workerIndex % 100;
  net.port = port;
  let java = await startServer(port);
  try {
    await open(page, net.address, 'a');
    await page.locator('#name').fill('Anjunar GmbH');
    await page.locator('#add').click();
    await names(page).nth(2).fill('Edsger');
    await expect.poll(() => states(page)).toHaveLength(1);
    await page.waitForTimeout(700);
    java.kill();
    await isState(page, 'lost');
    java = await startServer(port, ['-Dremote.release=2']);
    await isState(page, 'connected', { timeout: 15000 });
    await expect(page.locator('#release')).toHaveText('release 2 version 3');
    await expect(page.locator('#name')).toHaveValue('Anjunar GmbH');
    await expect(page.locator('#city')).toHaveValue('Hamburg');
    await expect(names(page).nth(2)).toHaveValue('Edsger');
    await expect(names(page).nth(2)).toBeFocused();
    await page.locator('#save').click();
    await expect(page.locator('#log')).toHaveText('saved 4');
  } finally { java.kill(); }
});

test('a hidden page is let go, and is back within a second with everything (B-R4)', async ({ page, net }, info) => {
  await open(page, net.address, freshKey(info), '/brief/client');
  await fillIn(page);
  await hide(page, true);
  await isState(page, 'parked', { timeout: 8000 });
  await expect(notice(page)).toBeHidden();
  await isFilledIn(page);
  const time = await page.evaluate(() => new Promise(resolve => {
    const begin = performance.now();
    const root = document.querySelector('[data-remote]');
    new MutationObserver((_, observer) => {
      if (root.getAttribute('data-remote-state') === 'connected') { observer.disconnect(); resolve(performance.now() - begin); }
    }).observe(root, { attributes: true });
    Object.defineProperty(document, 'hidden', { configurable: true, get: () => false });
    document.dispatchEvent(new Event('visibilitychange'));
  }));
  console.log(`${info.project.name}: built again after ${Math.round(time)} ms`);
  expect(time).toBeLessThan(1000);
  await isFilledIn(page);
  await expect(page.locator('#password')).toHaveValue('geheim');
  await expect(phones(page).nth(3)).toBeFocused();
  await page.locator('#save').click();
  await expect(page.locator('#log')).toHaveText('saved 4');
});

test('a page whose user does nothing is let go, and is back when the user is, unless it has to stay', async ({ page, net }, info) => {
  await open(page, net.address, freshKey(info), '/resting/client');
  await page.locator('#name').fill('Anjunar GmbH');
  await isState(page, 'parked', { timeout: 8000 });
  await page.mouse.move(100, 100);
  await page.mouse.move(120, 120);
  await isState(page, 'connected');
  await expect(page.locator('#name')).toHaveValue('Anjunar GmbH');
  await page.locator('#stay').click();
  await page.waitForTimeout(4000);
  await isState(page, 'connected');
});

test('someone else has saved the record: nothing is lost, and nothing overwritten', async ({ page, net, context }, info) => {
  const key = freshKey(info);
  await open(page, net.address, key);
  await fillIn(page);
  await page.waitForTimeout(700);
  // The rest comes when the server hears nothing any more, and is of the browser's memory only.
  net.cut();
  await isState(page, 'lost');
  await page.keyboard.type('99');
  const other = await context.newPage();
  await open(other, 'http://127.0.0.1:4193', key);
  await other.locator('#name').fill('Their name');
  await names(other).nth(0).fill('Ada L.');
  await other.locator('#save').click();
  await expect(other.locator('#log')).toHaveText('saved 4');
  // The page has to be gone.
  await page.evaluate(() => { sessionStorage.setItem('kept', 'yes'); });
  net.mend();
  await page.reload();
  await isState(page, 'connected');
  await expect(page.locator('#release')).toHaveText('release 1 version 4');
  await expect(said(page)).toContainText('This was changed in the meantime. What you had entered is still there.');
  await expect(page.locator('#name')).toHaveValue('Their name');
  await expect(names(page)).toHaveCount(2);
  // And once more, before the user decides.
  await page.reload();
  await isState(page, 'connected');
  await expect(said(page)).toContainText('This was changed in the meantime.');
  await said(page).getByRole('button', { name: 'Use my entries' }).click();
  await expect(page.locator('#name')).toHaveValue('Anjunar GmbH');
  await expect(names(page)).toHaveCount(4);
  await expect(names(page).nth(0)).toHaveValue('Ada L.');
  await expect(phones(page).nth(3)).toHaveValue('0151 12');
  await expect(said(page)).toHaveCount(0);
  await page.locator('#save').click();
  await expect(page.locator('#log')).toHaveText('saved 5');
});

test('where the page never left the screen, what the server had not heard waits for the user as well', async ({ page, net, context }, info) => {
  const key = freshKey(info);
  await open(page, net.address, key, '/brief/client');
  await page.locator('#name').fill('Mine');
  await page.locator('#password').fill('geheim');
  await page.waitForTimeout(700);
  net.cut();
  await isState(page, 'lost');
  await page.locator('#name').fill('Mine, and more');
  await page.locator('#note').fill('also mine');
  const other = await context.newPage();
  await open(other, 'http://127.0.0.1:4193', key, '/brief/client');
  await other.locator('#name').fill('Theirs');
  await other.locator('#save').click();
  await expect(other.locator('#log')).toHaveText('saved 4');
  await page.waitForTimeout(2200); // the grace period
  net.mend();
  await isState(page, 'connected', { timeout: 15000 });
  await expect(said(page)).toContainText('This was changed in the meantime.');
  await expect(page.locator('#name')).toHaveValue('Theirs');
  await expect(page.locator('#note')).toHaveValue('');
  await expect(page.locator('#greeting')).toHaveText('Hello Theirs');
  await said(page).getByRole('button', { name: 'Use my entries' }).click();
  await expect(page.locator('#name')).toHaveValue('Mine, and more');
  await expect(page.locator('#note')).toHaveValue('also mine');
  await expect(page.locator('#password')).toHaveValue('geheim');
  await expect(page.locator('#greeting')).toHaveText('Hello Mine, and more');
});

test('a reload says what is back, and drops it if the user wants to; what is saved does not come back', async ({ page, net }, info) => {
  await open(page, net.address, freshKey(info));
  await fillIn(page);
  await page.waitForTimeout(700);
  const [state] = await states(page);
  expect(state.length).toBeGreaterThan(100);
  expect(state).not.toContain('Anjunar');
  await page.reload();
  await isState(page, 'connected');
  await isFilledIn(page);
  await expect(page.locator('#password')).toHaveValue('');
  await expect(said(page)).toHaveAttribute('role', 'status');
  await expect(said(page)).toContainText('What you entered and had not saved is back.');
  await said(page).getByRole('button', { name: 'Discard' }).click();
  await expect(said(page)).toHaveCount(0);
  await expect(page.locator('#name')).toHaveValue('Anjunar');
  await expect(names(page)).toHaveCount(2);
  await expect.poll(() => states(page)).toHaveLength(0);
  await page.locator('#name').fill('Saved');
  await page.locator('#save').click();
  await expect(page.locator('#log')).toHaveText('saved 4');
  await expect.poll(() => states(page)).toHaveLength(0);
  await page.reload();
  await isState(page, 'connected');
  await expect(page.locator('#name')).toHaveValue('Saved');
  await expect(said(page)).toHaveCount(0);
});

test('entries whose form is not there any more are not lost without a word', async ({ page, net }, info) => {
  await open(page, net.address, freshKey(info));
  await page.locator('#name').fill('Mine');
  await page.waitForTimeout(700);
  await page.locator('#issue').click();
  await expect(page.locator('#log')).toHaveText('issued');
  await page.reload();
  await isState(page, 'connected');
  await expect(page.locator('#issued')).toBeVisible();
  await expect(notice(page)).toContainText('What you had entered and not saved is still there.', { timeout: 8000 });
});

test('a form in a window comes back with it', async ({ page, net }, info) => {
  await open(page, net.address, freshKey(info));
  await page.locator('#toggle').click();
  await page.locator('#note-text').fill('a note');
  await page.waitForTimeout(700);
  await page.reload();
  await isState(page, 'connected');
  await expect(page.locator('#note-text')).toHaveValue('a note');
});

test('a form whose record is loaded first has its entries when it is there', async ({ page, net }, info) => {
  await open(page, net.address, `${freshKey(info)}&late=yes`, '/brief/client');
  await fillIn(page);
  await hide(page, true);
  await isState(page, 'parked', { timeout: 8000 });
  // Nobody sees the page without its form.
  await page.evaluate(() => {
    window.fewest = 9999;
    const look = () => { window.fewest = Math.min(window.fewest, document.querySelector('[data-remote]').innerText.length); requestAnimationFrame(look); };
    look();
  });
  await hide(page, false);
  await isState(page, 'connected');
  await isFilledIn(page);
  await expect(page.locator('#password')).toHaveValue('geheim');
  await expect(phones(page).nth(3)).toBeFocused();
  await expect(said(page)).toHaveCount(0);
  expect(await page.evaluate(() => window.fewest)).toBeGreaterThan(50);
  await page.waitForTimeout(700);
  await page.reload();
  await isState(page, 'connected');
  await isFilledIn(page);
  await expect(said(page)).toContainText('What you entered and had not saved is back.');
});

test('a server without a secret has nothing of it, and says so', async ({ page, net }, info) => {
  test.slow();
  const port = 4600 + info.workerIndex % 100;
  net.port = port;
  let java = await startServer(port);
  try {
    await open(page, net.address, 'a', '/brief/client');
    await page.locator('#name').fill('Mine');
    await page.locator('#add').click();
    await names(page).nth(2).fill('Edsger');
    // What the browser keeps comes a moment after the typing; without any, nobody knows that something is missing.
    await expect.poll(async () => (await states(page)).length).toBeGreaterThan(0);
    await page.waitForTimeout(700);
    java.kill();
    await isState(page, 'lost');
    java = await startServer(port);
    await isState(page, 'connected', { timeout: 15000 });
    await expect(notice(page)).toContainText('Not everything you had entered and not saved could be restored.');
    // What was on the screen is typed again where it can be; a row that nobody has added is not there.
    await expect(page.locator('#name')).toHaveValue('Mine');
    await expect(page.locator('#greeting')).toHaveText('Hello Mine');
    await expect(names(page)).toHaveCount(2);
  } finally { java.kill(); }
});

for (const [kind, what] of [['rows', 'that the user has scrolled'], ['grown', 'as high as its rows, in a window that the user has scrolled,']])
test(`a table ${what} shows the same rows after a restart`, async ({ page, net }, info) => {
  test.slow();
  const port = 4500 + info.workerIndex % 100;
  net.port = port;
  let java = await startServer(port);
  try {
    await page.goto(`${net.address}/open/${kind}`);
    await isState(page, 'connected');
    const row = number => page.locator('[role=row]').filter({ has: page.getByText(`Person ${number}`, { exact: true }) });
    await expect(row(0)).toBeVisible();
    await page.locator('#go').evaluate(button => button.click());
    await expect(row(3000)).toBeInViewport();
    await page.waitForTimeout(600);
    const viewport = page.locator(kind === 'rows' ? '.ui-table-viewport' : 'html');
    const top = await viewport.evaluate(it => it.scrollTop);
    await page.evaluate(() => { window.isTheSame = true; });
    await java.stop();
    await isState(page, 'lost');
    java = await startServer(port);
    await isState(page, 'connected', { timeout: 20000 });
    expect(await page.evaluate(() => window.isTheSame)).toBe(true);
    // The heights of the rows before are what they are thought to be again: it is the place that is kept.
    await expect.poll(async () => Math.abs(await viewport.evaluate(it => it.scrollTop) - top)).toBeLessThan(1500);
    await expect.poll(() => viewport.evaluate(it => {
      const area = it === document.documentElement ? { top: 0 } : it.getBoundingClientRect();
      return [...it.querySelectorAll('.ui-table-row')].some(row => { const at = row.getBoundingClientRect(); return at.bottom > area.top + 10 && at.top < area.top + 10 && /Person \d+/.test(row.textContent); });
    })).toBe(true);
  } finally { java.kill(); }
});
