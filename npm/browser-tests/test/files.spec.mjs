import { test, expect } from '../strict.mjs';
import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';

// Files there and back over HTTP, while the page goes on (docs/ARCHITECTURE.md 7.5; TestFiles).
const server = 'http://127.0.0.1:4193';
const hash = bytes => createHash('sha256').update(bytes).digest('hex').slice(0, 16);
const file = (name, mimeType, content) => ({ name, mimeType, buffer: Buffer.from(content) });
async function open(page) {
  await page.goto(server + '/open/files');
  await expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-state', 'connected');
}

test('a file that the page makes is saved, and the page stays', async ({ page, browserName }) => {
  await open(page);
  let [download] = await Promise.all([page.waitForEvent('download'), page.locator('#report').click()]);
  // Playwright's WebKit is not Safari: on Windows it knows only the header's name in plain characters, on Linux it has
  // the real one, without spaces.
  expect(browserName === 'webkit' ? ['Bericht M_rz 2026 (1).csv', 'Bericht_März_2026_(1).csv'] : ['Bericht März 2026 (1).csv'])
    .toContain(download.suggestedFilename());
  expect((await readFile(await download.path())).toString()).toBe('Zeile;1\n');
  [download] = await Promise.all([page.waitForEvent('download'), page.locator('#long').click()]);
  expect((await readFile(await download.path())).length).toBe(2200000);
  await expect(page).toHaveURL(server + '/open/files');
  await expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-state', 'connected');
  // One that cannot be written fails as what the user does fails.
  await page.locator('#unwritable').click();
  await expect(page.locator('.scala-ee-remote-notice')).toContainText('That did not work.');
});

test('files that the user chooses come to the page, in their order, and those that do not say why', async ({ page }) => {
  await open(page);
  const large = Buffer.alloc(2500000, 'x');
  await page.locator('#choose').setInputFiles([file('Kunden März.csv', 'text/csv', 'Name;Mail\n'), { name: 'large.txt', mimeType: 'text/plain', buffer: large }]);
  await expect(page.locator('#taken li')).toHaveText([
    `Kunden März.csv text/csv 10 ${hash('Name;Mail\n')}`,
    `large.txt text/plain 2500000 ${hash(large)}`
  ]);
  await expect(page.locator('#steps')).not.toHaveText('0');
  // The same one again.
  await page.locator('#choose').setInputFiles(file('Kunden März.csv', 'text/csv', 'Name;Mail\n'));
  await expect(page.locator('#taken li')).toHaveCount(3);
  await page.locator('#choose').setInputFiles(file('big.txt', 'text/plain', Buffer.alloc(3000001)));
  await expect(page.locator('#status')).toHaveText('TooLarge(big.txt,3000000)');
  await page.locator('#choose').setInputFiles([file('photo.png', 'image/png', 'no'), file('last.txt', 'text/plain', 'yes')]);
  await expect(page.locator('#taken li').nth(3)).toContainText('last.txt');
  await page.locator('#choose').setInputFiles(file('fail.txt', 'text/plain', 'no'));
  await expect(page.locator('.scala-ee-remote-notice')).toContainText('That did not work.');
});

test('a file that does not reach the server says so', async ({ page, context }) => {
  await open(page);
  await context.route('**/_remote/open/upload/**', route => route.abort());
  await page.locator('#choose').setInputFiles(file('a.txt', 'text/plain', 'a'));
  await expect(page.locator('.scala-ee-remote-notice')).toContainText('That did not work.');
  await context.unroute('**/_remote/open/upload/**');
  await page.locator('#choose').setInputFiles(file('a.txt', 'text/plain', 'a'));
  await expect(page.locator('#taken li')).toHaveCount(1);
});
