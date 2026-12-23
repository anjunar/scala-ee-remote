// A table over a database with 100,000 rows and more (remote-tests TestTasks), measured (docs/evidence/E-R9): in a
// browser, how long it takes until the rows are seen, and without one, what 200 such pages hold on the server.
//   sbt remoteTests/testServerClasspath
//   node tasks.mjs [<rows> [<browser> [<milliseconds there and back>]]]
import { chromium, firefox, webkit } from '@playwright/test';
import { network } from './network.mjs';
import { startServer } from './server.mjs';

const rows = Number(process.argv[2] ?? 100000);
const name = process.argv[3] ?? 'chromium';
const port = 4197;
const server = await startServer(port, ['-Xmx2g', ...(process.env.SERVER_OPTIONS ?? '').split(' ').filter(Boolean)]);
const net = await network(port);
net.latency = Number(process.argv[4] ?? 0);
const address = `127.0.0.1:${port}`;
const median = values => [...values].sort((a, b) => a - b)[values.length >> 1];

const channel = name === 'chromium' ? 'chromium' : name === 'firefox' ? process.env.EMBER_FIREFOX_CHANNEL : undefined;
const browser = await { chromium, firefox, webkit }[name].launch({ channel });
const page = await browser.newPage({ viewport: { width: 1200, height: 800 } });
const said = [];
const heard = [];
page.on('websocket', socket => {
  socket.on('framesent', frame => said.push(String(frame.payload)));
  socket.on('framereceived', frame => heard.push(String(frame.payload)));
});
page.on('pageerror', error => { throw error; });
await page.goto(`${net.address}/open/tasks?${rows}`);
await page.waitForSelector('.ui-table-viewport');
await page.evaluate(() => {
  // As high as the frame of the other measurements: 14 rows.
  document.querySelector('.ui-table-view').style.height = '486px';
  window.numbers = () => {
    const box = document.querySelector('.ui-table-viewport');
    const area = box.getBoundingClientRect();
    const seen = [...box.querySelectorAll('.ui-table-row-slot')].map(row => [row.getBoundingClientRect(), +(/Task (\d{7,8}?)(?=20\d\d-)/.exec(row.textContent)?.[1] ?? 0)])
      .filter(([rect, number]) => number > 0 && rect.bottom > area.top + 1 && rect.top < area.top + box.clientHeight - 1).sort((a, b) => a[0].top - b[0].top);
    let to = area.top + 1;
    for (const [rect] of seen) if (rect.top <= to + 1) to = Math.max(to, rect.bottom);
    return { isFull: to >= area.top + box.clientHeight - 1, numbers: seen.map(([, number]) => number) };
  };
  // How long it takes until the frame is full of other rows than now, and which.
  window.takes = async does => {
    const before = numbers().numbers[0];
    const since = performance.now();
    does();
    for (;;) {
      await new Promise(requestAnimationFrame);
      const now = numbers();
      if (now.isFull && now.numbers[0] !== before) return { ms: Math.round(performance.now() - since), first: now.numbers[0], last: now.numbers.at(-1), seen: now.numbers.length };
      if (performance.now() - since > 5000) return { ms: -1, ...now };
    }
  };
});
await page.waitForFunction(() => numbers().isFull && document.querySelector('[data-remote]')?.dataset.remoteState === 'connected');
await page.waitForTimeout(300);
const opened = said.length;
const report = (what, { ms, first, last, seen }) => console.log(`${what}: ${ms} ms, ${seen} rows, ${first} to ${last}`);
const bytes = () => heard.reduce((sum, text) => sum + text.length, 0);
console.log(`${rows} rows, ${name}, ${net.latency} ms: opened with ${bytes()} characters`);
const before = bytes();
await page.waitForTimeout(100);
report('to the middle', await page.evaluate(() => takes(() => document.querySelector('#middle').click())));
await page.waitForTimeout(500);
const jumped = said.length;
console.log(`  ${bytes() - before} characters`);
report('to the end', await page.evaluate(() => takes(() => document.querySelector('#end').click())));
await page.waitForTimeout(300);
report('to the start', await page.evaluate(() => takes(() => { document.querySelector('.ui-table-viewport').scrollTop = 0; })));
await page.waitForTimeout(300);
// The titles are in the order of the tasks already.
await page.click('[role=columnheader]');
await page.waitForTimeout(300 + 2 * net.latency);
report('sorted by the title, descending', await page.evaluate(() => takes(() => document.querySelector('[role=columnheader]').click())));
await page.waitForTimeout(300);
// The scroll bar dragged anywhere, 30 times.
const jumps = [];
for (let i = 0; i < 30; i++) {
  const { ms } = await page.evaluate(part => takes(() => { const box = document.querySelector('.ui-table-viewport'); box.scrollTop = box.scrollHeight * part; }), (i * 0.37 + 0.11) % 1);
  jumps.push(ms);
}
console.log(`30 places anywhere: median ${median(jumps)} ms, the longest ${Math.max(...jumps)} ms, never there ${jumps.filter(ms => ms < 0).length}`);
// The wheel, one turn every so many milliseconds, and how many frames had a gap or were empty.
await page.hover('.ui-table-viewport');
for (const pause of [100, 50, 25]) {
  await page.evaluate(() => {
    const seen = window.frames = { all: 0, gaps: 0, empty: 0, isOver: false };
    const look = () => { const now = numbers(); seen.all++; if (!now.isFull) seen.gaps++; if (now.numbers.length === 0) seen.empty++; if (!seen.isOver) requestAnimationFrame(look); };
    requestAnimationFrame(look);
  });
  const since = performance.now();
  for (let i = 0; i < 40; i++) { await page.mouse.wheel(0, 120); await page.waitForTimeout(Math.max(0, since + (i + 1) * pause - performance.now())); }
  const took = performance.now() - since;
  const { all, gaps, empty } = await page.evaluate(() => { frames.isOver = true; return frames; });
  console.log(`the wheel, 40 turns by 120 pixels in ${(took / 1000).toFixed(1)} s: ${gaps} of ${all} frames with a gap, ${empty} of them empty`);
  await page.waitForTimeout(500 + 2 * net.latency);
}
console.log(`queries: ${await page.locator('#asked').textContent()}, cells in the browser: ${await page.locator('[role=gridcell]').count()}`);
await browser.close();

if (name === 'chromium') {
  // What this browser said until it was open, and until it was in the middle, 200 others say too.
  const heap = async () => { let used; for (let i = 0; i < 2; i++) used = Number((await (await fetch(`http://${address}/heap`)).text()).split(' ')[0]); return used; };
  const open = async () => {
    const start = await (await fetch(`http://${address}/_remote/open/start`)).json();
    const socket = new WebSocket(`ws://${address}${start.socket}`);
    let batches = 0;
    let waiting = () => {};
    socket.onmessage = ({ data }) => { if (data.startsWith('[')) batches = Number(data.slice(1, data.indexOf(','))); waiting(); };
    await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
    const says = async texts => {
      for (const text of texts) {
        // Not before what it answers has come.
        const applied = text.startsWith('[') ? Number(/^\[(?:\d+,)?(\d+)/.exec(text)[1]) : 0;
        while (batches < applied) await new Promise(resolve => { waiting = resolve; });
        socket.send(text);
      }
    };
    const until = async count => { while (batches < count) await new Promise(resolve => { waiting = resolve; }); };
    await says([said[0].replace(/ticket: .*/, `ticket: ${start.ticket}`), ...said.slice(1, opened)]);
    return { says, until, close: () => { socket.send('bye'); socket.close(); } };
  };
  const last = texts => Math.max(...texts.filter(text => text.startsWith('[')).map(text => Number(/^\[(?:\d+,)?(\d+)/.exec(text)[1])));
  const pages = 200;
  for (let i = 0; i < 5; i++) (await Promise.all(Array.from({ length: 40 }, open))).forEach(one => one.close());
  await new Promise(resolve => setTimeout(resolve, 1500));
  const idle = await heap();
  const all = await Promise.all(Array.from({ length: pages }, open));
  await new Promise(resolve => setTimeout(resolve, 1000));
  const after = await heap();
  console.log(`${pages} pages: ${Math.round((after - idle) / pages / 1024)} KiB each`);
  const jump = said.slice(opened, jumped);
  const since = performance.now();
  await Promise.all(all.map(async one => { await one.says(jump); await one.until(last(jump)); }));
  console.log(`all of them to the middle at once: ${Math.round(performance.now() - since)} ms until the last has its rows`);
  await new Promise(resolve => setTimeout(resolve, 1000));
  console.log(`  ${Math.round((await heap() - idle) / pages / 1024)} KiB each`);
  all.forEach(one => one.close());
}
net.close();
await server.stop();
process.exit(0);
