import { test, expect } from '@playwright/test';
import { spawn } from 'node:child_process';
import { readFile } from 'node:fs/promises';

// An application on a server of its own (`sample`), with a sign-in, sessions and CDI (ARCHITECTURE 16.9): the first answer,
// the connection and the page are those that users get. `sbt sample/sampleClasspath` writes what the server is started with.

const java = process.env.JAVA_HOME ? `${process.env.JAVA_HOME}/bin/java` : 'java';

/** Starts the office at `port`, 0 being a free one, and answers once it is open. */
const start = async (port = 0) => {
  const classpath = await readFile(new URL('../../../target/sample.classpath', import.meta.url), 'utf8');
  const server = spawn(java, [`-Doffice.port=${port}`, '-cp', classpath, 'com.anjunar.scalaee.ui.remote.sample.Server'], { stdio: ['pipe', 'pipe', 'inherit'] });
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
  page.on('websocket', socket => { sockets.push(socket); });
  await page.clock.install();
  await signIn(page, 'ada');
  const before = await visit(page);
  await page.fill('[name=line]', 'half a li');
  await page.evaluate(() => {
    window.states = [];
    new MutationObserver(() => states.push(document.documentElement.getAttribute('data-ui-remote')))
      .observe(document.documentElement, { attributes: true, attributeFilter: ['data-ui-remote'] });
  });
  const wait = async minutes => { for (let i = 0; i < minutes * 3; i++) { await page.clock.runFor(20000); await visit(page); } };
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
