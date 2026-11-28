import { expect, test, type Page } from './fixtures'
import { createBookmarkViaUi } from './helpers/bookmarks'
import { gotoCollection, useTestCollectionWithCleanup, type TestCollection } from './helpers/testCollection'
import { CollectionSwitcherPageObject } from './models/CollectionSwitcherPageObject'
import { LoginPageObject } from './models/LoginPageObject'

/**
 * Opens the collection and waits for its live-update stream, the last request
 * the page makes on load. A session cleared before that request goes out
 * expires through the stream's reconnect, ahead of what the test exercises.
 */
async function gotoCollectionWithLiveStream(page: Page, collection: TestCollection) {
  const stream = page.waitForRequest(/\/api\/collections\/[^/]+\/events\?/)
  await gotoCollection(page, collection)
  await stream
}

test.describe('Session expiry', () => {
  const collection = useTestCollectionWithCleanup('session-expiry')
  test.use({ storageState: async ({}, use) => { await use(collection.storageState!) } })

  test('should send an in-app navigation with an expired session to login', async ({ page }) => {
    // ARRANGE
    await gotoCollectionWithLiveStream(page, collection)
    await page.context().clearCookies()

    // ACT — the session dies while the SPA is still running
    await page.getByTestId('user-menu-trigger').click()
    await page.getByTestId('user-menu-trashbin').click()

    // ASSERT
    await expect(page).toHaveURL(/\/login/)
  })

  test('should send a dropped live stream with an expired session to login', async ({ page }) => {
    // ARRANGE — every stream attempt fails, so the client keeps reconnecting
    await gotoCollection(page, collection)
    await page.route('**/api/collections/*/events*', (route) => route.abort())
    await page.reload()
    await page.waitForRequest(/\/api\/collections\/[^/]+\/events\?/)

    // ACT — the session expires before the next reconnect attempt
    await page.context().clearCookies()

    // ASSERT — the reconnect checks the session and routes to login rather than
    // retrying silently (the first retry is ~1s after the drop, backoff grows)
    await expect(page).toHaveURL(/\/login/, { timeout: 30_000 })
  })

  test('should not report failed loads when the network returns after the session expired', async ({ page }) => {
    // ARRANGE
    await gotoCollectionWithLiveStream(page, collection)
    await page.context().clearCookies()

    // ACT — e.g. a laptop waking up: the browser reports the network is back,
    // and the app refetches the collections with the expired session
    await page.evaluate(() => window.dispatchEvent(new Event('online')))

    // ASSERT — the user is told why they land on login, and the loads that
    // failed with the expired session are not reported as errors on top. The
    // app waits 2s before it acts on the 'online' event, then fails a load and
    // logs out, all against a backend that is slow under parallel load.
    await expect(page).toHaveURL(/\/login/, { timeout: 30_000 })
    await expect(page.getByText('Your session has expired. Please sign in again.')).toBeVisible()
    // The failed loads settle just after the redirect; give their (unwanted)
    // error toasts a chance to appear. Then take a snapshot: toHaveCount(0)
    // would retry until the toasts time out on their own and pass regardless.
    await page.waitForTimeout(700)
    expect(await page.locator('[data-sonner-toast][data-type="error"]').allTextContents()).toEqual([])
  })

  test('should load the collection when signing in again after a reload with an expired session', async ({ page }) => {
    // ARRANGE — a bookmark to look for afterwards, then a reload with the
    // session gone: the app starts on the collection URL without a session
    await gotoCollectionWithLiveStream(page, collection)
    await createBookmarkViaUi(page, 'Reload after expiry', 'https://example.com/reload-after-expiry')
    const info = await page.request.get(`/api/collections/${collection.collectionId}`)
    expect(info.ok()).toBeTruthy()
    const { name } = (await info.json()) as { name: string }
    await page.context().clearCookies()
    await page.reload()
    await expect(page).toHaveURL(/\/login/)

    // ACT — the collection is the user's default, so signing in selects the
    // same collection the reload started on
    await new LoginPageObject(page).login(collection.user!.email, collection.user!.password)

    // ASSERT — back on the collection, with its name and its bookmarks
    await expect(page).toHaveURL(new RegExp(`/collections/${collection.collectionId}`), { timeout: 30_000 })
    await new CollectionSwitcherPageObject(page).expectTriggerText(name)
    await expect(page.getByTestId(/^bookmark-card-/).filter({ hasText: 'Reload after expiry' })).toBeVisible()
  })
})
