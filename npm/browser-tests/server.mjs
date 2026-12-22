import { spawn } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const target = name => fileURLToPath(new URL('../../target/' + name, import.meta.url));

/** Starts the test server (remote-tests) at this port; resolves when it listens. */
export function startServer(port, options = []) {
  const java = spawn(process.env.JAVA_HOME ? `${process.env.JAVA_HOME}/bin/java` : 'java',
    ['-Xmx256m', ...options, '-cp', readFileSync(target('test-server.classpath'), 'utf8'), 'com.anjunar.scalaee.remote.tests.TestServer',
      String(port), target('player-tests/main.js')],
    { stdio: ['pipe', 'pipe', 'inherit'] });
  /** As a deployment stops it: the server says goodbye. `kill` is a power cut. */
  java.stop = () => new Promise(resolve => { java.on('exit', resolve); java.stdin.end(); });
  return new Promise((resolve, reject) => {
    java.stdout.on('data', data => { if (String(data).includes('listening')) resolve(java); });
    java.on('exit', code => reject(new Error(`The test server ended with ${code}.`)));
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const java = await startServer(process.argv[2] ?? 4193);
  for (const signal of ['SIGINT', 'SIGTERM', 'exit']) process.on(signal, () => { java.kill(); if (signal !== 'exit') process.exit(); });
}
