import { test as base, expect } from '../strict.mjs';
import { network } from '../network.mjs';

// Documents whose page comes alive when somebody is there, or wants something of it (docs/ARCHITECTURE.md 4.6;
// remote-tests TestServer, the applications `asleep` and `full`).

const test = base.extend({
  net: async ({}, use) => { const net = await network(); await use(net); net.close(); },
});

const BUSY = 'There is a lot going on here right now. You can read on. Please try again in a moment.';
const host = page => page.locator('[data-remote]');
const notice = page => page.locator('.scala-ee-remote-notice');
const isState = (page, state, options) => expect(host(page)).toHaveAttribute('data-remote-state', state, options);
const count = (page, value) => expect(page.locator('#count')).toHaveText(String(value));

/** What the page asks the server for after its document. */
function asked(page) {
  const asked = [];
  page.on('request', request => { if (/\/(start|alive)$/.test(request.url())) asked.push(new URL(request.url()).pathname); });
  page.on('websocket', socket => asked.push(new URL(socket.url()).pathname));
  return asked;
}

async function stays(page, state, asked) {
  await page.waitForTimeout(400);
  await isState(page, state);
  expect(asked).toEqual([]);
}

test('a page that nobody uses costs the server its document and nothing else', async ({ page, net }) => {
  const requests = asked(page);
  const answer = await page.goto(net.address + '/asleep/desk');
  expect(await answer.text()).not.toContain('ticket');
  expect(answer.headers()['cache-control']).toBe('public, max-age=60');
  await isState(page, 'parked');
  await count(page, 0);
  await stays(page, 'parked', requests);
});

for (const [sign, give] of Object.entries({
  'a pointer that moves': async page => { await page.mouse.move(100, 100); await page.mouse.move(110, 100); },
  'the wheel': page => page.mouse.wheel(0, 10),
  'a key': page => page.keyboard.press('Shift'),
})) test(`the page comes alive with the first sign of a human: ${sign}`, async ({ page, net }, info) => {
  await page.goto(net.address + '/asleep/desk');
  await isState(page, 'parked');
  await page.evaluate(() => {
    window.took = new Promise(resolve => {
      let from = 0;
      for (const name of ['pointermove', 'wheel', 'keydown']) window.addEventListener(name, () => { from = performance.now(); }, true);
      new MutationObserver(() => { if (document.querySelector('[data-remote]').dataset.remoteState === 'connected') resolve(performance.now() - from); })
        .observe(document.querySelector('[data-remote]'), { attributes: true });
    });
  });
  await give(page);
  await isState(page, 'connected');
  console.log(`${info.project.name}: alive ${Math.round(await page.evaluate(() => window.took))} ms after ${sign}`);
  await expect(page.locator('#about')).toContainText('x'); // the window's size, which the document did not know
  await expect(page.locator('#about')).not.toContainText('0x0');
  await page.locator('#add').click();
  await count(page, 1);
});

test('a pointer that lies still says nothing', async ({ page, net }) => {
  const requests = asked(page);
  await page.goto(net.address + '/asleep/desk');
  await isState(page, 'parked');
  await page.mouse.move(100, 100);
  await stays(page, 'parked', requests);
});

test('the click that wakes the page counts, and what is typed meanwhile as well', async ({ page, net }) => {
  await page.goto(net.address + '/asleep/desk?wake=touch');
  await isState(page, 'parked');
  net.latency = 200;
  await page.locator('#add').click();
  await isState(page, 'connecting');
  await page.locator('#row').click();
  await page.locator('#name').pressSequentially('Ada');
  await expect(page.locator('#add')).toHaveAttribute('data-remote-waiting', '');
  await isState(page, 'connected');
  await count(page, 1);
  await expect(page.locator('#rows li')).toHaveText(['row 1']);
  await expect(page.locator('#greeting')).toHaveText('Hello Ada');
  await expect(page.locator('#name')).toBeFocused();
});

test('a page that waits for a touch does not hear a sign, and hears a touch', async ({ page, net }) => {
  const requests = asked(page);
  await page.goto(net.address + '/asleep/desk?wake=touch');
  await isState(page, 'parked');
  await page.mouse.move(100, 100);
  await page.mouse.move(110, 110);
  await page.mouse.wheel(0, 10);
  await page.keyboard.press('Shift');
  await page.locator('#about').click(); // nobody listens there
  await stays(page, 'parked', requests);
  await page.locator('#name').click();
  await isState(page, 'connected');
});

test('an island that tells something wakes the page, and is heard', async ({ page, net }) => {
  await page.goto(net.address + '/asleep/island?key=asleep&wake=touch');
  await isState(page, 'parked');
  await page.locator('#note textarea').evaluate(area => area.dispatchEvent(new KeyboardEvent('keydown', { key: 'F4' })));
  await isState(page, 'connected');
  await expect(page.locator('#log')).toHaveText('{"text":"HELLO"}');
});

test('a link of a page that sleeps leads on, to another that sleeps', async ({ page, net }) => {
  const requests = asked(page);
  await page.goto(net.address + '/asleep/routes/?wake=touch');
  await isState(page, 'parked');
  await page.locator('#to-list').click();
  await expect(page).toHaveURL(net.address + '/asleep/routes/list');
  await expect(page.locator('h1')).toHaveText('List');
  await isState(page, 'parked');
  expect(requests).toEqual([]);
});

test('a page that is not to come alive says so to who touches it', async ({ page, net }) => {
  const requests = asked(page);
  await page.goto(net.address + '/asleep/desk?wake=never');
  await isState(page, 'parked');
  await page.locator('#add').click();
  await expect(notice(page)).toHaveText(BUSY);
  await stays(page, 'parked', requests);
  await expect(page.locator('#add')).not.toHaveAttribute('data-remote-waiting', /.*/);
});

test('a page that is parked again wakes with its user, and has what was entered', async ({ page, net }) => {
  await page.goto(net.address + '/asleep/client?key=asleep-again');
  await page.locator('#name').fill('Ada and friends');
  await isState(page, 'connected');
  await isState(page, 'parked', { timeout: 10000 }); // nobody does anything for two seconds
  await page.mouse.move(100, 100);
  await page.mouse.move(110, 110);
  await isState(page, 'connected');
  await expect(page.locator('#name')).toHaveValue('Ada and friends');
  // Who loads it again finds it as well, without another sign.
  await page.reload();
  await isState(page, 'connected');
  await expect(page.locator('#name')).toHaveValue('Ada and friends');
});

test('a server that has no room says so to who touches the page, which can be read on, and takes it later', async ({ page, browser, net }) => {
  const other = await (await browser.newContext()).newPage();
  await other.goto(net.address + '/full/one');
  await other.locator('#add').click();
  await count(other, 1);
  await page.goto(net.address + '/full/two');
  await isState(page, 'parked');
  await count(page, 0);
  await page.mouse.move(100, 100);
  await page.mouse.move(110, 110); // no more than a sign, and nothing to say
  await page.waitForTimeout(300);
  await expect(notice(page)).toBeEmpty();
  await page.locator('#add').click();
  await expect(notice(page)).toHaveText(BUSY);
  await isState(page, 'parked');
  await other.context().close();
  await expect.poll(async () => {
    await page.locator('#add').click();
    await page.waitForTimeout(200);
    return await host(page).getAttribute('data-remote-state');
  }).toBe('connected');
  await count(page, 1); // and not the clicks before, which nobody expected any more
});
