import { test, expect } from '@playwright/test';
import { spawn } from 'node:child_process';
import { readFile } from 'node:fs/promises';

// An application on a server of its own (`sample`), with a sign-in, sessions and CDI (ARCHITECTURE 16.9): the first answer,
// the connection and the page are those that users get. `sbt sample/sampleClasspath` writes what the server is started with.

const java = process.env.JAVA_HOME ? `${process.env.JAVA_HOME}/bin/java` : 'java';

/** Starts the office at `port`, 0 being a free one, and answers once it is open. */
const start = async (port = 0, ...options) => {
  const classpath = await readFile(new URL('../../../target/sample.classpath', import.meta.url), 'utf8');
  const server = spawn(java, [`-Doffice.port=${port}`, ...options, '-cp', classpath, 'com.anjunar.scalaee.ui.remote.sample.Server'], { stdio: ['pipe', 'pipe', 'inherit'] });
  const over = new Promise(resolve => server.once('exit', resolve));
  const address = await new Promise((resolve, reject) => {
    let output = '';
    server.stdout.on('data', text => {
      output += text;
      const open = output.match(/open: (\S+)/);
      if (open) resolve(open[1]);
    });
    over.then(code => reject(new Error(`The server ended with ${code}: ${output}`)));
  });
  // It runs until its input ends.
  return { address, port: new URL(address).port, stop: () => { server.stdin.end(); return over; } };
};

let office;
test.beforeAll(async () => { office = await start(); });
test.afterAll(async () => { await office?.stop(); });

const connected = page => page.waitForSelector('html[data-ui-remote=connected]');
const signIn = async (page, user, address = office.address) => {
  await page.goto(address);
  await page.fill('[name=user]', user);
  await page.click('button');
  await connected(page);
};
const press = (page, name) => page.getByRole('button', { name, exact: true }).click();
const visit = async page => (await page.locator('#who').textContent()).match(/visit (\d+)/)[1];

test.beforeEach(async ({ page }) => {
  page.failures = [];
  page.on('pageerror', error => page.failures.push(String(error)));
});
test.afterEach(async ({ page }) => expect(page.failures).toEqual([]));

test('a page of the application works on the server, from the request to the form that is saved', async ({ page }) => {
  await signIn(page, 'ada');
  await expect(page.locator('#who')).toContainText('ada at /, visit');
  const before = await visit(page);
  await page.getByText('New customer', { exact: true }).click();
  await expect(page.locator('h1')).toHaveText('New customer');
  await press(page, 'Save');
  await expect(page.getByText('A customer has a name.')).toBeVisible();
  await page.fill('[name=name]', 'Joan');
  await press(page, 'Save');
  await expect(page.locator('#customers')).toContainText('Joan');
  await expect(page).toHaveURL(`${office.address}/`);
  await page.goBack();
  await expect(page.locator('h1')).toHaveText('New customer');
  expect(await visit(page)).toBe(before);
});

test('an island is filled by its program, in a page that is loaded and in one that is gone to', async ({ page }) => {
  await signIn(page, 'ada');
  await page.goto(`${office.address}/new`);
  await connected(page);
  await page.fill('[name=name]', 'Lise');
  await page.getByLabel('3 of 5 stars').click();
  await press(page, 'Save');
  await expect(page.locator('#customers')).toContainText('Lise ★★★');
  await expect(page.locator('script[type=module]')).toHaveCount(0);
  await page.getByText('Lise', { exact: true }).click();
  await expect(page.locator('office-stars')).toHaveText('★★★☆☆');
  await page.getByLabel('5 of 5 stars').click();
  // The page that is made for the reload has it, and the island gets it from there.
  await expect.poll(() => kept(page)).not.toBeNull();
  await page.reload();
  await connected(page);
  await expect(page.locator('office-stars')).toHaveText('★★★★★');
  await press(page, 'Save');
  await expect(page.locator('#customers')).toContainText('Lise ★★★★★');
});

test('a text that is longer than a message of the WebSocket may be comes whole', async ({ page }) => {
  await signIn(page, 'ada');
  const before = await visit(page);
  await page.fill('[name=line]', 'ö'.repeat(150000));
  await press(page, 'Note');
  await expect.poll(() => page.locator('#notepad li').evaluate(line => line.textContent.length)).toBe(150000);
  expect(await visit(page)).toBe(before);
});

test('the pages of a browser share its session, in a timer as well', async ({ page, context }) => {
  await signIn(page, 'ada');
  const beside = await context.newPage();
  await beside.goto(office.address);
  await connected(beside);
  await page.fill('[name=line]', 'tea');
  await press(page, 'Note');
  await expect(page.locator('#notepad li')).toHaveText(['tea']);
  await beside.fill('[name=line]', 'milk');
  await press(beside, 'Note in a second');
  await expect(beside.locator('#notepad li')).toHaveText(['tea', 'milk']);
});

test('who signs out is signed out in every window, and nobody else is', async ({ page, context, browser }) => {
  await signIn(page, 'ada');
  const beside = await context.newPage();
  await beside.goto(`${office.address}/new`);
  await connected(beside);
  const another = await (await browser.newContext()).newPage();
  await signIn(another, 'grace');

  await press(page, 'Sign out');
  await expect(page.locator('[name=user]')).toBeVisible();
  await expect(beside.locator('[name=user]')).toBeVisible();
  await expect(page.locator('#who')).toHaveCount(0);
  await another.fill('[name=line]', 'still here');
  await press(another, 'Note');
  await expect(another.locator('#notepad li')).toHaveText(['still here']);
  await another.context().close();
});

test('while the user does something the browser comes anew, and nothing is seen of it', async ({ page }) => {
  const sockets = [];
  let heard = 0;
  page.on('websocket', socket => {
    sockets.push(socket);
    socket.on('framereceived', () => { heard += 1; });
  });
  await page.clock.install();
  await signIn(page, 'ada');
  const before = await visit(page);
  await page.fill('[name=line]', 'half a li');
  await page.evaluate(() => {
    window.states = [];
    new MutationObserver(() => states.push(document.documentElement.getAttribute('data-ui-remote')))
      .observe(document.documentElement, { attributes: true, attributeFilter: ['data-ui-remote'] });
  });
  // The browser asks every 20 seconds whether the server is there. That answers in time of its own, and not of the clock's.
  const wait = async minutes => {
    for (let i = 0; i < minutes * 3; i++) {
      const before = heard;
      await page.clock.runFor(20000);
      await expect.poll(() => heard, { intervals: [5, 10, 20, 50] }).toBeGreaterThan(before);
    }
  };
  // Of one who does nothing the session may end.
  await wait(6);
  expect(sockets.length).toBe(1);
  await page.locator('[name=line]').press('n');
  await wait(1);
  await expect.poll(() => sockets.map(socket => socket.isClosed())).toEqual([true, false]);
  await wait(6);
  expect(sockets.length).toBe(2);
  expect(await page.evaluate(() => states.filter(state => state !== 'connected'))).toEqual([]);
  expect(await visit(page)).toBe(before);
  await page.locator('[name=line]').press('e');
  await press(page, 'Note');
  await expect(page.locator('#notepad li')).toHaveText(['half a line']);
});

const file = (name, text, mimeType = 'text/csv') => ({ name, mimeType, buffer: Buffer.from(text) });
const upload = page => page.locator('input[type=file]');

test('a file goes to the user and comes from there, while the page stays as it is', async ({ page }) => {
  await signIn(page, 'ada');
  const before = await visit(page);
  await upload(page).setInputFiles(file('more – ä.csv', 'Käthe;kaethe@example.org\nEmmy;emmy@example.org'));
  await expect(page.locator('#customers')).toContainText('Käthe');
  await expect(upload(page)).toHaveValue('');
  // The same one once more.
  await upload(page).setInputFiles(file('more – ä.csv', 'Hedy'));
  await expect(page.locator('#customers')).toContainText('Hedy');

  const [download] = await Promise.all([page.waitForEvent('download'), press(page, 'Export')]);
  expect(download.suggestedFilename()).toBe('customers.csv');
  expect(await readFile(await download.path(), 'utf8')).toContain('Käthe;kaethe@example.org\n');
  expect(await visit(page)).toBe(before);
  await expect(page.locator('html')).toHaveAttribute('data-ui-remote', 'connected');
});

test('a file that does not come is told', async ({ page }) => {
  await signIn(page, 'ada');
  await upload(page).setInputFiles(file('picture.png', '...', 'image/png'));
  await expect(page.locator('#upload')).toHaveText('picture.png is no CSV file.');
  await upload(page).setInputFiles(file('much.csv', 'x'.repeat(3_000_000)));
  await expect(page.locator('#upload')).toHaveText('much.csv is too large.');
  await page.route('**/files/*', route => route.abort());
  await upload(page).setInputFiles(file('on its – way.csv', 'Nobody'));
  await expect(page.locator('#upload')).toHaveText('on its – way.csv has not come.');
  await page.unroute('**/files/*');
  await upload(page).setInputFiles(file('new.csv', 'Lise'));
  await expect(page.locator('#customers')).toContainText('Lise');
  await expect(page.locator('#upload')).toHaveText('');
});

test('a file that is chosen before the page is connected is sent then', async ({ page }) => {
  await signIn(page, 'ada');
  let release;
  const chosen = new Promise(resolve => { release = resolve; });
  await page.route('**/*.js', async route => { await chosen; await route.continue(); });
  await page.reload({ waitUntil: 'commit' });
  await upload(page).setInputFiles(file('early.csv', 'Rosalind'));
  release();
  await connected(page);
  await expect(page.locator('#customers')).toContainText('Rosalind');
});

// What the page has the browser keep for the next one.
const kept = page => page.evaluate(() => sessionStorage.getItem('ui-remote-state'));

test('what was entered and not saved is there after a reload, and only its user can read it', async ({ page }) => {
  await signIn(page, 'ada');
  await page.goto(`${office.address}/customers/2`);
  await connected(page);
  await page.fill('[name=name]', 'Grace Brewster');
  await expect.poll(() => kept(page)).not.toBeNull();
  const before = await kept(page);
  await page.fill('[name=mail]', 'gb@example.org');
  await expect.poll(() => kept(page)).not.toBe(before);
  await page.reload();
  await connected(page);
  await expect(page.locator('[name=name]')).toHaveValue('Grace Brewster');
  await expect(page.locator('[name=mail]')).toHaveValue('gb@example.org');
  await expect(page.locator('.ui-form-notice')).toContainText('What you entered and had not saved is back.');
  expect(await kept(page)).toMatch(/^[A-Za-z0-9+/=]{100,}$/);
  await press(page, 'Discard');
  await expect(page.locator('[name=name]')).toHaveValue('Grace');
  await expect.poll(() => kept(page)).toBeNull();
});

test('what was entered outlives a restart of the server, and signing in again', async ({ page }) => {
  const own = await start();
  await signIn(page, 'ada', own.address);
  await page.goto(`${own.address}/customers/1`);
  await connected(page);
  await page.fill('[name=name]', 'Augusta Ada');
  await expect.poll(() => kept(page)).not.toBeNull();
  // Sooner than the page would tell of it: it does so when it ends.
  await page.fill('[name=mail]', 'king@example.org');
  await expect(page.locator('.dirty').getByText('Mail')).toBeVisible();
  await own.stop();
  await page.waitForSelector('html[data-ui-remote=lost]');
  await expect(page.locator('[name=name]')).toHaveValue('Augusta Ada');
  const next = await start(own.port);
  try {
    await expect(page.locator('[name=user]')).toBeVisible({ timeout: 15000 });
    await signIn(page, 'ada', own.address);
    await page.goto(`${own.address}/customers/1`);
    await connected(page);
    await expect(page.locator('[name=name]')).toHaveValue('Augusta Ada');
    await expect(page.locator('[name=mail]')).toHaveValue('king@example.org');
    await press(page, 'Save');
    await expect(page.locator('#customers')).toContainText('Augusta Ada');
  } finally { await next.stop(); }
});

test('a page for everybody has no connection until its user is there, and their first click counts', async ({ page }) => {
  const sockets = [];
  page.on('websocket', socket => sockets.push(socket.url()));
  await page.goto(`${office.address}/welcome`);
  await page.waitForSelector('html[data-ui-remote=parked]');
  await expect(page.locator('h1')).toHaveText('The office');
  await page.waitForTimeout(300);
  expect(sockets).toEqual([]);
  await page.fill('[name=name]', 'Edith');
  await press(page, 'Call me');
  await expect(page.locator('#answer')).toHaveText('We will call you, Edith.');
  expect(sockets.length).toBe(1);
  // It is as fast as any other page of its kind: the click alone is enough.
  await page.goto(`${office.address}/welcome?again`);
  await page.waitForSelector('html[data-ui-remote=parked]');
  await press(page, 'Call me');
  await expect(page.locator('#answer')).toHaveText('Who are you?');
});

test('a browser that the server knows no more shows what the server answers now', async ({ page }) => {
  const own = await start();
  await signIn(page, 'ada', own.address);
  await own.stop();
  await page.waitForSelector('html[data-ui-remote=lost]');
  await expect(page.locator('#who')).toBeVisible();
  // The new one has no sessions: it refuses the connection, and asks for the name.
  const next = await start(own.port);
  try { await expect(page.locator('[name=user]')).toBeVisible({ timeout: 15000 }); } finally { await next.stop(); }
});

test('a chart follows what is sold in another browser', async ({ page, browser }) => {
  await signIn(page, 'ada');
  await page.getByRole('link', { name: 'Sales' }).click();
  const last = page.locator('.ui-chart-slot').last();
  const sold = async () => Number((await last.getAttribute('aria-label')).match(/Sold (\d+)/)[1]);
  await expect(last).toHaveAttribute('aria-label', /^Q4: Sold \d+, Planned 70$/);
  const before = await sold();
  const context = await browser.newContext();
  const other = await context.newPage();
  await signIn(other, 'grace');
  await other.goto(`${office.address}/sales`);
  await connected(other);
  await press(other, 'Sell one');
  await press(other, 'Sell one');
  await expect.poll(sold).toBeGreaterThanOrEqual(before + 2);
  expect(await page.evaluate(() => [...document.querySelectorAll('.ui-chart rect')].every(bar => bar instanceof SVGRectElement))).toBe(true);
  await context.close();
});

test('a customer opens in a window over the table, and both are moved with the mouse', async ({ page }) => {
  await signIn(page, 'ada');
  await page.getByRole('link', { name: 'Table' }).click();
  const at = async locator => { const box = await locator.boundingBox(); return { ...box, x: Math.round(box.x), y: Math.round(box.y), width: Math.round(box.width) }; };
  const drag = async (locator, right, down) => {
    const box = await at(locator);
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width / 2 + right, box.y + box.height / 2 + down, { steps: 5 });
    await page.mouse.up();
  };
  const mail = page.getByRole('columnheader', { name: 'Mail' });
  const { width } = await at(mail);
  await drag(mail.locator('[data-ui-column]'), 60, 0);
  await expect.poll(async () => (await at(mail)).width).toBe(width + 60);

  await page.getByRole('gridcell', { name: 'Grace', exact: true }).dblclick();
  const window = page.locator('.ui-window');
  await expect(window).toBeVisible();
  const before = await at(window);
  await drag(window.locator('.ui-window__title'), 90, 70);
  await expect.poll(async () => { const { x, y } = await at(window); return [x - before.x, y - before.y]; }).toEqual([90, 70]);

  // It is the page's own form, wherever its window is.
  await window.locator('[name=mail]').fill('hopper@example.org');
  await window.getByRole('button', { name: 'Save' }).click();
  await expect(window).toHaveCount(0);
  await expect(page.getByRole('gridcell', { name: 'hopper@example.org' })).toBeVisible();
});
