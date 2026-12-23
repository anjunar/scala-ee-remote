import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';

// The test server. The application is the Scala.js module that `sbt browserTests/fastLinkJS` links into
// target/browser-tests: a page and its browser in one document, with a connection in memory between them.
const output = new URL('../../target/browser-tests/', import.meta.url);
// Fail loudly if the actual Scala.js test application has not been linked.
await readFile(new URL('main.js', output));
const { remoteServer } = await import(new URL('main.js', output));
const html = `<!doctype html><html><body><div id="root"></div><script type="module">
import { listFixtures } from '/main.js';
window.listFixtures = listFixtures;
</script></body></html>`;
// Scala EE UI Remote: the page's first markup from here, then its browser program and the page itself in the document,
// with a connection in memory between them that begins `delay` milliseconds long.
const remoteBoot = `import { remoteFixtures } from '/main.js';
window.remoteFixtures = remoteFixtures;
const asked = new URLSearchParams(location.search);
if (!asked.has('wait')) remoteFixtures.start(0, asked.get('wake'));
`;
const server = createServer(async (req, res) => {
  const path = new URL(req.url, 'http://127.0.0.1').pathname;
  if (path === '/remote' || path.startsWith('/remote/')) {
    res.setHeader('Content-Type', 'text/html; charset=utf-8');
    res.end(await remoteServer.render(req.url));
    return;
  }
  if (path === '/remote-boot.js') {
    res.setHeader('Content-Type', 'text/javascript');
    res.end(remoteBoot);
    return;
  }
  if (path === '/') {
    res.setHeader('Content-Type', 'text/html; charset=utf-8');
    res.end(html);
    return;
  }
  if (!/^\/[A-Za-z0-9_.-]+\.js$/.test(path)) {
    res.writeHead(404).end();
    return;
  }
  try {
    res.setHeader('Content-Type', 'text/javascript');
    res.end(await readFile(new URL(path.slice(1), output)));
  } catch { res.writeHead(404).end(); }
});
server.listen(4187, '127.0.0.1');
