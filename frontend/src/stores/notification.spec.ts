// @vitest-environment happy-dom
import { ResponseError } from '@/api/generated/runtime'
import { useNotificationStore } from '@/stores/notification'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { toast } from 'vue-sonner'

vi.mock('vue-sonner', () => ({
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
}))

/** What the generated client throws for a failed response from `url`. */
function responseError(status: number, url: string): ResponseError {
  const response = new Response(null, { status })
  Object.defineProperty(response, 'url', { value: url })
  return new ResponseError(response)
}

describe('notification store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it.each([401, 499])('should not show an error toast for a %i, which means the session expired', async (status) => {
    // ARRANGE: the offline middleware has already sent this to the auth store,
    // which tells the user and logs out.
    const err = responseError(status, 'https://app.example/api/collections')

    // ACT
    await useNotificationStore().handleApiError(err, 'Failed to load collections')

    // ASSERT
    expect(toast.error).not.toHaveBeenCalled()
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
