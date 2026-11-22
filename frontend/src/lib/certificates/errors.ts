import { isApiError } from '@/lib/api/problem';

type T = (key: string) => string;

/**
 * Function: certificateErrorMessage
 *
 * Translates the certificate errors (keys of `certificates.errors.*`); the rest falls back to the server's message or to `fallback`.
 */
export function certificateErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  switch (e.code) {
    case 'CERTIFICATE_NO_GRADED_ITEMS':
    case 'CERTIFICATE_INVALID_CONFIG':
    case 'CERTIFICATE_TEMPLATE_IN_USE':
    case 'CERTIFICATE_TEMPLATE_NAME_TAKEN':
    case 'CERTIFICATE_TEMPLATE_IMAGE_INVALID':
    case 'CERTIFICATE_REVOKED':
    case 'CERTIFICATE_ALREADY_ISSUED':
    case 'COURSE_READ_ONLY':
    case 'FORBIDDEN':
      return t(e.code);
    default: return e.message || fallback;
  }
}
