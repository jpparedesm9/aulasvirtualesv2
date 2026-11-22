import { isApiError } from './problem';

type T = (key: string) => string;

/**
 * Function: enrolErrorMessage
 *
 * Translates the error codes of the enrolment domain; anything else falls back to the backend message or to `fallback`.
 *
 * Parameters:
 *
 *    e        - Caught error.
 *    t        - Translation function (keys `selfWrongKey`, `selfClosed`, `selfFull`, `protectedError`, `selfRateLimited`, `courseReadOnly`, `forbidden`).
 *    fallback - Text if `e` is not an <ApiError> or carries no message.
 *
 * Returns:
 *
 *    Message to display.
 */
export function enrolErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  switch (e.code) {
    case 'ENROLMENT_KEY_INVALID': return t('selfWrongKey');
    case 'ENROLMENT_CLOSED': return t('selfClosed');
    case 'ENROLMENT_FULL': return t('selfFull');
    case 'ENROLMENT_PROTECTED': return t('protectedError');
    case 'RATE_LIMITED': return t('selfRateLimited');
    case 'COURSE_READ_ONLY': return t('courseReadOnly');
    case 'FORBIDDEN': return t('forbidden');
    default: return e.message || fallback;
  }
}
