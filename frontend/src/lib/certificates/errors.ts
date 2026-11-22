import { isApiError } from '@/lib/api/problem';

type T = (key: string) => string;

/**
 * Function: certificateErrorMessage
 *
 * Traduce los errores del certificado (claves de `certificates.errors.*`); el resto cae en el mensaje del servidor o en `fallback`.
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
