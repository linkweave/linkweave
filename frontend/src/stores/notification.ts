import { extractErrorSummary, isNetworkError, isResponseError, isSessionExpiryResponse } from '@/api/error-utils'
import { defineStore } from 'pinia'
import { toast } from 'vue-sonner'

let sessionExpiryHandled: () => boolean = () => false

/**
 * Lets the auth store report whether its session-expired flow has run since the
 * last sign-in, without this store importing it (the auth store already imports
 * this one).
 */
export function setSessionExpiryHandledProvider(provider: () => boolean) {
  sessionExpiryHandled = provider
}

export const useNotificationStore = defineStore('notification', () => {
  // NOSONAR(typescript:S7721)
  function success(message: string) {
    toast.success(message)
  }

  function error(message: string) {
    toast.error(message)
  }

  function warning(message: string) {
    toast.warning(message)
  }

  function info(message: string) {
    toast.info(message)
  }

  function successWithUndo(message: string, undoLabel: string, onUndo: () => void | Promise<void>) {
    toast.success(message, {
      action: {
        label: undoLabel,
        onClick: async () => {
          try {
            await onUndo()
          } catch {
            toast.error('Undo failed')
          }
        },
      },
    })
  }

  async function handleApiError(err: unknown, fallbackMessage = 'An unexpected error occurred') {
    // Once the session-expired flow has run, it has told the user and sent them
    // to login, and the requests still in flight from the expired session fail
    // with 401/499 as well. An error toast for each would report the expiry
    // again, as a failure, and still be on screen when the login page appears.
    // Until that flow has run, such a response is reported like any other error.
    if (
      sessionExpiryHandled() &&
      isResponseError(err) &&
      isSessionExpiryResponse(err.response.status, err.response.url)
    ) {
      return
    }
    if (isNetworkError(err)) {
      toast.error(fallbackMessage)
      return
    }
    const message = await extractErrorSummary(err, fallbackMessage)
    toast.error(message)
  }

  return {
    success,
    error,
    warning,
    info,
    successWithUndo,
    handleApiError,
  }
})
