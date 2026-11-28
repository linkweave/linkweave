import { instanceOfAppFailureErrorJson, FailureType } from '@/api/generated'
import { ResponseError, FetchError } from '@/api/generated/runtime'

export function isNetworkError(error: unknown): boolean {
  return error instanceof FetchError || error instanceof TypeError
}

export function isResponseError(error: unknown): error is ResponseError {
  return error instanceof ResponseError
}

/**
 * Whether a response means the caller's session has expired: a 401, or a 499,
 * which is Quarkus' answer to an unauthenticated AJAX request (see
 * quarkus.oidc.authentication.java-script-auto-redirect=false). Authorization
 * failures are 403, so neither is ambiguous. Endpoints under /api/auth/ are
 * left out: some are called while nobody is logged in (/me at boot,
 * registration, logout), where a 401 is an answer, not an expiry.
 */
export function isSessionExpiryResponse(status: number, url: string): boolean {
  if (status !== 401 && status !== 499) return false
  try {
    return !new URL(url, window.location.href).pathname.startsWith('/api/auth/')
  } catch {
    return false
  }
}

export interface ExtractedError {
  message: string
  isAppError: boolean
}

export async function extractResponseError(response: Response): Promise<ExtractedError | null> {
  try {
    const body = await response.clone().json()
    if (body.type === FailureType.Validation && Array.isArray(body.violations)) {
      return {
        message: body.violations.map((v: { message: string }) => v.message).join(', '),
        isAppError: true,
      }
    }
    if (instanceOfAppFailureErrorJson(body) && body.summary) {
      return {
        message: body.summary,
        isAppError: true,
      }
    }
  } catch {
    // response body is not valid JSON
  }
  return null
}

export async function extractResponseErrorSummary(response: Response, fallback: string): Promise<string> {
  const extracted = await extractResponseError(response)
  return extracted?.message ?? fallback
}

export async function extractErrorSummary(error: unknown, fallback: string): Promise<string> {
  if (isNetworkError(error)) {
    return fallback
  }
  if (isResponseError(error)) {
    return extractResponseErrorSummary(error.response, fallback)
  }
  // Unknown error shape — log it so it shows up in devtools instead of being
  // silently swallowed behind a generic toast.
  console.error(error)
  return fallback
}
