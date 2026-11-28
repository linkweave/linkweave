import { extractErrorSummary, isNetworkError, isResponseError, isSessionExpiryResponse } from '@/api/error-utils'
import { defineStore } from 'pinia'
import { toast } from 'vue-sonner'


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
    // The offline middleware has already handed an expired session to the auth
    // store, which tells the user and sends them to login. An error toast on
    // top would report the same thing again, as a failure, and still be on
    // screen when the login page appears.
    if (isResponseError(err) && isSessionExpiryResponse(err.response.status, err.response.url)) return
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
