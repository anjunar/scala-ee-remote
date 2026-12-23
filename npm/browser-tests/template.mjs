import { spawn, execSync } from 'node:child_process';
import { cpSync, mkdirSync, rmSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { chromium } from '@playwright/test';

// The template as somebody gets it: a copy, its test, `sbt run`, a browser. Before: sbt publishAllLocal. node template.mjs
const root = fileURLToPath(new URL('../..', import.meta.url));
const copy = `${root}target/template-run`;
rmSync(copy, { recursive: true, force: true });
mkdirSync(copy, { recursive: true });
cpSync(`${root}template`, copy, { recursive: true, filter: from => !/[\\/]target$/.test(from) });
const port = 4194;
let sbt;
const start = () => new Promise((resolve, reject) => {
  sbt = spawn('sbt --server --no-colors run', { cwd: copy, shell: true, env: { ...process.env, PORT: String(port) }, stdio: ['ignore', 'pipe', 'inherit'] });
  sbt.stdout.on('data', data => { process.stdout.write(data); if (String(data).includes('The counter is at')) resolve(); });
  sbt.on('exit', code => reject(new Error(`sbt ended with ${code}.`)));
});
const stop = () => {
  if (!sbt) return;
  if (process.platform === 'win32') execSync(`taskkill /pid ${sbt.pid} /t /f`, { stdio: 'ignore' });
  else sbt.kill();
};
let browser;
try {
  // Its own test, without a browser. sbt ends with 0 on Windows whatever happened.
  const tested = execSync('sbt --server --no-colors testFull', { cwd: copy, encoding: 'utf8', stdio: ['ignore', 'pipe', 'inherit'] });
  if (!/failed 0, errors 0, passed 1\b/.test(tested)) throw new Error(tested);
  console.log('Its test passes.');
  await start();
  browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 640, height: 480 } });
  const errors = [];
  page.on('console', message => { if (message.type() === 'error') errors.push(message.text()); });
  await page.goto(`http://127.0.0.1:${port}/`);
  for (let click = 1; click <= 3; click++) await page.getByRole('button', { name: 'One more' }).click();
  await page.getByText('3', { exact: true }).waitFor();
  await page.screenshot({ path: `${root}target/template.png` });
  // The server is gone, and comes back: the page is still where it was.
  await page.waitForTimeout(1000);
  stop();
  await start();
  // Until it is back, the page says so, and a click does nothing.
  await page.locator('[data-remote-state=connected]').waitFor({ timeout: 60_000 });
  await page.getByRole('button', { name: 'One more' }).click();
  await page.getByText('4', { exact: true }).waitFor();
  await page.getByRole('button', { name: 'From the beginning' }).click();
  await page.getByText('0', { exact: true }).waitFor();
  // What a browser says by itself while the server is away.
  const unexpected = errors.filter(error => !/WebSocket|ERR_CONNECTION|Failed to load resource/.test(error));
  if (unexpected.length) throw new Error(unexpected.join('\n'));
  console.log('The template runs.');
} finally {
  await browser?.close();
  stop();
}
