import { defineConfig } from '@playwright/test';

// Before: sbt "remoteTests/testServerClasspath; playerTests/fastLinkJS". On Windows the installed Firefox speaks BiDi when
// Playwright's own build does not start: EMBER_FIREFOX_CHANNEL=moz-firefox selects it, as in Scala EE UI.
const firefoxChannel = process.env.EMBER_FIREFOX_CHANNEL;

export default defineConfig({
  testDir: './test',
  fullyParallel: true,
  workers: 3,
  outputDir: '../../target/browser-results',
  timeout: 20000,
  projects: ['chromium', 'firefox', 'webkit'].map(browserName => ({
    name: browserName, use: {
      browserName,
      ...(browserName === 'firefox' && firefoxChannel ? { channel: firefoxChannel } : {}),
      // Playwright switches the cache for the way back off, and here it is what is tested.
      ...(browserName === 'chromium' ? { channel: 'chromium', launchOptions: { ignoreDefaultArgs: ['--disable-back-forward-cache'] } } : {}),
    },
  })),
  webServer: {
    command: 'node server.mjs 4193',
    url: 'http://127.0.0.1:4193/open',
    reuseExistingServer: false,
  },
});
