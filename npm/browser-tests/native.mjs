// The test server as a native image, for the same tests as on the JVM (docs/ARCHITECTURE.md 8.5):
//   sbt "remoteTests/testServerClasspath; playerTests/fastLinkJS"
//   node native.mjs
//   REMOTE_TEST_SERVER=native npx playwright test
// Needs GraalVM as JAVA_HOME or its native-image on the path, and on Windows the C++ tools of Visual Studio.
import { spawnSync } from 'node:child_process';
import { mkdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const target = name => fileURLToPath(new URL('../../target/' + name, import.meta.url));
mkdirSync(target('native'), { recursive: true });
// By a file: the class path is longer than a command line of Windows.
const quoted = text => `"${text.replace(/\\/g, '\\\\')}"`;
writeFileSync(target('native/arguments'), [
  '-cp', quoted(readFileSync(target('test-server.classpath'), 'utf8').trim()), ...process.argv.slice(2),
  '-o', quoted(target('native/test-server')), 'com.anjunar.scalaee.remote.tests.TestServer',
].join('\n'));
const program = (process.env.JAVA_HOME ? `${process.env.JAVA_HOME}/bin/` : '') + (process.platform === 'win32' ? 'native-image.cmd' : 'native-image');
const since = Date.now();
const built = spawnSync(`"${program}" "@${target('native/arguments')}"`, { stdio: 'inherit', shell: true });
if (built.status !== 0) process.exit(built.status ?? 1);
const file = target('native/test-server') + (process.platform === 'win32' ? '.exe' : '');
console.log(`${file}: ${(statSync(file).size / 1024 / 1024).toFixed(0)} MiB after ${((Date.now() - since) / 1000).toFixed(0)} s`);
