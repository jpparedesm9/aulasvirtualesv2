import { isApiError } from '@/lib/api/problem';

type T = (key: string, values?: Record<string, string | number>) => string;

/** Traduce los errores del foro (claves de `community.errors.*`); un código desconocido cae en el mensaje genérico. */
export function communityErrorMessage(e: unknown, t: T): string {
  if (!isApiError(e)) return t('generic');
  switch (e.code) {
    case 'FORUM_READ_ONLY': return t('FORUM_READ_ONLY');
    case 'COURSE_READ_ONLY': return t('COURSE_READ_ONLY');
    case 'FORUM_POLICY': return t('FORUM_POLICY');
    case 'FORUM_REPORT_TOO_LARGE': return t('FORUM_REPORT_TOO_LARGE');
    case 'FORBIDDEN': return t('FORBIDDEN');
    case 'NOT_FOUND': return t('NOT_FOUND');
    case 'CONFLICT': return t('CONFLICT');
    case 'VALIDATION': return t('VALIDATION');
    default: return t('generic');
  }
}
