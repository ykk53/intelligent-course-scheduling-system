import { HttpError } from './http'

export function shouldUseLocalFallback(error: unknown): boolean {
  if (error instanceof HttpError) {
    // Do not fallback for explicit auth/validation errors.
    if (error.status >= 400 && error.status < 500) {
      return false
    }
    return error.status >= 500
  }

  // fetch/network/proxy errors
  return true
}