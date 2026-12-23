import { test as base, expect } from '../strict.mjs';
import { network } from '../network.mjs';

// The page's document, which the server has written, until the page takes it over (docs/ARCHITECTURE.md 4.5 and 6.8;
// remote-tests TestPages, TestRoutes, TestIslands and TestTables).

const test = base.extend({
  net: async ({}, use) => { const net = await network(); await use(net); net.close(); },
});

const host = page => page.locator('[data-remote]');
const notice = page => page.locator('.scala-ee-remote-notice');
const isState = (page, state, options) => expect(host(page)).toHaveAttribute('data-remote-state', state, options);

/** Shows a document whose page nobody reaches until `go` is called. */
async function served(page, address) {
  const waiting = [];
  let isOpen = false;
  await page.routeWebSocket(/\/_remote\//, async socket => {
    if (!isOpen) await new Promise(resolve => waiting.push(resolve));
    socket.connectToServer();
  });
  const answer = await page.goto(address);
  await expect(host(page)).toHaveAttribute('data-remote-state', 'connecting');
  await page.evaluate(() => { window.known = [...document.querySelectorAll('[data-remote] *')]; });
  return { answer, go: async () => { isOpen = true; waiting.forEach(resolve => resolve()); await isState(page, 'connected'); } };
}

test('the page is there at once, and its elements stay when it comes alive', async ({ page, net }) => {
  const { answer, go } = await served(page, net.address + '/open/desk?day=today');
  expect(answer.status()).toBe(200);
  expect(await answer.text()).toContain('/open/desk?day=today en ');
  await expect(page.locator('#count')).toHaveText('0');
  await go();
  await expect(page.locator('#about')).toContainText(await page.evaluate(() => `${innerWidth}x${innerHeight} nobody`));
  const left = await page.evaluate(() => window.known.filter(element => !element.isConnected).map(element => element.outerHTML));
  expect(left).toEqual([]);
  // Nothing of the document's own is left, and nothing is there twice.
  expect(await page.evaluate(() => document.querySelector('[data-remote-served]').outerHTML.match(/data-remote-(on|properties|style|waiting)/))).toBeNull();
  await expect(page.locator('#count')).toHaveCount(1);
  await page.locator('#add').click();
  await expect(page.locator('#count')).toHaveText('1');
});

test('what the user does before the page is there, it gets then, in this order', async ({ page, net }) => {
  const { go } = await served(page, net.address + '/open');
  await page.locator('#add').click();
  await page.locator('#add').click();
  await page.locator('#row').click();
  await expect(page.locator('#add')).toHaveAttribute('data-remote-waiting', '');
  await page.locator('#notes').fill('one\ntwo');
  await page.locator('#name').pressSequentially('Ada Lovelace');
  await page.locator('#name').press('Enter');
  await page.locator('#name').press('Enter');
  await page.locator('#name').evaluate(field => field.setSelectionRange(3, 5));
  await expect(page.locator('#count')).toHaveText('0');
  await go();
  await expect(page.locator('#count')).toHaveText('2');
  await expect(page.locator('#rows li')).toHaveText(['row 1']);
  await expect(page.locator('#greeting')).toHaveText('Hello Ada Lovelace');
  await expect(page.locator('#length')).toHaveText('7');
  await expect(page.locator('#log')).toHaveText('sent');
  await expect(page.locator('#add')).not.toHaveAttribute('data-remote-waiting', /.*/);
  expect(await page.evaluate(() => { const field = document.activeElement; return [field.id, field.value, field.selectionStart, field.selectionEnd]; }))
    .toEqual(['name', 'Ada Lovelace', 3, 5]);
  await page.keyboard.type('!');
  await expect(page.locator('#greeting')).toHaveText('Hello Ada!ovelace');
});

test('where the page is another one than its document, the page is right, and the user keeps what is theirs', async ({ page, net }) => {
  const { go } = await served(page, net.address + '/open/served');
  await expect(page.locator('main')).toContainText('Only the document has it');
  await expect(page.locator('#words')).toHaveText('one written <three> & four');
  await expect(page.locator('#styled')).toHaveCSS('max-width', '250px');
  await expect(page.locator('#marked')).toBeChecked();
  await expect(page.locator('#color')).toHaveValue('green');
  await expect(page.locator('#first')).toHaveValue('As it was');
  await page.locator('#checked').check();
  await page.locator('#color').selectOption('blue');
  await page.locator('#first').fill('What the user says');
  await page.locator('#plain').fill('plainly');
  await page.locator('#area').fill('wide');
  await page.locator('#open').click();
  await page.locator('#send').click();
  await expect(page).toHaveURL(net.address + '/open/served');
  await go();
  await expect(page.locator('main')).not.toContainText('Only the document has it');
  await expect(page.locator('main > :first-child')).toHaveText('Only the page has it');
  await expect(page.locator('#words')).toHaveText('one live <three> & four');
  expect(await page.locator('#words').evaluate(element => [element.className, element.hasAttribute('title'), element.childNodes.length])).toEqual(['words', false, 4]);
  await expect(page.locator('#styled')).toHaveCSS('max-width', '250px');
  expect(await page.locator('#styled').evaluate(element => element.style.maxWidth)).toBe('250px');
  await expect(page.locator('#checked')).toBeChecked();
  await expect(page.locator('#marked')).toBeChecked();
  // The click on the field was one on the row as well.
  await expect(page.locator('#log')).toHaveText('row, sent');
  await expect(page.locator('#checks')).toHaveText('true true');
  await expect(page.locator('#color')).toHaveValue('blue');
  await expect(page.locator('#shade')).toHaveValue('green');
  await expect(page.locator('#chosen')).toHaveText('blue green');
  await expect(page.locator('#first')).toHaveValue('What the user says');
  await expect(page.locator('#other')).toHaveValue('As it was');
  await expect(page.locator('#said')).toHaveText('What the user says, As it was');
  await expect(page.locator('#plain')).toHaveValue('plainly');
  await expect(page.locator('#area')).toHaveValue('wide');
  await expect(page.locator('#more')).toHaveAttribute('open', '');
  await page.locator('#shade').selectOption('red');
  await expect(page.locator('#chosen')).toHaveText('blue red');
});

test('a page that has little to show at first waits behind its document', async ({ page, net }) => {
  const { go } = await served(page, net.address + '/open/late');
  await page.locator('#add').click();
  await page.locator('#name').fill('Ada');
  await page.locator('#name').evaluate(field => field.setSelectionRange(1, 1));
  await page.evaluate(() => {
    window.least = Infinity;
    const look = () => { window.least = Math.min(window.least, document.body.innerText.length); requestAnimationFrame(look); };
    look();
  });
  await go();
  await expect(page.locator('#count')).toHaveText('1');
  await expect(page.locator('#greeting')).toHaveText('Hello Ada');
  await expect(page.locator('#count')).toHaveCount(1);
  expect(await page.evaluate(() => [document.activeElement.id, document.activeElement.selectionStart])).toEqual(['name', 1]);
  expect(await page.evaluate(() => window.least)).toBeGreaterThan(600);
  await page.locator('#add').click();
  await expect(page.locator('#count')).toHaveText('2');
});

test('a page that loads something is complete before it takes its document over', async ({ page, net }) => {
  await page.goto(net.address + '/open/loading?millis=400');
  await page.evaluate(() => {
    window.shown = [];
    new MutationObserver(() => window.shown.push(document.querySelector('#found').textContent)).observe(document.body, { subtree: true, childList: true, characterData: true });
  });
  await isState(page, 'connected');
  await expect(page.locator('#found')).toHaveText('Found');
  expect(await page.evaluate(() => window.shown.filter(text => text !== 'Found'))).toEqual([]);
});

test('an island works before the page is there, and what it tells is not lost', async ({ page, net }) => {
  const { go } = await served(page, net.address + '/open/island?key=served');
  const area = page.locator('#note textarea');
  await expect(area).toHaveValue('Hello');
  await expect(page.locator('#note i')).toHaveText('calm');
  await page.evaluate(() => { window.area = document.querySelector('#note textarea'); });
  await area.fill('Hello there');
  await area.press('F4');
  await go();
  await expect(page.locator('#length')).toHaveText('11');
  await expect(page.locator('#log')).toHaveText('{"text":"HELLO THERE"}');
  await expect(area).toHaveValue('Hello there');
  expect(await page.evaluate(() => [window.area.isConnected, document.activeElement === window.area, window.notesLoaded])).toEqual([true, true, 1]);
  await page.locator('#merry').click();
  await expect(page.locator('#note i')).toHaveText('merry');
});

test('the head has what the page wants of it, once, and a link needs no page', async ({ page, net }) => {
  const { answer, go } = await served(page, net.address + '/open/routes/row/7');
  expect(answer.status()).toBe(200);
  await expect(page).toHaveTitle('Row 7');
  await page.locator('#to-list').click();
  await expect(page).toHaveURL(net.address + '/open/routes/list');
  await expect(page).toHaveTitle('List');
  await go();
  const entries = () => page.evaluate(() => [...document.head.querySelectorAll('meta[name=description]')].map(entry => entry.content));
  expect(await entries()).toEqual(['A long list']);
  await expect(page.locator('#row-200')).toHaveCount(1);
  await page.locator('#to-home').click();
  await expect(page.locator('h1')).toHaveText('Home');
  await expect(page).toHaveTitle('Open'); // the application's own
  expect(await entries()).toEqual([]);
  const missing = await page.goto(net.address + '/open/routes/nowhere');
  expect(missing.status()).toBe(404);
});
