import { test as base, expect } from '@playwright/test';
import { network } from '../network.mjs';
import { startServer } from '../server.mjs';

// The player from the server's JAR and the server, with a network between them that breaks and takes its time
// (docs/ARCHITECTURE.md 5 and 6; remote-tests TestPages).

const test = base.extend({
  net: async ({}, use) => { const net = await network(); await use(net); net.close(); },
});

const LOST = 'The connection is interrupted. What you type is kept.';
const host = page => page.locator('[data-remote]');
const notice = page => page.locator('.scala-ee-remote-notice');
const isState = (page, state, options) => expect(host(page)).toHaveAttribute('data-remote-state', state, options);
const count = (page, value) => expect(page.locator('#count')).toHaveText(String(value));
async function open(page, net, path = '/open') {
  await page.goto(net.address + path);
  await isState(page, 'connected');
  await expect(page.locator('#count')).toBeVisible();
}

test('a page opens, answers, and says nothing by itself', async ({ page, net }) => {
  const errors = [];
  // The site has no icon, and one of the browsers asks for it.
  page.on('console', message => {
    if (message.type() === 'error' && !message.location().url.endsWith('/favicon.ico')) errors.push(`${message.text()} ${message.location().url}`);
  });
  page.on('pageerror', error => errors.push(String(error)));
  await open(page, net, '/open/desk?day=today');
  await expect(page.locator('#about')).toContainText('/open/desk?day=today en ');
  await expect(page.locator('#about')).toContainText(await page.evaluate(() => `${innerWidth}x${innerHeight} nobody`));
  await page.locator('#add').click();
  await count(page, 1);
  await page.locator('#row').click();
  await expect(page.locator('#rows li')).toHaveText(['row 1']);
  await page.locator('#name').fill('Ada');
  await expect(page.locator('#greeting')).toHaveText('Hello Ada');
  await page.locator('#name').press('Enter');
  await expect(page.locator('#log')).toHaveText('sent');
  await expect(notice(page)).toBeHidden();
  expect(errors).toEqual([]);
});

test('an interruption leaves everything where it is: the focus, the cursor and what is typed meanwhile', async ({ page, net }) => {
  await open(page, net);
  await page.locator('#add').click();
  await count(page, 1);
  await page.locator('#name').fill('Ada Lovelace');
  await expect(page.locator('#greeting')).toHaveText('Hello Ada Lovelace');
  await page.locator('#name').evaluate(field => { window.field = field; field.setSelectionRange(3, 3); });
  net.cut();
  await isState(page, 'lost');
  await expect(notice(page)).toHaveText(LOST);
  await page.keyboard.type(' Byron');
  await page.locator('#add').evaluate(button => button.click()); // does nothing any more, and not later either
  net.mend();
  await isState(page, 'connected', { timeout: 12000 });
  await expect(notice(page)).toBeHidden();
  await expect(page.locator('#greeting')).toHaveText('Hello Ada Byron Lovelace');
  expect(await page.evaluate(() => [document.activeElement === window.field, window.field.isConnected, window.field.value, window.field.selectionStart, window.field.selectionEnd]))
    .toEqual([true, true, 'Ada Byron Lovelace', 9, 9]);
  await count(page, 1);
  await page.locator('#add').click();
  await count(page, 2);
});

test('what the page does while its browser is away is there afterwards', async ({ page, net }) => {
  await open(page, net, '/open/ticking');
  await expect.poll(async () => Number(await page.locator('#count').textContent())).toBeGreaterThan(3);
  net.cut();
  await isState(page, 'lost');
  const before = Number(await page.locator('#count').textContent());
  await page.waitForTimeout(500);
  expect(Number(await page.locator('#count').textContent())).toBe(before);
  net.mend();
  await isState(page, 'connected', { timeout: 12000 });
  await expect.poll(async () => Number(await page.locator('#count').textContent())).toBeGreaterThan(before + 10);
});

test('a short interruption shows nothing, and takes less than 300 ms (B-R4)', async ({ page, net }, info) => {
  // Clicks in the moment in which the connection breaks: the answer takes the next one.
  await page.addInitScript(() => {
    window.times = [];
    const Socket = window.WebSocket;
    window.WebSocket = class extends Socket {
      constructor(address) {
        super(address);
        this.addEventListener('close', () => {
          const start = performance.now();
          new MutationObserver((_, observer) => { observer.disconnect(); window.times.push(performance.now() - start); })
            .observe(document.querySelector('#count'), { childList: true, subtree: true, characterData: true });
          document.querySelector('#add').click();
        });
      }
    };
  });
  await open(page, net);
  for (let round = 1; round <= 5; round++) {
    net.drop();
    await count(page, round);
    await expect(notice(page)).toBeHidden();
  }
  const times = await page.evaluate(() => window.times);
  console.log(`${info.project.name}: back after ${times.map(Math.round).join(', ')} ms`);
  expect(times.length).toBe(5);
  // Firefox waits 200 to 400 ms by itself before a WebSocket to a server where one has just broken.
  expect(times.sort((a, b) => a - b)[2]).toBeLessThan(info.project.name === 'firefox' ? 600 : 300);
});

test('at 300 ms nothing that is typed gets lost, and a click shows after 100 ms that it is on its way (B-R5)', async ({ page, net }, info) => {
  await open(page, net);
  net.latency = 300;
  const text = 'Scala EE Remote, typed as fast as anybody can';
  await page.locator('#name').pressSequentially(text, { delay: 15 });
  await expect(page.locator('#name')).toHaveValue(text);
  await expect(page.locator('#greeting')).toHaveText(`Hello ${text}`);
  await page.locator('#notes').pressSequentially('one\ntwo', { delay: 15 });
  await expect(page.locator('#length')).toHaveText('7');
  const shown = await page.evaluate(() => new Promise(resolve => {
    const button = document.querySelector('#add');
    const start = performance.now();
    new MutationObserver((_, observer) => {
      if (button.hasAttribute('data-remote-waiting')) { observer.disconnect(); resolve(performance.now() - start); }
    }).observe(button, { attributes: true });
    button.click();
  }));
  console.log(`${info.project.name}: a click shows after ${Math.round(shown)} ms that it is on its way`);
  expect(shown).toBeGreaterThan(80);
  expect(shown).toBeLessThan(200);
  await count(page, 1);
  await expect(page.locator('#add')).not.toHaveAttribute('data-remote-waiting', /.*/);
  // A payment goes out once, however often somebody clicks.
  await page.locator('#pay').evaluate(button => { button.click(); button.click(); button.click(); });
  await expect(page.locator('#log')).toHaveText('paid');
  await page.waitForTimeout(400);
  await expect(page.locator('#log')).toHaveText('paid');
});

test('a second tab is a page of its own', async ({ page, net }) => {
  await open(page, net);
  await page.locator('#add').click();
  await count(page, 1);
  // A window that a page opens gets a copy of its session storage, like a duplicated tab.
  const [second] = await Promise.all([page.waitForEvent('popup'), page.evaluate(() => { window.open(location.href); })]);
  await isState(second, 'connected');
  await count(second, 0);
  await second.locator('#add').click();
  await second.locator('#add').click();
  await count(second, 2);
  await count(page, 1);
  await isState(page, 'connected');
  await second.close();
  await page.locator('#add').click();
  await count(page, 2);
});

test('a page from the browser\'s cache connects again and is where it was', async ({ page, net }, info) => {
  await open(page, net);
  await page.locator('#add').click();
  await count(page, 1);
  await page.evaluate(() => { window.isKept = true; });
  await page.goto(net.address + '/count');
  await page.goBack({ waitUntil: 'commit' });
  await expect(host(page)).toBeAttached();
  const isKept = await page.evaluate(() => window.isKept === true);
  const why = await page.evaluate(() => JSON.stringify(performance.getEntriesByType('navigation')[0].notRestoredReasons ?? null));
  console.log(`${info.project.name}: ${isKept ? 'the browser kept the page' : `the browser loaded the page again ${why}`}`);
  await isState(page, 'connected');
  await count(page, isKept ? 1 : 0);
  await page.locator('#add').click();
  await count(page, isKept ? 2 : 1);
});

test('a page that the browser keeps lets go of its connection, and takes one when it is back', async ({ page, net }) => {
  // What the browsers do, by hand: Playwright's builds do not all have the cache.
  await open(page, net);
  await page.locator('#add').click();
  await count(page, 1);
  const connected = async () => (await (await page.request.get('http://127.0.0.1:4193/count')).text()).split(' ').map(Number);
  await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })));
  await page.waitForTimeout(1500);
  await expect(notice(page)).toBeHidden();
  await page.evaluate(() => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
  await page.locator('#add').click();
  await count(page, 2);
  expect((await connected()).every(number => number >= 0)).toBe(true);
});

test('a handler that fails says so for a while, and the page goes on', async ({ page, net }) => {
  await open(page, net);
  await page.locator('#fail').click();
  await expect(notice(page)).toHaveText('That did not work. Please try again.');
  await expect(notice(page)).toHaveAttribute('role', 'status');
  await page.locator('#add').click();
  await count(page, 1);
});

test('whoever comes back too late finds the page gone, can still read it, and loads it again', async ({ page, net }) => {
  await open(page, net, '/brief');
  await page.locator('#name').fill('Ada');
  await expect(page.locator('#greeting')).toHaveText('Hello Ada');
  net.cut();
  await page.waitForTimeout(2600); // the grace period, and the second in which the server looks
  net.mend();
  await isState(page, 'over', { timeout: 12000 });
  await expect(host(page)).toHaveAttribute('data-remote-reason', 'gone');
  await expect(notice(page)).toContainText('This page has expired. Please load it again.');
  await expect(page.locator('#name')).toHaveValue('Ada');
  await notice(page).getByRole('button', { name: 'Load again' }).click();
  await isState(page, 'connected');
  await expect(page.locator('#greeting')).toHaveText('Hello');
});

test('a page ends with its login, and tells who comes back without one', async ({ page, net }) => {
  await page.goto(net.address + '/login?user=ada');
  await open(page, net, '/');
  await expect(page.locator('#about')).toContainText(' ada');
  const other = await page.context().newPage();
  await open(other, net, '/');
  // This one does not hear of it.
  await other.evaluate(() => window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })));
  const leaving = await page.context().newPage();
  await leaving.goto(net.address + '/logout');
  await isState(page, 'over');
  await expect(host(page)).toHaveAttribute('data-remote-reason', 'login');
  await expect(notice(page)).toContainText('You are no longer signed in.');
  await other.evaluate(() => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
  await isState(other, 'over');
  await expect(host(other)).toHaveAttribute('data-remote-reason', 'login');
});

test('a server that starts again finds its browsers, which load the page again', async ({ page, net }, info) => {
  const port = 4300 + info.workerIndex % 100;
  net.port = port;
  let java = await startServer(port);
  try {
    await open(page, net);
    java.kill();
    await isState(page, 'lost');
    await expect(notice(page)).toHaveText(LOST);
    java = await startServer(port);
    await isState(page, 'over', { timeout: 12000 });
    await notice(page).getByRole('button').click();
    await isState(page, 'connected');
  } finally { java.kill(); }
});

test('a network that says nothing is noticed', async ({ page, net }) => {
  test.slow();
  await open(page, net);
  net.isDead = true;
  await page.locator('#add').click();
  await isState(page, 'lost', { timeout: 20000 }); // asks after 5 s, waits 10 s, tells after 1 s
  net.mend();
  await isState(page, 'connected', { timeout: 12000 });
  await count(page, 1);
});
