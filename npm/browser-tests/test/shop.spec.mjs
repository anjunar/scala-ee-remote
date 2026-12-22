import { test, expect } from '@playwright/test';

// An application that is all on the server (Shop): signing in, a list, a form, services from CDI (docs/ARCHITECTURE.md 7.4).
const server = 'http://127.0.0.1:4193';
const isState = (page, state) => expect(page.locator('[data-remote]')).toHaveAttribute('data-remote-state', state);

test('signing in, a list, a form with its rules, Back, and signing out', async ({ page, context, browserName }) => {
  const name = `Grace ${browserName}`;
  await page.goto(server + '/shop/new');
  await page.locator('#user').fill('ada');
  await page.getByRole('button', { name: 'Sign in' }).click();
  await isState(page, 'connected');
  await expect(page.locator('h1')).toHaveText('New customer');
  await expect(page.locator('#who')).toContainText('ada');

  // The rules are the server's, and tell at once.
  await page.locator('#mail').fill('nonsense');
  await page.locator('#save').click();
  await expect(page.getByText('A customer has a name.')).toBeVisible();
  await expect(page.getByText('That is no mail address.')).toBeVisible();
  await page.locator('#name').fill(name);
  await expect(page.getByText('A customer has a name.')).toHaveCount(0);
  await page.locator('#mail').fill('grace@example.org');
  await page.locator('#mail').press('Enter');

  await expect(page.locator('h1')).toHaveText('Customers');
  await expect(page).toHaveURL(server + '/shop');
  await expect(page).toHaveTitle('Customers');
  await page.getByRole('link', { name, exact: true }).click();
  await expect(page.locator('#name')).toHaveValue(name);
  await expect(page.locator('#mail')).toHaveValue('grace@example.org');
  await page.goBack();
  await expect(page.locator('h1')).toHaveText('Customers');
  // A form that is saved gives way to the list that it was opened from.
  await page.getByRole('link', { name, exact: true }).click();
  await page.locator('#mail').fill('hopper@example.org');
  await page.locator('#save').click();
  await expect(page.locator('h1')).toHaveText('Customers');
  await page.goForward();
  await expect(page.locator('#mail')).toHaveValue('hopper@example.org');
  await page.goBack();
  await expect(page.locator('h1')).toHaveText('Customers');

  // Calls of the page's, in the user's name.
  await page.locator('#ask').click();
  await expect(page.locator('#told')).toContainText('asked ada');

  const other = await context.newPage();
  await other.goto(server + '/shop');
  await isState(other, 'connected');
  await other.locator('#sign-out').click();
  for (const each of [page, other]) {
    await isState(each, 'over');
    await expect(each.locator('.scala-ee-remote-notice')).toContainText('You are no longer signed in.');
  }
  await page.getByRole('button', { name: 'Load again' }).click();
  await expect(page.locator('#user')).toBeVisible();
});
