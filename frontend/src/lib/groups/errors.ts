import { isApiError } from '@/lib/api/problem';

type T = (key: string) => string;

/**
 * Function: groupErrorMessage
 *
 * Traduce los errores de paralelos (claves de `groups.errors.*`); el resto cae en el mensaje del servidor o en `fallback`.
 */
export function groupErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  switch (e.code) {
    case 'GROUP_NAME_TAKEN':
    case 'GROUP_ID_NUMBER_TAKEN':
    case 'GROUP_MEMBERSHIP_PROTECTED':
    case 'COURSE_READ_ONLY':
    case 'FORBIDDEN':
      return t(e.code);
    default: return e.message || fallback;
  }
}
