import { test, expect, type APIRequestContext, type Page } from '@playwright/test';

// Plan §23 end-to-end scenario, two real users in separate browser
// contexts: register, create a workspace, join via invitation, edit one
// document concurrently, exchange a message, move a task, reconnect,
// and prove an unrelated user cannot reach the workspace.
//
// Invitations have no UI yet (the invite token is returned by the API
// for manual sharing), so invite/accept go through the API. Everything
// else in this scenario happens in the browser. Backend restart
// persistence is verified in the live runbook, not here: the test has
// no control over the backend process, and a full page reload already
// re-fetches every row from PostgreSQL.

const suffix = Date.now().toString(36);
const ANA = { name: 'Ana', email: `ana-e2e-${suffix}@example.com`, password: 'password123' };
const BEN = { name: 'Ben', email: `ben-e2e-${suffix}@example.com`, password: 'password123' };
const CAROL = { name: 'Carol', email: `carol-e2e-${suffix}@example.com`, password: 'password123' };

async function registerViaApi(request: APIRequestContext, user: typeof ANA): Promise<string> {
  const res = await request.post('/api/v1/auth/register', {
    data: { email: user.email, displayName: user.name, password: user.password },
  });
  expect(res.ok()).toBeTruthy();
  const body = await res.json();
  return body.accessToken as string;
}

async function inviteAndAccept(
  request: APIRequestContext,
  ownerToken: string,
  workspaceId: string,
  memberEmail: string,
  memberToken: string,
): Promise<void> {
  const invite = await request.post(`/api/v1/workspaces/${workspaceId}/invitations`, {
    headers: { Authorization: `Bearer ${ownerToken}` },
    data: { email: memberEmail, role: 'MEMBER' },
  });
  expect(invite.ok()).toBeTruthy();
  const { token } = await invite.json();
  const accept = await request.post(`/api/v1/workspaces/invitations/${token}/accept`, {
    headers: { Authorization: `Bearer ${memberToken}` },
    data: {},
  });
  expect(accept.ok()).toBeTruthy();
}

async function login(page: Page, user: typeof ANA): Promise<void> {
  await page.goto('/login');
  await page.locator('input[formControlName="email"]').fill(user.email);
  await page.locator('input[formControlName="password"]').fill(user.password);
  await page.locator('button[type="submit"]').click();
  await expect(page.locator('h1')).toContainText(`Welcome back, ${user.name}`);
}

test('two users edit, chat, and move a task; a stranger is blocked', async ({
  browser,
  request,
}) => {
  const anaToken = await registerViaApi(request, ANA);
  const benToken = await registerViaApi(request, BEN);
  const carolToken = await registerViaApi(request, CAROL);

  const anaCtx = await browser.newContext();
  const benCtx = await browser.newContext();
  const ana = await anaCtx.newPage();
  const ben = await benCtx.newPage();

  // Ana logs in and creates the workspace from the dashboard.
  await login(ana, ANA);
  await ana.locator('input[formControlName="name"]').fill(`Launch ${suffix}`);
  await ana.locator('button[type="submit"]', { hasText: 'Create workspace' }).click();
  // Creating prepends to the list without selecting; select it explicitly.
  await ana.getByRole('button', { name: `Launch ${suffix}` }).click();
  await expect(ana.getByText(`Launch ${suffix} — overview`)).toBeVisible();

  // Ben joins via invitation, then sees the workspace on his dashboard.
  const workspaces = await request.get('/api/v1/workspaces', {
    headers: { Authorization: `Bearer ${anaToken}` },
  });
  const workspaceId = ((await workspaces.json()) as Array<{ id: string }>)[0].id;
  await inviteAndAccept(request, anaToken, workspaceId, BEN.email, benToken);
  await login(ben, BEN);
  await expect(ben.getByText(`Launch ${suffix}`)).toBeVisible();

  // --- Collaborative document -------------------------------------------
  await ana.getByRole('link', { name: 'Documents' }).first().click();
  await ana.getByRole('button', { name: 'New document' }).click();
  await ana.locator('input[formControlName="title"]').fill('Launch plan');
  await ana.getByRole('button', { name: 'Create document' }).click();
  await expect(ana.getByText('Launch plan')).toBeVisible();
  await ana.getByRole('link', { name: 'Launch plan' }).click();
  await expect(ana.locator('h1')).toContainText('Launch plan');
  const anaEditor = ana.locator('div.tiptap');
  await expect(anaEditor).toBeVisible();
  await anaEditor.click();
  await ana.keyboard.type('Ana was here. ');

  await ben.getByRole('link', { name: 'Documents' }).first().click();
  await ben.getByRole('link', { name: 'Launch plan' }).click();
  const benEditor = ben.locator('div.tiptap');
  await expect(benEditor).toBeVisible();
  // Ben sees Ana's text live, then adds his own.
  await expect(benEditor).toContainText('Ana was here.', { timeout: 10_000 });
  await benEditor.click();
  await ben.keyboard.type('Ben was here. ');
  await expect(anaEditor).toContainText('Ben was here.', { timeout: 10_000 });
  // Both texts are present in both editors (Ben's click landed mid-text,
  // so his insert splits Ana's sentence — Yjs still converges identically).
  await expect(benEditor).toContainText('Ana was here.');
  await expect(benEditor).toContainText('Ben was here.');

  // --- Team chat ---------------------------------------------------------
  await ana.getByRole('link', { name: 'Team Chat' }).first().click();
  await ana.locator('input[formControlName="body"]').fill('Hello from Ana');
  await ana.getByRole('button', { name: 'Send' }).click();
  // Ben opens the chat and sees the message without any refresh.
  await ben.getByRole('link', { name: 'Team Chat' }).first().click();
  await expect(ben.getByText('Hello from Ana')).toBeVisible({ timeout: 10_000 });

  // --- Kanban ------------------------------------------------------------
  await ana.goto(`/workspaces/${workspaceId}/board`);
  await ana.locator('input[formControlName="title"]').fill('Launch checklist');
  await ana.getByRole('button', { name: 'Add task' }).click();
  await expect(ana.locator('.task-card', { hasText: 'Launch checklist' })).toBeVisible();

  // Ben sees the task without refreshing, then drags it to In Progress.
  // (A stepped manual mouse drag: Playwright's dragTo moves too fast for
  // CDK drag-and-drop to start the drag in headless Chromium.)
  await ben.goto(`/workspaces/${workspaceId}/board`);
  const benCard = ben.locator('.task-card', { hasText: 'Launch checklist' });
  await expect(benCard).toBeVisible({ timeout: 10_000 });
  const inProgressList = ben
    .locator('.column', { hasText: 'In Progress' })
    .locator('.task-list');
  const cardBox = await benCard.boundingBox();
  const listBox = await inProgressList.boundingBox();
  if (!cardBox || !listBox) {
    throw new Error('board layout missing for the drag');
  }
  const startX = cardBox.x + cardBox.width / 2;
  const startY = cardBox.y + cardBox.height / 2;
  const endX = listBox.x + listBox.width / 2;
  const endY = listBox.y + listBox.height / 2;
  await ben.mouse.move(startX, startY);
  await ben.mouse.down();
  for (let step = 1; step <= 10; step++) {
    await ben.mouse.move(
      startX + ((endX - startX) * step) / 10,
      startY + ((endY - startY) * step) / 10,
    );
    await ben.waitForTimeout(60);
  }
  await ben.mouse.up();
  await expect(
    ben.locator('.column', { hasText: 'In Progress' }).locator('.task-card', {
      hasText: 'Launch checklist',
    }),
  ).toBeVisible({ timeout: 10_000 });
  // Ana sees the move live too.
  await expect(
    ana.locator('.column', { hasText: 'In Progress' }).locator('.task-card', {
      hasText: 'Launch checklist',
    }),
  ).toBeVisible({ timeout: 10_000 });

  // --- Disconnect / reconnect -------------------------------------------
  // Closing the tab ends the session: the refresh token lives in
  // sessionStorage, which is per-tab by design. A new tab logs in again
  // and the persisted state is still there.
  await ben.close();
  const benAgain = await benCtx.newPage();
  await login(benAgain, BEN);
  await benAgain.goto(`/workspaces/${workspaceId}/board`);
  await expect(
    benAgain.locator('.column', { hasText: 'In Progress' }).locator('.task-card', {
      hasText: 'Launch checklist',
    }),
  ).toBeVisible({ timeout: 10_000 });
  // The document and the message survive the reconnect as well.
  await benAgain.goto(`/workspaces/${workspaceId}/documents`);
  await benAgain.getByRole('link', { name: 'Launch plan' }).click();
  await expect(benAgain.locator('div.tiptap')).toContainText('Ana was here.');
  await expect(benAgain.locator('div.tiptap')).toContainText('Ben was here.');
  await benAgain.goto(`/workspaces/${workspaceId}/chat`);
  await expect(benAgain.getByText('Hello from Ana')).toBeVisible();

  // --- Unauthorized user --------------------------------------------------
  const carolCtx = await browser.newContext();
  const carol = await carolCtx.newPage();
  await login(carol, CAROL);
  const forbidden = await request.get(`/api/v1/workspaces/${workspaceId}/channels`, {
    headers: { Authorization: `Bearer ${carolToken}` },
  });
  expect(forbidden.status()).toBe(404);
  await carol.goto(`/workspaces/${workspaceId}/chat`);
  await expect(carol.getByText('Could not load the channels.')).toBeVisible();

  await anaCtx.close();
  await benCtx.close();
  await carolCtx.close();
});
