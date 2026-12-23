import { test, expect } from '../strict.mjs';

// The address, the history, scrolling and the head of a page on the server (docs/ARCHITECTURE.md 6.6; TestRoutes), with
// the window to itself and within an application of the browser's that has a router (Shell).
const server = 'http://127.0.0.1:4193';
const heading = (page, text) => expect(page.locator('h1')).toHaveText(text);
const scrolled = page => page.evaluate(() => Math.round(scrollY));
async function open(page, path) {
  await page.goto(server + path);
  await expect(page.locator('[data-remote-state]')).toHaveAttribute('data-remote-state', 'connected');
}

test('a link takes the address, the title and the head along', async ({ page }) => {
  await open(page, '/open/routes');
  await heading(page, 'Home');
  await expect(page).toHaveTitle('Open');
  await page.locator('#to-list').click();
  await heading(page, 'List');
  await expect(page).toHaveURL(server + '/open/routes/list');
  await expect(page).toHaveTitle('List');
  await expect(page.locator('meta[name=description]')).toHaveAttribute('content', 'A long list');
  await page.locator('#to-home').click();
  await heading(page, 'Home');
  await expect(page).toHaveTitle('Open');
  await expect(page.locator('meta[name=description]')).toHaveCount(0);
  // A document of the address shows the same.
  await open(page, '/open/routes/row/12?sort=name');
  await heading(page, 'Row 12');
  await expect(page.locator('#address')).toHaveText('/open/routes/row/12?sort=name');
});

test('Back and Forward go where the user was, and to where it was scrolled', async ({ page }) => {
  await open(page, '/open/routes');
  await page.locator('#to-list').click();
  await expect(page.locator('#row-150')).toBeVisible();
  await page.locator('#row-150').scrollIntoViewIfNeeded();
  const before = await scrolled(page);
  expect(before).toBeGreaterThan(1000);
  await page.locator('#row-150').click();
  await heading(page, 'Row 150');
  await expect.poll(() => scrolled(page)).toBe(0);
  await page.goBack();
  await heading(page, 'List');
  // The list comes a moment later.
  await expect.poll(() => scrolled(page)).toBe(before);
  await page.goForward();
  await heading(page, 'Row 150');
  await page.goBack();
  await expect.poll(() => scrolled(page)).toBe(before);
  // A document that is loaded again is where it was.
  await page.reload();
  await heading(page, 'List');
  await expect.poll(() => scrolled(page)).toBe(before);
  await page.goBack();
  await heading(page, 'Home');
  expect(page.url()).toBe(server + '/open/routes');
});

test('a click that has no answer yet and a way back: the user is where he went last', async ({ page }) => {
  await open(page, '/open/routes/row/1');
  await page.locator('#to-list').click();
  await heading(page, 'List');
  await page.evaluate(() => { document.getElementById('to-home').click(); history.back(); });
  await heading(page, 'Row 1');
  await page.waitForTimeout(300);
  await heading(page, 'Row 1');
  await expect(page).toHaveURL(server + '/open/routes/row/1');
  await expect(page.locator('#address')).toHaveText('/open/routes/row/1');
});

test('a place of a page is one, whether the page or the browser goes there', async ({ page }) => {
  await open(page, '/open/routes/row/1');
  await page.locator('#to-end').click();
  await heading(page, 'List');
  await expect(page).toHaveURL(server + '/open/routes/list#end');
  await page.locator('#plain').click();
  await expect(page).toHaveURL(server + '/open/routes/list#here');
  await expect(page.locator('#address')).toHaveText('/open/routes/list#here');
  await page.goBack();
  await expect(page.locator('#address')).toHaveText('/open/routes/list#end');
  await page.goBack();
  await heading(page, 'Row 1');
});

test('what the page does by itself is in the history as it means it', async ({ page }) => {
  await open(page, '/open/routes');
  // A page that forwards leaves no entry.
  await page.locator('#to-old').click();
  await heading(page, 'Row 7');
  await page.goBack();
  await heading(page, 'Home');
  await page.goForward();
  await heading(page, 'Row 7');
  // So does a form that goes elsewhere when it is sent.
  await page.locator('#name').fill('Ada');
  await page.locator('#name').press('Enter');
  await heading(page, 'List');
  await page.goBack();
  await heading(page, 'Home');
  await page.locator('#to-missing').click();
  await expect(page.locator('#address')).toHaveText('/open/routes/missing');
  await page.goBack();
  await heading(page, 'Home');
});

for (const [where, base] of [['in its own window', '/open/routes'], ['within an application of the browser\'s', '/shell/routes']])
  test(`a page that is done gives way to the list it was opened from, as that was: ${where}`, async ({ page }) => {
    await open(page, base + '/list?q=ada');
    await expect(page.locator('#row-150')).toBeVisible();
    await page.locator('#row-150').scrollIntoViewIfNeeded();
    const before = await scrolled(page);
    expect(before).toBeGreaterThan(1000);
    await page.locator('#row-150').click();
    await heading(page, 'Row 150');
    await expect.poll(() => scrolled(page)).toBe(0);
    // Twice, as an impatient user does it.
    await page.evaluate(() => { document.getElementById('done').click(); document.getElementById('done').click(); });
    await heading(page, 'List');
    await expect(page).toHaveURL(server + base + '/list?q=ada');
    await expect(page.locator('#address')).toHaveText(base + '/list?q=ada');
    await expect.poll(() => scrolled(page)).toBe(before);
    // It is still the entry after the list, and a document that is loaded again knows where it came from.
    await page.goForward();
    await heading(page, 'Row 150');
    await page.reload();
    await heading(page, 'Row 150');
    await page.locator('#done').click();
    await heading(page, 'List');
    await expect.poll(() => scrolled(page)).toBe(before);
    // A bookmark was opened from nowhere.
    await open(page, base + '/row/5');
    await heading(page, 'Row 5');
    await page.locator('#done').click();
    await heading(page, 'List');
    await expect(page).toHaveURL(server + base + '/list');
    await expect(page.locator('#address')).toHaveText(base + '/list');
  });

for (const [where, base] of [['in its own window', '/open/routes'], ['within an application of the browser\'s', '/shell/routes']])
  test(`who goes back and at once forward again finds the list as it was: ${where}`, async ({ page }) => {
    await open(page, base + '/list');
    await page.locator('#row-150').scrollIntoViewIfNeeded();
    const before = await scrolled(page);
    expect(before).toBeGreaterThan(1000);
    await page.locator('#row-150').click();
    await heading(page, 'Row 150');
    // Faster than the browser tells of its scrolling, and once before the list is there.
    await page.evaluate(async () => {
      const until = is => new Promise(done => { const look = () => is() ? done() : setTimeout(look); look(); });
      const shows = text => document.querySelector('h1').textContent === text;
      for (let round = 0; round < 5; round++) {
        history.back();
        await until(() => shows('List') && scrollY > 1000);
        history.forward();
        await until(() => shows('Row 150'));
      }
      history.back();
      await until(() => location.pathname.endsWith('/list'));
      history.forward();
      await until(() => location.pathname.endsWith('/150'));
    });
    await heading(page, 'Row 150');
    await page.goBack();
    await heading(page, 'List');
    await expect.poll(() => scrolled(page)).toBe(before);
  });

test('an application whose content scrolls and not the window', async ({ page }) => {
  await open(page, '/shell/routes/list');
  await page.locator('#shell-content').evaluate(content => { content.style.height = '300px'; content.style.overflow = 'auto'; });
  const inner = () => page.evaluate(() => Math.round(document.getElementById('shell-content').scrollTop));
  await page.locator('#row-150').scrollIntoViewIfNeeded();
  const before = await inner();
  expect(before).toBeGreaterThan(1000);
  await page.locator('#row-150').click();
  await heading(page, 'Row 150');
  await page.locator('#done').click();
  await heading(page, 'List');
  await expect.poll(inner).toBe(before);
});

test('a window of the page\'s, with a form', async ({ page }) => {
  await open(page, '/open/routes/windows');
  await page.locator('#open').click();
  const window = page.locator('.ui-window');
  await expect(window).toHaveCount(1);
  await expect(window.locator('.ui-window__title')).toHaveText('A window');
  await expect(page.locator('.scalajs-ui-viewport-notification-host')).toContainText('Opened');
  await expect(window).toHaveCSS('width', '400px');
  await page.locator('#window-name').fill('Ada');
  await page.locator('#window-name').press('Enter');
  await expect(page.locator('#saved')).toHaveText('Ada');
  await expect(window).toHaveCount(0);
  // Its own button closes it as well.
  await page.locator('#open').click();
  await window.getByRole('button', { name: 'close' }).click();
  await expect(window).toHaveCount(0);
});

test('a route that lasts keeps its page', async ({ page }) => {
  await open(page, '/open/routes/steps/one');
  await heading(page, '/open/routes/steps/one');
  await page.locator('#more').click();
  await page.locator('#more').click();
  await page.locator('#next').click();
  await heading(page, '/open/routes/steps/two?after=2');
  await expect(page).toHaveURL(server + '/open/routes/steps/two?after=2');
  await expect(page.locator('#kept')).toHaveText('2');
  await page.goBack();
  await heading(page, '/open/routes/steps/one');
  await expect(page.locator('#kept')).toHaveText('2');
});

test('another document and back again', async ({ page }) => {
  await open(page, '/open/routes');
  await page.locator('#to-list').click();
  await heading(page, 'List');
  await page.locator('#out').click();
  await expect(page).toHaveURL(server + '/count');
  // A browser may have kept the document, which is no loading that Playwright waits for.
  const back = () => page.evaluate(() => { setTimeout(() => history.back(), 0); });
  await back();
  await heading(page, 'List');
  await back();
  await heading(page, 'Home');
});

test('within an application of the browser\'s: one address, two routers, and no page built twice', async ({ page }) => {
  await page.goto(server + '/shell');
  await expect(page.locator('#here')).toHaveText('Shell home');
  await expect(page).toHaveTitle('Shell home');
  await page.locator('#shell-list').click();
  await heading(page, 'List');
  await expect(page).toHaveTitle('List');
  await expect(page.locator('#shell-shown')).toHaveText('1');
  // The page goes, and the application's router with it.
  await page.locator('#row-3').click();
  await heading(page, 'Row 3');
  await expect(page.locator('#shell-address')).toHaveText('/shell/routes/row/3');
  await expect(page).toHaveURL(server + '/shell/routes/row/3');
  await expect(page).toHaveTitle('Row 3');
  // Back and Forward are the application's, and the page follows.
  await page.goBack();
  await heading(page, 'List');
  await page.goForward();
  await heading(page, 'Row 3');
  // So are the application's own links.
  await page.locator('#shell-list').click();
  await heading(page, 'List');
  await expect(page.locator('#address')).toHaveText('/shell/routes/list');
  await expect(page.locator('#shell-shown')).toHaveText('1');
  // What the page replaces is no entry.
  await page.locator('#shell-row').click();
  await heading(page, 'Row 3');
  await page.locator('#save').click();
  await heading(page, 'List');
  await page.goBack();
  await expect(page.locator('#shell-address')).toHaveText('/shell/routes/list');
  await expect(page.locator('#shell-shown')).toHaveText('1');
  // Out of it: the page ends, and its title with it.
  await page.locator('#shell-other').click();
  await expect(page.locator('#here')).toHaveText('Other');
  await expect(page).toHaveTitle('Shell other');
  await expect(page.locator('[data-remote-state]')).toHaveCount(0);
  await page.goBack();
  await heading(page, 'List');
  await expect(page.locator('#shell-shown')).toHaveText('2');
  // A bookmark.
  await page.goto(server + '/shell/routes/row/9');
  await heading(page, 'Row 9');
});
