import { test as base, expect } from '@playwright/test';

export { expect };

/** Every document of the test server goes out with a content security policy, and no check passes in whose pages a browser
 *  has refused something by it. */
export const test = base.extend({
  context: async ({ context }, use) => {
    const refused = [];
    await context.addInitScript(() => document.addEventListener('securitypolicyviolation', event =>
      console.error(`refused: ${event.effectiveDirective} ${event.blockedURI} ${event.sourceFile}:${event.lineNumber} ${event.sample}`)));
    context.on('console', message => { if (message.text().startsWith('refused: ')) refused.push(message.text()); });
    await use(context);
    expect(refused).toEqual([]);
  },
});
