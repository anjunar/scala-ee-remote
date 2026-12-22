import { connect, createServer } from 'node:net';

/** A network between a browser and the test server, which a test makes slow or breaks. */
export async function network(port = 4193) {
  const sockets = new Set();
  const net = {
    /** What everything takes there and back, in milliseconds. */
    latency: 0,
    /** Nobody gets through, and whoever was is thrown out. */
    isCut: false,
    /** What is sent does not arrive, and nobody says so. */
    isDead: false,
    port,
    /** Every connection breaks, and the next one gets through. */
    drop() { for (const socket of sockets) socket.destroy(); },
    cut() { net.isCut = true; net.drop(); },
    mend() { net.isCut = false; net.isDead = false; },
    close() { net.cut(); server.close(); },
  };
  const pass = (from, to) => {
    const later = task => { if (net.latency > 0) setTimeout(task, net.latency / 2); else task(); };
    from.on('data', data => { if (!net.isDead) later(() => { if (!to.destroyed) to.write(data); }); });
    from.on('end', () => later(() => to.end()));
    from.on('error', () => to.destroy());
    from.on('close', () => { sockets.delete(from); later(() => to.destroy()); });
  };
  const server = createServer(browser => {
    if (net.isCut) return browser.destroy();
    const there = connect(net.port, '127.0.0.1');
    for (const socket of [browser, there]) { socket.setNoDelay(true); sockets.add(socket); }
    pass(browser, there);
    pass(there, browser);
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  net.address = `http://127.0.0.1:${server.address().port}`;
  return net;
}
