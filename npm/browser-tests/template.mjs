import { spawn, execSync } from 'node:child_process';
import { cpSync, mkdirSync, rmSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { chromium } from '@playwright/test';

// The template as somebody gets it: a copy, `sbt run`, a browser. Before: sbt publishAllLocal. node template.mjs
const root = fileURLToPath(new URL('../..', import.meta.url));
const copy = `${root}target/template-run`;
rmSync(copy, { recursive: true, force: true });
mkdirSync(copy, { recursive: true });
cpSync(`${root}template`, copy, { recursive: true, filter: from => !/[\\/]target$/.test(from) });
const port = 4194;
const sbt = spawn('sbt --server --no-colors run', { cwd: copy, shell: true, env: { ...process.env, PORT: String(port) }, stdio: ['ignore', 'pipe', 'inherit'] });
let browser;
try {
  await new Promise((resolve, reject) => {
    sbt.stdout.on('data', data => { process.stdout.write(data); if (String(data).includes('The counter is at')) resolve(); });
    sbt.on('exit', code => reject(new Error(`sbt ended with ${code}.`)));
  });
  browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 640, height: 480 } });
  const errors = [];
  page.on('console', message => { if (message.type() === 'error') errors.push(message.text()); });
  await page.goto(`http://127.0.0.1:${port}/`);
  for (let click = 1; click <= 3; click++) await page.getByRole('button', { name: 'One more' }).click();
  await page.getByText('3', { exact: true }).waitFor();
  await page.screenshot({ path: `${root}target/template.png` });
  await page.getByRole('button', { name: 'From the beginning' }).click();
  await page.getByText('0', { exact: true }).waitFor();
  if (errors.length) throw new Error(errors.join('\n'));
  console.log('The template runs.');
} finally {
  await browser?.close();
  if (process.platform === 'win32') execSync(`taskkill /pid ${sbt.pid} /t /f`, { stdio: 'ignore' });
  else sbt.kill();
}
