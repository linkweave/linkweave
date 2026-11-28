// @vitest-environment happy-dom
import { Permission, type UserInfoJson } from '@/api/generated'
import { useAuthStore } from '@/stores/auth'
import { useOfflineStore } from '@/stores/offline'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const fakeUser: UserInfoJson = {
  id: 'user-1',
  email: 'alice@example.com',
  firstName: 'Alice',
  lastName: 'User',
  permissions: new Set([Permission.BookmarkRead, Permission.BookmarkWrite]),
  defaultCollectionId: 'col-1',
  settings: { offlineCachingEnabled: true, savedSearchesEnabled: true },
}

describe('offline store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.stubGlobal(
      'fetch',
      vi.fn(() =>
        Promise.resolve(new Response('{}', { status: 200, headers: { 'Content-Type': 'application/json' } })),
      ),
    )
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('should register the online/offline listeners only once', () => {
    // ARRANGE: MainLayout wraps five views and remounts on every navigation
    // between them, so setupListeners runs again and again.
    const addEventListener = vi.spyOn(window, 'addEventListener')
    const store = useOfflineStore()

    // ACT
    store.setupListeners()
    store.setupListeners()
    store.setupListeners()

    // ASSERT
    const networkListeners = addEventListener.mock.calls.filter(
      ([type]) => type === 'online' || type === 'offline',
    )
    expect(networkListeners).toHaveLength(2)
  })

  it('should not refetch collections when back online while logged out', async () => {
    // ARRANGE: the window listeners outlive a logout, so the browser's 'online'
    // event and the server coming back both reach this on the login page.
    const store = useOfflineStore()

    // ACT
    await store.onBackOnline()

    // ASSERT
    expect(fetch).not.toHaveBeenCalled()
    expect(store.lastSyncedAt).toBeNull()
  })

  it('should refetch the collections when back online while logged in', async () => {
    // ARRANGE
    vi.stubGlobal(
      'fetch',
      vi.fn(() =>
        Promise.resolve(
          new Response(JSON.stringify({ collections: [] }), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          }),
        ),
      ),
    )
    useAuthStore().user = fakeUser
    const store = useOfflineStore()

    // ACT
    await store.onBackOnline()

    // ASSERT
    const urls = vi.mocked(fetch).mock.calls.map(([input]) => String(input))
    expect(urls).toContain('/api/collections')
    expect(store.lastSyncedAt).not.toBeNull()
  })
})
