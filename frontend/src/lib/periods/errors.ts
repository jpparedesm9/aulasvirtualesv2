import { isApiError } from '@/lib/api/problem';

type T = (key: string) => string;

/**
 * Function: periodErrorMessage
 *
 * Translates the period errors (keys of `periods.errors.*`); the rest falls back to the server's message or to `fallback`.
 */
export function periodErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  switch (e.code) {
    case 'PERIOD_NAME_TAKEN':
    case 'PERIOD_IN_USE':
    case 'PERIOD_CLOSED':
    case 'COURSE_READ_ONLY':
    case 'FORBIDDEN':
      return t(e.code);
    default: return e.message || fallback;
  }
}
