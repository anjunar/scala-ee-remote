import { spawn, execSync } from 'node:child_process';
import { cpSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { chromium } from '@playwright/test';

// `sbt dev` with a page on the server: a form is half filled in, the code changes, and the form is there as it was, with the
// change. In a copy of the template with a page of its own. Before: sbt publishAllLocal. node dev.mjs
const root = fileURLToPath(new URL('../..', import.meta.url));
const copy = `${root}target/dev-run`;
rmSync(copy, { recursive: true, force: true });
mkdirSync(copy, { recursive: true });
cpSync(`${root}template`, copy, { recursive: true, filter: from => !/[\\/]target$/.test(from) });
cpSync(fileURLToPath(new URL('dev', import.meta.url)), `${copy}/src/main/scala/counter`, { recursive: true });
const source = name => `${copy}/src/main/scala/counter/${name}`;
const change = (name, from, to) => {
  const text = readFileSync(source(name), 'utf8');
  if (!text.includes(from)) throw new Error(`${name} has no '${from}'.`);
  writeFileSync(source(name), text.replace(from, to));
};
change('Server.scala', '_ => new Counter', '_ => new Booking');
// Its model is described by Scala EE Reflection, which the template has no use for.
change('../../../../project/plugins.sbt', '// `sbt dev`', 'addSbtPlugin("com.anjunar" % "sbt-scala-ee-reflection" % "1.1.0")\n// `sbt dev`');
change('../../../../build.sbt', 'ScalaEeRemotePlugin)', 'ScalaEeRemotePlugin, ScalaEeReflectionPlugin)');
change('../../../../build.sbt', 'libraryDependencies ++= Seq(', 'libraryDependencies ++= Seq(\n      "com.anjunar" %% "scala-ee-ui-browser-forms" % "1.3.0-SNAPSHOT",');
rmSync(`${copy}/src/test`, { recursive: true });

const port = 4195;
const sbt = spawn(`sbt --server --no-colors "set devPort := ${port}; dev"`, { cwd: copy, shell: true, stdio: ['ignore', 'pipe', 'inherit'] });
const listening = new Promise((resolve, reject) => {
  sbt.stdout.on('data', data => { process.stdout.write(data); if (String(data).includes('The counter is at')) resolve(); });
  sbt.on('exit', code => reject(new Error(`sbt ended with ${code}.`)));
  setTimeout(() => reject(new Error('The server has not started.')), 90_000).unref();
});
listening.catch(() => {});
let browser;
try {
  await listening;
  browser = await chromium.launch();
  const page = await browser.newPage();
  await page.goto(`http://localhost:${port}/`);
  await page.getByRole('heading', { name: 'Booking' }).waitFor();
  await page.getByPlaceholder('Guest').fill('Ada Lovelace');
  await page.getByPlaceholder('Wishes').fill('A quiet room\nand a desk');
  await page.getByRole('button', { name: 'Another night' }).click();
  await page.getByText('Nights: 2').waitFor();
  await page.getByPlaceholder('Wishes').press('End');
  // Before the server has been told of it for long.
  await page.getByPlaceholder('Wishes').pressSequentially(', please');

  const began = Date.now();
  change('Booking.scala', 'text("Booking")', 'text("Book a room")');
  await page.getByRole('heading', { name: 'Book a room' }).waitFor({ timeout: 90_000 });
  console.log(`\nThe change was there after ${((Date.now() - began) / 1000).toFixed(1)} s.`);
  const has = async (label, value) => {
    await page.waitForFunction(([label, value]) => document.querySelector(`[placeholder="${label}"]`)?.value === value, [label, value], { timeout: 5000 })
      .catch(async () => { throw new Error(`'${label}' has '${await page.getByPlaceholder(label).inputValue()}' and not '${value}'.`); });
  };
  await has('Guest', 'Ada Lovelace');
  await has('Wishes', 'A quiet room\nand a desk, please');
  await page.getByText('Nights: 2').waitFor();

  // What the compiler lets through and a server must not have is shown over the page.
  change('Booking.scala', 'final class BookingForm', 'object Last { var guest = "" }\n\nfinal class BookingForm');
  await page.locator('scala-ee-dev').getByText("The variable 'guest' of counter.Last").waitFor({ timeout: 90_000 });
  change('Booking.scala', 'object Last { var guest = "" }\n\n', '');
  await page.locator('scala-ee-dev').waitFor({ state: 'detached', timeout: 90_000 });
  await has('Guest', 'Ada Lovelace');
  console.log('A form that is half filled in is there after a change.');
} finally {
  await browser?.close();
  if (process.platform === 'win32') execSync(`taskkill /pid ${sbt.pid} /t /f`, { stdio: 'ignore' });
  else sbt.kill();
}
