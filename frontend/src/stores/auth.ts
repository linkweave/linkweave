import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { AuthResourceApi } from '@/api/generated'
import { config } from '@/api'
import type { UserInfoJson } from '@/api/generated'
import { isResponseError } from '@/api/error-utils'
import i18n from '@/i18n'
import * as offlineCache from '@/lib/offline-cache'
import { setCurrentUserEmailProvider, setSessionExpiredHandler } from '@/lib/offline-middleware'
import { clearPostLoginRedirect, savePostLoginRedirect } from '@/lib/postLoginRedirect'
import { currentFullPath, navigate } from '@/lib/routerNavigation'
import { resetAllStores } from '@/lib/storeReset'
import { setSessionExpiryHandledProvider, useNotificationStore } from '@/stores/notification'

const authApi = new AuthResourceApi(config)

export const useAuthStore = defineStore('auth', () => {
  const user = ref<UserInfoJson | null>(null)
  const loading = ref(true)
  const initialized = ref(false)

  const isAuthenticated = computed(() => user.value !== null)
  const displayName = computed(() => {
    if (!user.value) return ''
    return `${user.value.firstName} ${user.value.lastName}`
  })

  let fetchPromise: Promise<boolean> | null = null
  // Set by handleSessionExpired, cleared by the next successful sign-in. While
  // set, handleApiError keeps the expired session's failed requests quiet.
  let sessionExpiryHandled = false

  setSessionExpiredHandler(handleSessionExpired)
  setCurrentUserEmailProvider(() => user.value?.email ?? null)
  setSessionExpiryHandledProvider(() => sessionExpiryHandled)

  /**
   * Single pathway for session expiry (UC-098 BR-098-3) — used by both the
   * reactive 401/499 middleware detection and the proactive tab-focus probe.
   * Captures the current route so login can return there (UC-099), tells the
   * user why they are being bounced, then logs out.
   */
  function handleSessionExpired() {
    if (sessionExpiryHandled) return
    if (user.value === null) return
    sessionExpiryHandled = true
    const returnTarget = currentFullPath()
    if (returnTarget) savePostLoginRedirect(returnTarget)
    useNotificationStore().info(i18n.global.t('login.sessionExpired'))
    void logout({ keepReturnTarget: true })
  }

  /** Statuses that definitively mean "not logged in" (vs. a transient failure). */
  function isUnauthenticatedResponse(err: unknown): boolean {
    if (!isResponseError(err)) return false
    const status = err.response.status
    return status === 401 || status === 403 || status === 499
  }

  /**
   * Fetches /auth/me, retrying transient failures (5xx, network blips) a few
   * times. Only a definitive 401/403/499 — or exhausted retries — resolves to
   * null. Without this, a single hiccup during boot would visually log the
   * user out even though their session cookie is still perfectly valid.
   */
  async function fetchMeResilient(): Promise<UserInfoJson | null> {
    for (let attempt = 0; ; attempt++) {
      try {
        return await authApi.apiAuthMeGet()
      } catch (err) {
        if (isUnauthenticatedResponse(err)) return null
        if (attempt >= 2) return null
        await new Promise(resolve => setTimeout(resolve, 400 * (attempt + 1)))
      }
    }
  }

  async function fetchCurrentUser(): Promise<boolean> {
    if (fetchPromise) {
      return fetchPromise
    }
    fetchPromise = (async () => {
      try {
        user.value = await fetchMeResilient()
        if (user.value) {
          sessionExpiryHandled = false
          offlineCache.saveUserInfo(user.value.email, user.value).catch(err => console.error('Failed to cache user info for offline use:', err))
        }
        return user.value !== null
      } finally {
        loading.value = false
        initialized.value = true
        fetchPromise = null
      }
    })()
    return fetchPromise
  }

  async function logout(opts?: { keepReturnTarget?: boolean }) {
    try {
      await authApi.apiAuthLogoutPost()
    } catch {
      // cookie is cleared by server, ignore errors
    } finally {
      // A deliberate logout must not resurrect the previous session's page
      // after the next login (UC-099 A2) — only expiry keeps the target.
      if (!opts?.keepReturnTarget) clearPostLoginRedirect()
      const email = user.value?.email
      resetAllStores()
      user.value = null
      loading.value = true
      initialized.value = false
      fetchPromise = null
      if (email) {
        offlineCache.purgeForUser(email).catch(err => console.error('Failed to purge offline cache on logout:', err))
      }
      navigate({ name: 'login' })
    }
  }

  function updateDefaultCollectionId(id: string) {
    if (user.value) {
      user.value = { ...user.value, defaultCollectionId: id }
    }
  }

  return {
    user,
    loading,
    initialized,
    isAuthenticated,
    displayName,
    fetchCurrentUser,
    handleSessionExpired,
    logout,
    updateDefaultCollectionId
  }
})
