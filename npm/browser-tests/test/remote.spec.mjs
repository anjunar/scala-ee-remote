import { test, expect } from '@playwright/test';

// Scala EE UI Remote (ARCHITECTURE 16): the page lives on a server, and the browser's program (`remote-client`) shows it
// and tells what the user does. Here both are in the document, with a connection in memory between them that the tests
// delay and cut (RemoteFixtures); the first markup comes from Node.js.

const connected = page => page.waitForSelector('html[data-ui-remote=connected]');
const open = async (page, path = '/remote') => {
  await page.goto(path);
  await connected(page);
};
// The page's program has told everything, and got everything that came of it.
const settled = page => page.waitForFunction(async () => {
  const before = remoteFixtures.told(0).length + remoteFixtures.heard(0).length;
  await new Promise(resolve => setTimeout(resolve, 40));
  return before === remoteFixtures.told(0).length + remoteFixtures.heard(0).length;
});

test.beforeEach(async ({ page }) => {
  page.failures = [];
  page.on('pageerror', error => page.failures.push(String(error)));
});
test.afterEach(async ({ page }) => expect(page.failures).toEqual([]));

test('the program takes over the markup of the first answer, node by node', async ({ page }) => {
  await page.goto('/remote?wait');
  await page.waitForFunction(() => window.remoteFixtures);
  const changes = await page.evaluate(async () => {
    // A control's value is in the markup of the first answer, and is a property from then on.
    const markup = () => {
      const copy = document.documentElement.cloneNode(true);
      copy.removeAttribute('data-ui-remote');
      copy.querySelectorAll('input,select,option').forEach(control => ['value', 'selected', 'checked'].forEach(name => control.removeAttribute(name)));
      copy.querySelectorAll('textarea').forEach(area => { area.textContent = ''; });
      copy.querySelectorAll('[style]').forEach(element => element.setAttribute('style', element.style.cssText));
      return copy.outerHTML.replace(/<!--.*?-->/g, '');
    };
    const values = () => [...document.querySelectorAll('input,textarea,select')].map(control => [control.name, control.value, control.checked]);
    const before = { markup: markup(), values: values() };
    const nodes = [...document.querySelectorAll('*')];
    const observer = new MutationObserver(() => {});
    observer.observe(document, { subtree: true, childList: true, characterData: true });
    remoteFixtures.start(0);
    while (document.documentElement.getAttribute('data-ui-remote') !== 'connected') await new Promise(resolve => setTimeout(resolve, 5));
    const records = observer.takeRecords();
    observer.disconnect();
    return {
      kept: nodes.every(node => node.isConnected),
      // Only the anchors of the first rendering go: they are comments.
      others: records.flatMap(record => [...record.addedNodes, ...record.removedNodes]).filter(node => node.nodeType !== 8).length,
      texts: records.filter(record => record.type === 'characterData').length,
      before, after: { markup: markup(), values: values() },
    };
  });
  expect(changes.others).toBe(0);
  expect(changes.texts).toBe(0);
  expect(changes.kept).toBe(true);
  expect(changes.after).toEqual(changes.before);
});

test('a click runs on the server and changes the page', async ({ page }) => {
  await open(page);
  await page.click('#add');
  await page.click('#add');
  await expect(page.locator('#count')).toHaveText('2');
  expect(await page.evaluate(() => remoteFixtures.counted())).toBe(2);
  // Two messages of a click, and what they made of the page: nothing else is said.
  expect(await page.evaluate(() => remoteFixtures.heard(0).at(-1))).toMatch(/^\{"n":\d+,"done":2,"do":\[\["t",\d+,"2"\]\]\}$/);
});

test('a change on the server comes by itself', async ({ page }) => {
  await open(page);
  await page.evaluate(() => { remoteFixtures.append('from outside'); remoteFixtures.count(42); });
  await expect(page.locator('#count')).toHaveText('42');
  await expect(page.locator('#rows li').last()).toHaveText('from outside');
});

test('rows that move keep their elements, their focus and what is typed in them', async ({ page }) => {
  await open(page);
  await page.evaluate(() => { window.first = [...document.querySelectorAll('#rows li')]; });
  await page.locator('#rows input[title=c]').fill('typed');
  await page.locator('#rows input[title=c]').evaluate(input => input.setSelectionRange(1, 3));
  await page.evaluate(() => document.querySelector('#rotate').click());
  await expect(page.locator('#rows li').first()).toHaveText('c');
  expect(await page.evaluate(() => {
    const now = [...document.querySelectorAll('#rows li')];
    const input = now[0].querySelector('input');
    return {
      same: now.map(row => first.indexOf(row)), value: input.value, focus: document.activeElement === input,
      caret: [input.selectionStart, input.selectionEnd],
    };
  })).toEqual({ same: [2, 0, 1], value: 'typed', focus: true, caret: [1, 3] });
});

test('typing goes on while the page answers slowly, and nothing typed is lost', async ({ page }) => {
  await open(page);
  await page.evaluate(() => remoteFixtures.delay(60));
  await page.locator('#subject').pressSequentially('good morning, world', { delay: 15 });
  expect(await page.locator('#subject').inputValue()).toBe('good morning, world');
  await expect(page.locator('#echo')).toHaveText('GOOD MORNING, WORLD');
  expect(await page.locator('#subject').inputValue()).toBe('good morning, world');
});

test('the page may set what the user typed, and the caret stays where it is otherwise', async ({ page }) => {
  await open(page);
  await page.fill('#subject', 'abc');
  await page.click('#clear');
  await expect(page.locator('#subject')).toHaveValue('');
  await expect(page.locator('#echo')).toHaveText('');

  await page.locator('#subject').pressSequentially('hello');
  await page.locator('#subject').evaluate(input => input.setSelectionRange(2, 2));
  await page.keyboard.type('XY');
  await expect(page.locator('#echo')).toHaveText('HEXYLLO');
  await page.evaluate(() => remoteFixtures.append('x'));
  await expect(page.locator('#rows li').last()).toHaveText('x');
  expect(await page.locator('#subject').evaluate(input => [input.value, input.selectionStart])).toEqual(['heXYllo', 4]);
});

test('a form is sent with all of its values, without a load', async ({ page }) => {
  await open(page);
  await page.fill('#subject', 'Hello');
  await page.fill('#body', 'one\ntwo');
  await page.selectOption('#kind', 'sealed');
  await page.check('#urgent');
  await page.press('#subject', 'Enter');
  await expect(page.locator('#subject')).toHaveValue('');
  expect(await page.evaluate(() => remoteFixtures.sent())).toEqual(['Hello|one\ntwo|sealed|true']);
  expect(new URL(page.url()).search).toBe('');
});

test('the page moves the focus', async ({ page }) => {
  await open(page);
  await page.click('#focus');
  await expect(page.locator('#subject')).toBeFocused();
});

test('keys go from the inside out until a handler stops them', async ({ page }) => {
  await open(page);
  await page.focus('#keyed');
  await page.keyboard.press('a');
  await page.keyboard.press('x');
  await page.keyboard.press('Control+b');
  await settled(page);
  expect(await page.evaluate(() => remoteFixtures.keys())).toEqual(['inner a', 'outer a', 'inner x', 'inner Control ctrl', 'outer Control', 'inner b ctrl', 'outer b']);
});

test('keys that the page takes are kept from the browser, and only those are told', async ({ page }) => {
  await open(page);
  await page.fill('#body', 'one');
  await page.press('#body', 'End');
  const before = await page.evaluate(() => remoteFixtures.told(0).length);
  for (const key of ['Enter', 'a', 'Control+Enter', 'b', 'Control+s', 'Enter']) await page.keyboard.press(key);
  await settled(page);
  expect(await page.inputValue('#body')).toBe('oneab');
  expect(await page.evaluate(() => remoteFixtures.keys())).toEqual(['body Enter', 'body Ctrl+s', 'body Enter']);
  expect(await page.evaluate(from => remoteFixtures.told(from).filter(text => text.includes('"keydown"')).length, before)).toBe(3);
});

test('a pointer that moves is told as often as the page answers, and always before what comes next', async ({ page }) => {
  await open(page);
  await page.evaluate(() => {
    remoteFixtures.delay(20);
    const area = document.querySelector('#area');
    for (let x = 1; x <= 50; x++) area.dispatchEvent(new PointerEvent('pointermove', { bubbles: true, clientX: x }));
    area.dispatchEvent(new PointerEvent('pointerup', { bubbles: true, clientX: 51 }));
  });
  await settled(page);
  expect(await page.evaluate(() => remoteFixtures.keys())).toEqual(['move 1', 'move 50', 'up 51']);
});

test('a default that the page declares to prevent is prevented in the browser', async ({ page }) => {
  await open(page);
  expect(await page.evaluate(() => {
    const event = new MouseEvent('contextmenu', { bubbles: true, cancelable: true, button: 2 });
    document.querySelector('#menu').dispatchEvent(event);
    return event.defaultPrevented;
  })).toBe(true);
  await settled(page);
  expect(await page.evaluate(() => remoteFixtures.keys())).toEqual(['menu 2']);
});

test('links change the page and the address, Back and Forward bring back both and the place', async ({ page }) => {
  await open(page);
  await page.evaluate(() => { window.isSame = true; });
  await page.locator('#to-letter').scrollIntoViewIfNeeded();
  const place = await page.evaluate(() => scrollY);
  expect(place).toBeGreaterThan(1000);
  await page.click('#to-letter');
  await expect(page.locator('h1')).toHaveText('Letter 1');
  await expect(page).toHaveURL(/\/remote\/letters\/1$/);
  await expect(page).toHaveTitle('Letter 1');
  await expect.poll(() => page.evaluate(() => scrollY)).toBe(0);
  await page.click('#next');
  await expect(page.locator('h1')).toHaveText('Letter 2');
  await page.goBack();
  await expect(page.locator('h1')).toHaveText('Letter 1');
  await page.goBack();
  await expect(page.locator('h1')).toHaveText('Desk');
  await expect(page).toHaveTitle('Desk');
  await expect.poll(() => page.evaluate(() => scrollY)).toBe(place);
  await page.goForward();
  await expect(page.locator('h1')).toHaveText('Letter 1');
  await expect(page).toHaveURL(/\/remote\/letters\/1$/);
  expect(await page.evaluate(() => window.isSame && remoteFixtures.pagesMade() === 1)).toBe(true);
});

test('a link with a key pressed is the browser\'s', async ({ page, context }) => {
  await open(page, '/remote/letters/5');
  const [other] = await Promise.all([context.waitForEvent('page'), page.click('#next', { modifiers: ['ControlOrMeta'] })]);
  await connected(other);
  await expect(other.locator('h1')).toHaveText('Letter 6');
  await expect(page.locator('h1')).toHaveText('Letter 5');
});

test('a list to choose from opens below its box, or above where there is no room', async ({ page }) => {
  await open(page, '/remote/choice');
  const place = () => page.evaluate(() => {
    const box = document.querySelector('[role=combobox]').getBoundingClientRect();
    const list = document.querySelector('.ui-combo-box__dropdown').getBoundingClientRect();
    // Firefox has fractions of a pixel in between.
    const round = value => Math.round(value) + 0;
    return { left: round(list.left - box.left), below: round(list.top - box.bottom), above: round(box.top - list.bottom), wide: list.width >= box.width };
  });
  await page.click('[role=combobox]');
  await expect(page.locator('.ui-combo-box__dropdown')).toBeVisible();
  expect(await place()).toMatchObject({ left: 0, below: 4, wide: true });
  await page.click('[role=combobox]');
  await expect(page.locator('.ui-combo-box__dropdown')).toHaveCount(0);

  await page.evaluate(() => { document.querySelector('section').style.paddingTop = `${innerHeight - 100}px`; });
  await page.focus('[role=combobox]');
  await page.keyboard.press('ArrowDown');
  await expect(page.locator('.ui-combo-box__dropdown')).toBeVisible();
  expect(await place()).toMatchObject({ left: 0, above: 4 });
  await page.locator('.ui-combo-box__dropdown').getByText('Grace', { exact: true }).click({ timeout: 3000 });
  await expect(page.locator('#chosen')).toHaveText('Grace');
  await expect(page.locator('.ui-combo-box__dropdown')).toHaveCount(0);
});

test('a lost connection comes back to the same page, and what was done meanwhile is done once', async ({ page }) => {
  await open(page);
  await page.click('#add');
  await page.fill('#subject', 'before');
  await page.evaluate(() => { window.row = document.querySelector('#rows li'); remoteFixtures.cut(false); });
  await page.waitForSelector('html[data-ui-remote=lost]');
  await page.click('#add');
  await page.click('#add');
  await page.press('#subject', 'End');
  await page.keyboard.type(' and after');
  await page.evaluate(() => { remoteFixtures.append('meanwhile'); remoteFixtures.reach(); });
  await connected(page);
  await expect(page.locator('#count')).toHaveText('3');
  await expect(page.locator('#echo')).toHaveText('BEFORE AND AFTER');
  await expect(page.locator('#rows li').last()).toHaveText('meanwhile');
  expect(await page.evaluate(() => [remoteFixtures.counted(), remoteFixtures.pagesMade(), row.isConnected])).toEqual([3, 1, true]);
});

test('connections that break all the time lose and repeat nothing', async ({ page }) => {
  await open(page);
  await page.evaluate(async () => {
    remoteFixtures.delay(4);
    const add = document.querySelector('#add');
    const wait = time => new Promise(resolve => setTimeout(resolve, time));
    for (let i = 0; i < 60; i++) {
      add.click();
      if (i % 3 === 0) remoteFixtures.append(`during ${i}`);
      if (i % 6 === 5) remoteFixtures.cut(true);
      await wait(i % 7);
    }
  });
  await expect(page.locator('#count')).toHaveText('60', { timeout: 20000 });
  await settled(page);
  expect(await page.evaluate(() => [remoteFixtures.counted(), remoteFixtures.pagesMade()])).toEqual([60, 1]);
  await expect(page.locator('#rows li')).toHaveCount(23);
});

test('a server that knows the page no more makes a new one, and gets what the user typed', async ({ page }) => {
  await open(page);
  await page.fill('#subject', 'kept');
  await page.fill('#body', 'this as well');
  await page.selectOption('#kind', 'sealed');
  await page.check('#urgent');
  await page.focus('#subject');
  await page.evaluate(() => { window.field = document.querySelector('#subject'); field.setSelectionRange(2, 2); remoteFixtures.restart(); });
  await page.waitForFunction(() => remoteFixtures.pagesMade() === 1);
  await connected(page);
  await expect(page.locator('#echo')).toHaveText('KEPT');
  expect(await page.evaluate(() => ({ same: field === document.querySelector('#subject'), focus: document.activeElement === field, caret: field.selectionStart })))
    .toEqual({ same: true, focus: true, caret: 2 });
  await page.click('#send');
  await expect(page.locator('#subject')).toHaveValue('');
  expect(await page.evaluate(() => remoteFixtures.sent())).toEqual(['kept|this as well|sealed|true']);
});

test('a server that is new sets a field that the user has changed long before', async ({ page }) => {
  await open(page);
  for (let i = 0; i < 5; i++) await page.click('#add');
  await page.fill('#subject', 'mine');
  await page.click('#clear');
  await expect(page.locator('#subject')).toHaveValue('');
  await page.evaluate(() => { remoteFixtures.restart(); remoteFixtures.cut(true); });
  await page.waitForFunction(() => remoteFixtures.pagesMade() === 1);
  await connected(page);
  await page.click('#template');
  await expect(page.locator('#subject')).toHaveValue('From a template');
});

test('typing goes to the server in steps, and is there before whatever the user does next', async ({ page }) => {
  await open(page);
  await page.focus('#subject');
  await settled(page);
  const from = await page.evaluate(() => [remoteFixtures.told(0).length, remoteFixtures.heard(0).length]);
  const messages = () => page.evaluate(([told, heard]) => [remoteFixtures.told(told), remoteFixtures.heard(heard)], from);
  await page.keyboard.type('The engine weaves patterns as the loom', { delay: 40 });
  await expect(page.locator('#echo')).toHaveText('THE ENGINE WEAVES PATTERNS AS THE LOOM');
  // 38 keys in more than a second and a half, which took three messages each. The browser says what it has got along with the next event.
  let [told, heard] = await messages();
  expect(told.length).toBeLessThan(16);
  expect(heard.length).toBeLessThan(14);
  // The first key is shown at once.
  expect(told[0]).toContain(',"T"]]');
  await page.keyboard.type('!?');
  await page.click('#send');
  await expect(page.locator('#subject')).toHaveValue('');
  expect((await page.evaluate(() => remoteFixtures.sent()))[0]).toMatch(/^The engine weaves patterns as the loom!\?\|/);
  await page.focus('#keyed');
  await page.keyboard.type('ab');
  await page.waitForTimeout(400);
  // No key is left out where a listener wants to hear of them.
  expect((await page.evaluate(() => remoteFixtures.keys())).filter(key => key.startsWith('inner'))).toEqual(['inner a', 'inner b']);
  await page.waitForTimeout(1200);
  [told] = await messages();
  expect(told.at(-1)).toMatch(/^{"seen":\d+}$/);
});

test('what is typed before the connection is there is not lost', async ({ page }) => {
  await page.goto('/remote?wait');
  await page.waitForFunction(() => window.remoteFixtures);
  await page.fill('#subject', 'early');
  await page.check('#urgent');
  await page.evaluate(() => remoteFixtures.start(30));
  await page.press('#subject', 'End');
  await page.keyboard.type(' bird');
  await connected(page);
  await expect(page.locator('#echo')).toHaveText('EARLY BIRD');
  await expect(page.locator('#subject')).toHaveValue('early bird');
  await expect(page.locator('#urgent')).toBeChecked();
});

test('a page whose browser goes away ends', async ({ page }) => {
  await open(page);
  expect(await page.evaluate(async () => {
    window.dispatchEvent(new PageTransitionEvent('pagehide'));
    await new Promise(resolve => setTimeout(resolve, 20));
    return remoteFixtures.told(0).at(-1);
  })).toBe('{"leave":1}');
});
