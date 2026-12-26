import { test, expect } from '@playwright/test';

// Parked pages (ARCHITECTURE 16.14): the server has a page only while somebody uses it. One for everybody comes alive with
// the first sign of its user, and one that is left alone goes to sleep again. Page and program are those of remote.spec.

const isState = (page, state, options) => expect(page.locator('html')).toHaveAttribute('data-ui-remote', state, options);
const server = page => page.evaluate(() => ({ told: remoteFixtures.told(0).length, made: remoteFixtures.pagesMade(), alive: remoteFixtures.pagesAlive() }));
const sent = page => page.evaluate(() => [...remoteFixtures.sent()]);
const asleep = { told: 0, made: 0, alive: 0 };

/** From here on the time is the test's. The numbers of its timers are more than an `Int`, which the unminified program minds. */
const ownTime = page => page.clock.install();
const withSmallNumbers = () => {
  if (setTimeout(() => {}) < 1e12) return;
  for (const name of ['setTimeout', 'setInterval', 'requestAnimationFrame']) { const begin = window[name]; window[name] = (...all) => begin(...all) - 1e12; }
  for (const name of ['clearTimeout', 'clearInterval', 'cancelAnimationFrame']) { const end = window[name]; window[name] = number => end(number + 1e12); }
};
/** Shows the document at `path`, whose page waits as `wake` says and is `delay` milliseconds away. */
const open = async (page, path, wake, delay = 0) => {
  await page.goto(`${path}?wait`);
  await page.waitForFunction(() => window.remoteFixtures);
  await page.evaluate(withSmallNumbers);
  await page.evaluate(([wake, delay]) => remoteFixtures.start(delay, wake), [wake, delay]);
};
const staysParked = async page => {
  await page.waitForTimeout(150);
  await isState(page, 'parked');
  expect(await server(page)).toEqual(asleep);
};
/** The time goes on, for whoever does nothing. */
const wait = async (page, minutes) => {
  for (let i = 0; i < minutes * 3; i++) await page.clock.runFor(20_000);
};
const move = async page => { await page.mouse.move(200, 10); await page.mouse.move(210, 12); };

test.beforeEach(async ({ page }) => {
  page.failures = [];
  page.on('pageerror', error => page.failures.push(String(error)));
});
test.afterEach(async ({ page }) => expect(page.failures).toEqual([]));

for (const [sign, give] of Object.entries({
  'a pointer that moves': move,
  'a wheel that turns': page => page.mouse.wheel(0, 10),
  'a key': page => page.keyboard.press('Shift'),
})) test(`a page for everybody costs nothing until there is a sign of somebody: ${sign}`, async ({ page }) => {
  await open(page, '/remote', 'sign');
  await expect(page.locator('h1')).toHaveText('Desk');
  await staysParked(page);
  await give(page);
  await isState(page, 'connected');
  await page.click('#add');
  await expect(page.locator('#count')).toHaveText('1');
  expect(await server(page)).toMatchObject({ made: 1, alive: 1 });
});

test('a pointer that lies still is no sign', async ({ page }) => {
  await open(page, '/remote', 'sign');
  await page.mouse.move(100, 100);
  await staysParked(page);
});

test('the click that wakes a page counts, and so does what is entered meanwhile', async ({ page }) => {
  await open(page, '/remote', 'touch', 150);
  await isState(page, 'parked');
  await page.click('#add');
  await isState(page, 'connecting');
  await page.fill('#subject', 'half');
  await page.click('#add');
  await page.press('#subject', 'End');
  await page.keyboard.type(' awake');
  await isState(page, 'connected');
  await expect(page.locator('#count')).toHaveText('2');
  await expect(page.locator('#echo')).toHaveText('HALF AWAKE');
  await expect(page.locator('#subject')).toBeFocused();
});

test('a form that is sent before its page is there is sent once, with what was entered, and loads nothing', async ({ page }) => {
  await open(page, '/remote', 'touch', 100);
  await page.fill('#subject', 'early');
  await page.selectOption('#kind', 'sealed');
  await page.press('#subject', 'Enter');
  await expect.poll(() => sent(page)).toEqual(['early|Dear Ada,\n|sealed|false']);
  await expect(page.locator('#subject')).toHaveValue('');
  expect(page.url()).toMatch(/\?wait$/);
  await page.waitForTimeout(150);
  expect((await sent(page)).length).toBe(1);
});

test('a page that waits until it is wanted hears no sign, and its links are the browser\'s', async ({ page }) => {
  await open(page, '/remote', 'touch');
  await move(page);
  await page.mouse.wheel(0, 10);
  await page.keyboard.press('Shift');
  await page.evaluate(() => { location.hash = '#rows'; });
  await staysParked(page);
  await page.click('#to-letter');
  await expect(page.locator('h1')).toHaveText('Letter 1');
  await expect(page).toHaveURL(/\/remote\/letters\/1$/);
  // Another document, and not this page.
  await isState(page, 'connected');
  expect(await page.evaluate(() => remoteFixtures.told(0)[0])).toContain('/remote/letters/1');
});

test('a click counts where it was meant: not at the row that is there by now', async ({ page }) => {
  await open(page, '/remote/shelf', 'touch');
  await page.locator('#shelf button').nth(1).click();
  await expect.poll(() => sent(page)).toEqual(['take paper']);

  await open(page, '/remote/shelf', 'touch', 50);
  await page.evaluate(() => remoteFixtures.stock(['glue', 'ink', 'paper', 'wax']));
  await page.locator('#shelf button').nth(1).click();
  await isState(page, 'connected');
  await expect(page.locator('#shelf li')).toHaveCount(4);
  await page.waitForTimeout(100);
  expect(await sent(page)).toEqual([]);
  await page.locator('#shelf button').nth(1).click();
  await expect.poll(() => sent(page)).toEqual(['take ink']);
});

test('a form is not sent where something that was entered in it is lost', async ({ page }) => {
  await open(page, '/remote/shelf', 'touch', 50);
  // The page that is made has another field there than its document.
  await page.evaluate(() => { document.querySelector('#subject').name = 'before'; });
  await page.fill('#subject', 'much of it');
  await page.click('#order');
  await isState(page, 'connected');
  await expect(page.locator('#subject')).toHaveValue('');
  await page.waitForTimeout(100);
  expect(await sent(page)).toEqual([]);
});

test('a page that nobody uses for long is parked, and comes back with its user as they have left it', async ({ page }) => {
  await ownTime(page);
  await open(page, '/remote/shelf');
  await isState(page, 'connected');
  await page.fill('#subject', 'not sent');
  await page.selectOption('#kind', 'sealed');
  await wait(page, 4);
  await isState(page, 'connected');
  await wait(page, 2);
  await isState(page, 'parked');
  expect(await server(page)).toMatchObject({ made: 1, alive: 0 });
  await expect(page.locator('#shelf li')).toHaveCount(3);
  await wait(page, 10);
  await isState(page, 'parked');

  await page.evaluate(() => { window.field = document.querySelector('#subject'); });
  await page.click('#order');
  await expect.poll(() => sent(page)).toEqual(['order not sent|sealed']);
  await isState(page, 'connected');
  expect(await server(page)).toMatchObject({ made: 2, alive: 1 });
  expect(await page.evaluate(() => field === document.querySelector('#subject'))).toBe(true);
});

test('a page in a window that is not seen is parked sooner, and is there when it is seen again', async ({ page }) => {
  await ownTime(page);
  await open(page, '/remote/shelf');
  await isState(page, 'connected');
  const hide = isHidden => page.evaluate(isHidden => {
    Object.defineProperty(document, 'hidden', { value: isHidden, configurable: true });
    document.dispatchEvent(new Event('visibilitychange'));
  }, isHidden);
  await hide(true);
  await wait(page, 2);
  await isState(page, 'parked');
  await hide(false);
  await isState(page, 'connected');
  expect(await server(page)).toMatchObject({ made: 2, alive: 1 });
});

test('a page that is to go on goes on', async ({ page }) => {
  await ownTime(page);
  await open(page, '/remote/shelf');
  await isState(page, 'connected');
  await page.click('#play');
  await wait(page, 12);
  await isState(page, 'connected');
  expect(await server(page)).toMatchObject({ made: 1, alive: 1 });
});

test('a server without room for another page says so to who wants something of it, and takes it later', async ({ page }) => {
  await open(page, '/remote/shelf', 'sign');
  await page.evaluate(() => remoteFixtures.shut());
  await move(page);
  // No more than a sign, and nothing to say.
  await expect.poll(async () => (await server(page)).told).toBe(1);
  await isState(page, 'parked');
  await move(page);
  await page.waitForTimeout(100);
  expect((await server(page)).told).toBe(1);
  await page.locator('#shelf button').first().click();
  await isState(page, 'busy');
  await page.evaluate(() => remoteFixtures.restart());
  await page.waitForTimeout(100);
  await isState(page, 'busy');
  await page.locator('#shelf button').last().click();
  await isState(page, 'connected');
  // The click before nobody expects any more.
  await expect.poll(() => sent(page)).toEqual(['take wax']);
});

test('Back leads from a parked page to the one before, and to a place on it without the server', async ({ page }) => {
  await ownTime(page);
  await open(page, '/remote');
  await isState(page, 'connected');
  await page.click('#to-letter');
  await expect(page.locator('h1')).toHaveText('Letter 1');
  await wait(page, 6);
  await isState(page, 'parked');
  await page.evaluate(() => { location.hash = '#next'; });
  await page.evaluate(() => history.back());
  await page.waitForTimeout(50);
  await isState(page, 'parked');
  await page.evaluate(() => history.back());
  await expect(page.locator('h1')).toHaveText('Desk');
  await isState(page, 'connected');
});

test('a page that the browser has kept while another one was shown waits as it did at first', async ({ page }) => {
  const leaveAndReturn = () => page.evaluate(async () => {
    window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
    await new Promise(resolve => setTimeout(resolve, 30));
    const state = document.documentElement.getAttribute('data-ui-remote');
    window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }));
    return state;
  });
  await open(page, '/remote', 'sign');
  await move(page);
  await isState(page, 'connected');
  expect(await leaveAndReturn()).toBe('parked');
  await isState(page, 'parked');
  expect((await server(page)).alive).toBe(0);
  await page.click('#add');
  await expect(page.locator('#count')).toHaveText('1');

  await open(page, '/remote');
  await isState(page, 'connected');
  expect(await leaveAndReturn()).toBe('parked');
  await isState(page, 'connected');
});

// What the browser does by itself while there is no page: a fold that its user opens, and an island.

const isOpen = (page, fold) => page.evaluate(fold => document.querySelector(fold).open, fold);
const isShown = (page, fold, text) => expect(page.locator(`${fold} p`)).toHaveText(text);

for (const [way, openIt] of Object.entries({
  'a click': page => page.click('#own-title'),
  'a key': async page => { await page.focus('#own-title'); await page.keyboard.press('Enter'); },
})) test(`what its user has opened stays open when the page comes: ${way}`, async ({ page }) => {
  await open(page, '/remote/folds', 'touch', 50);
  await page.evaluate(() => {
    window.shutAgain = 0;
    document.querySelector('#own').addEventListener('toggle', event => { if (!event.target.open) window.shutAgain++; });
  });
  await openIt(page);
  expect(await isOpen(page, '#own')).toBe(true);
  await page.click('#beside');
  await isState(page, 'connected');
  await expect.poll(() => sent(page)).toEqual(['beside']);
  expect(await isOpen(page, '#own')).toBe(true);
  expect(await page.evaluate(() => window.shutAgain)).toBe(0);
  await page.click('#own-title');
  expect(await isOpen(page, '#own')).toBe(false);
});

test('a fold that the page opens itself is open once it has something in it', async ({ page }) => {
  await open(page, '/remote/folds', 'touch', 50);
  await page.click('#led-title');
  await isShown(page, '#led', 'What the page has for it');
  expect(await isOpen(page, '#led')).toBe(true);
  expect(await sent(page)).toEqual(['led']);
  await page.click('#led-title');
  await expect(page.locator('#led p')).toHaveCount(0);
  await expect.poll(() => isOpen(page, '#led')).toBe(false);
});

test('of a page that was parked the browser\'s fold is as it was left, and the page\'s own begins anew', async ({ page }) => {
  await ownTime(page);
  await open(page, '/remote/folds');
  await isState(page, 'connected');
  await page.click('#own-title');
  await page.click('#led-title');
  await isShown(page, '#led', 'What the page has for it');
  await wait(page, 6);
  await isState(page, 'parked');
  expect(await isOpen(page, '#led')).toBe(true);
  await page.click('#beside');
  await isState(page, 'connected');
  expect(await isOpen(page, '#own')).toBe(true);
  expect(await isOpen(page, '#led')).toBe(false);
  await expect(page.locator('#led p')).toHaveCount(0);

  // One that is opened while the page is parked, which comes by that.
  await page.click('#own-title');
  await wait(page, 6);
  await isState(page, 'parked');
  await page.click('#own-title');
  await isState(page, 'connected');
  expect(await isOpen(page, '#own')).toBe(true);
  await page.click('#led-title');
  await isShown(page, '#led', 'What the page has for it');
});

test.describe('on a telephone', () => {
  test.use({ hasTouch: true, viewport: { width: 390, height: 800 } });
  test('the first touch opens a fold, and it stays open', async ({ page }) => {
    await open(page, '/remote/folds', 'touch', 50);
    await page.tap('#own-title');
    await isState(page, 'connected');
    expect(await isOpen(page, '#own')).toBe(true);
    await page.tap('#led-title');
    await isShown(page, '#led', 'What the page has for it');
    expect(await isOpen(page, '#led')).toBe(true);
  });
});

/** What the programs of the islands would make. */
const fill = page => page.evaluate(() => {
  for (const island of document.querySelectorAll('quiet-box,heard-box'))
    if (!island.firstChild) island.innerHTML = '<button type="button">Copy</button><input><form><button>Look</button></form>';
  window.addEventListener('submit', event => { if (event.target.closest('quiet-box')) event.preventDefault(); }, true);
});
const useQuietly = async (page, island) => {
  await page.fill(`${island} input`, 'nobody hears');
  await page.press(`${island} input`, 'Enter');
};

test('what happens in an island wakes a page that listens there, and no other', async ({ page }) => {
  await open(page, '/remote/folds', 'touch');
  await fill(page);
  await useQuietly(page, '#quiet');
  await page.click('#quiet button >> nth=0');
  await page.click('#quiet form button');
  await useQuietly(page, '#amid');
  await staysParked(page);
  // The element around this one hears a click, as in a page that is there.
  await page.click('#amid button >> nth=0');
  await isState(page, 'connected');
  await expect.poll(() => sent(page)).toEqual(['around']);
  await expect(page.locator('#quiet input')).toHaveValue('nobody hears');

  await open(page, '/remote/folds', 'touch');
  await fill(page);
  await page.click('#heard button >> nth=0');
  await isState(page, 'connected');

  await open(page, '/remote/folds', 'touch');
  await fill(page);
  await page.fill('#heard input', 'somebody may');
  await isState(page, 'connected');
});

test('a page that has lived sleeps on while only an island is used', async ({ page }) => {
  await ownTime(page);
  await open(page, '/remote/folds', 'touch');
  await page.click('#beside');
  await isState(page, 'connected');
  await fill(page);
  await wait(page, 6);
  await isState(page, 'parked');
  const before = (await server(page)).told;
  await useQuietly(page, '#quiet');
  await page.click('#quiet button >> nth=0');
  await useQuietly(page, '#amid');
  await page.waitForTimeout(100);
  await isState(page, 'parked');
  expect((await server(page)).told).toBe(before);
  await page.click('#heard button >> nth=0');
  await isState(page, 'connected');
  expect(await server(page)).toMatchObject({ made: 2, alive: 1 });
});

// How a page ends that does not come about.

const asked = page => page.evaluate(() => remoteFixtures.told(0).filter(text => text.startsWith('{"open"')).length);

test('a page that is gone as soon as it comes is asked for less and less often', async ({ page }) => {
  await ownTime(page);
  await open(page, '/remote/shelf');
  await isState(page, 'connected');
  await wait(page, 1);
  expect(await asked(page)).toBe(1);
  // One that has stood for a while comes back at once.
  await page.evaluate(() => remoteFixtures.end(4000));
  await page.clock.runFor(500);
  await isState(page, 'connected');
  expect(await asked(page)).toBe(2);

  await page.evaluate(() => { window.ends = setInterval(() => remoteFixtures.end(4000), 50); });
  await page.clock.runFor(60_000);
  const often = await asked(page);
  expect(often).toBeGreaterThan(5);
  expect(often).toBeLessThan(25);
  await page.evaluate(() => clearInterval(window.ends));
  await page.clock.runFor(25_000);
  await isState(page, 'connected');
});

test('a page that fails again and again is not asked for any more, and shows what it had', async ({ page }) => {
  await ownTime(page);
  await open(page, '/remote/shelf');
  await isState(page, 'connected');
  await page.fill('#subject', 'to be copied');
  await page.evaluate(() => remoteFixtures.end(4002));
  await isState(page, 'over');
  await move(page);
  await page.click('#play');
  await wait(page, 2);
  await isState(page, 'over');
  expect(await asked(page)).toBe(1);
  await expect(page.locator('#subject')).toHaveValue('to be copied');
});
