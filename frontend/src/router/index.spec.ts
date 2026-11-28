// @vitest-environment happy-dom
import { Permission, type UserInfoJson } from '@/api/generated'
import router from '@/router'
import { useAuthStore } from '@/stores/auth'
import { useCollectionStore } from '@/stores/collection'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

// The guard is under test, not the views: keep their import trees out.
vi.mock('@/views/CollectionView.vue', () => ({ default: { render: () => null } }))
vi.mock('@/views/LoginView.vue', () => ({ default: { render: () => null } }))

const fakeUser: UserInfoJson = {
  id: 'user-1',
  email: 'alice@example.com',
  firstName: 'Alice',
  lastName: 'User',
  permissions: new Set([Permission.BookmarkRead, Permission.BookmarkWrite]),
  defaultCollectionId: 'col-1',
  settings: { offlineCachingEnabled: true, savedSearchesEnabled: true },
}

const collectionInfo = {
  id: 'col-1',
  name: 'My Bookmarks',
  screenshotEnabled: false,
  aiTaggingEnabled: false,
  bookmarks: [],
  tags: [],
  folders: [],
  autoTagRules: [],
  propertyDefinitions: [],
}

let sessionValid = false

function json(body: unknown): Response {
  return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })
}

/** The API as the SPA sees it: 401 on /api/auth/, 499 elsewhere while the session is dead. */
function fakeApi(input: RequestInfo | URL): Promise<Response> {
  const url = String(input)
  if (!sessionValid) {
    return Promise.resolve(new Response(null, { status: url.startsWith('/api/auth/') ? 401 : 499 }))
  }
  if (url.endsWith('/settings')) return Promise.resolve(json({}))
  if (url === '/api/collections/col-1') return Promise.resolve(json(collectionInfo))
  return Promise.resolve(json({ collections: [] }))
}

function requestedUrls(): string[] {
  return vi.mocked(fetch).mock.calls.map(([input]) => String(input))
}

/** Lets the store's watcher run and the faked requests resolve. */
async function settle() {
  for (let i = 0; i < 10; i++) await new Promise((resolve) => setTimeout(resolve, 0))
}

describe('router guard', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    sessionStorage.clear()
    localStorage.clear()
    vi.stubGlobal('fetch', vi.fn(fakeApi))
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    sessionValid = false
  })

  it('should not load a collection opened without a session', async () => {
    // ACT: a reload on the collection page after the session expired
    await router.push('/collections/col-1')
    await settle()

    // ASSERT
    expect(router.currentRoute.value.name).toBe('login')
    expect(requestedUrls()).not.toContain('/api/collections/col-1')
    expect(useCollectionStore().currentCollectionId).toBeNull()
  })

  it('should load the collection after signing in from a collection opened without a session', async () => {
    // ARRANGE: a reload on the user's default collection after the session expired
    await router.push('/collections/col-1')
    await settle()

    // ACT: sign in the way LoginView does
    sessionValid = true
    useAuthStore().user = fakeUser
    useCollectionStore().setCurrentCollectionId('col-1')
    await router.push('/')
    await settle()

    // ASSERT
    expect(router.currentRoute.value.fullPath).toBe('/collections/col-1')
    expect(useCollectionStore().collectionName).toBe('My Bookmarks')
  })
})
