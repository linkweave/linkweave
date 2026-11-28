// @vitest-environment happy-dom
import { Permission, type UserInfoJson } from '@/api/generated'
import { ResponseError } from '@/api/generated/runtime'
import { useAuthStore } from '@/stores/auth'
import { useNotificationStore } from '@/stores/notification'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { toast } from 'vue-sonner'

vi.mock('vue-sonner', () => ({
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
}))

const fakeUser: UserInfoJson = {
  id: 'user-1',
  email: 'alice@example.com',
  firstName: 'Alice',
  lastName: 'User',
  permissions: new Set([Permission.BookmarkRead, Permission.BookmarkWrite]),
  defaultCollectionId: 'col-1',
  settings: { offlineCachingEnabled: true, savedSearchesEnabled: true },
}

/** What the generated client throws for a failed response from `url`. */
function responseError(status: number, url: string): ResponseError {
  const response = new Response(null, { status })
  Object.defineProperty(response, 'url', { value: url })
  return new ResponseError(response)
}

describe('notification store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    // The auth store reports whether its session-expired flow has run. A fresh
    // one per test keeps an earlier test's expiry from leaking into the next.
    useAuthStore()
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it.each([401, 499])('should not show an error toast for a %i once the session-expired flow has run', async (status) => {
    // ARRANGE: the offline middleware handed the expired session to the auth
    // store, which told the user and logged out; this response settles after that
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(new Response(null, { status: 200 }))))
    const auth = useAuthStore()
    auth.user = fakeUser
    auth.handleSessionExpired()
    await vi.waitFor(() => expect(auth.user).toBeNull())
    const err = responseError(status, 'https://app.example/api/collections')

    // ACT
    await useNotificationStore().handleApiError(err, 'Failed to load collections')

    // ASSERT
    expect(toast.error).not.toHaveBeenCalled()
  })

  it.each([401, 499])('should show an error toast for a %i when the session-expired flow has not run', async (status) => {
    // ARRANGE: nobody was signed in, so the auth store has told the user nothing
    const err = responseError(status, 'https://app.example/api/collections')

    // ACT
    await useNotificationStore().handleApiError(err, 'Failed to load collections')

    // ASSERT
    expect(toast.error).toHaveBeenCalledWith('Failed to load collections')
  })

  it('should show an error toast for a 401 from an auth endpoint', async () => {
    // ARRANGE
    const err = responseError(401, 'https://app.example/api/auth/me')

    // ACT
    await useNotificationStore().handleApiError(err, 'Failed to load your profile')

    // ASSERT
    expect(toast.error).toHaveBeenCalledWith('Failed to load your profile')
  })

  it('should show an error toast for a server error', async () => {
    // ARRANGE
    const err = responseError(500, 'https://app.example/api/collections')

    // ACT
    await useNotificationStore().handleApiError(err, 'Failed to load collections')

    // ASSERT
    expect(toast.error).toHaveBeenCalledWith('Failed to load collections')
  })
})
