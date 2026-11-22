import { isApiError } from './problem';

type T = (key: string) => string;

/**
 * Function: enrolErrorMessage
 *
 * Traduce los códigos de error del dominio de matrícula; el resto cae en el mensaje del backend o en `fallback`.
 *
 * Parameters:
 *
 *    e        - Error capturado.
 *    t        - Función de traducción (claves `selfWrongKey`, `selfClosed`, `selfFull`, `protectedError`, `selfRateLimited`, `courseReadOnly`, `forbidden`).
 *    fallback - Texto si `e` no es <ApiError> o no trae mensaje.
 *
 * Returns:
 *
 *    Mensaje para mostrar.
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
