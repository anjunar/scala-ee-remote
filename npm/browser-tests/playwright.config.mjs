import { defineConfig } from '@playwright/test';

// 1.1.7's configuration. On Windows the installed Firefox speaks BiDi when Playwright's own build is not installed:
// EMBER_FIREFOX_CHANNEL=moz-firefox selects it, as in 1.x and S1.
const firefoxChannel = process.env.EMBER_FIREFOX_CHANNEL;

export default defineConfig({
  testDir: './test',
  fullyParallel: true,
  workers: 3,
  outputDir: '../../target/browser-results',
  use: { baseURL: 'http://127.0.0.1:4187' },
  projects: ['chromium', 'firefox', 'webkit'].map(browserName => ({
    name: browserName, use: {
      browserName,
      ...(browserName === 'firefox' && firefoxChannel ? { channel: firefoxChannel } : {}),
    },
  })),
  webServer: {
    command: 'node server.mjs',
    url: 'http://127.0.0.1:4187',
    reuseExistingServer: false,
  },
});
