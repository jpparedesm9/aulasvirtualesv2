import { isApiError } from '@/lib/api/problem';
import { formatBytes } from '@/lib/utils/datetime';

type T = (key: string, values?: Record<string, string | number>) => string;

/** Traduce los errores de las tareas (claves de `assignment.errors.*`); un código desconocido cae en el mensaje genérico. */
export function assignmentErrorMessage(e: unknown, t: T): string {
  if (!isApiError(e)) return t('generic');
  switch (e.code) {
    case 'ASSIGNMENT_CLOSED': return t('ASSIGNMENT_CLOSED');
    case 'ASSIGNMENT_LOCKED': return t('ASSIGNMENT_LOCKED');
    case 'COURSE_READ_ONLY': return t('COURSE_READ_ONLY');
    case 'UPLOAD_TOO_LARGE':
      return typeof e.problem?.maxBytes === 'number' ? t('UPLOAD_TOO_LARGE', { max: formatBytes(e.problem.maxBytes) }) : t('UPLOAD_TOO_LARGE_GENERIC');
    case 'LINK_INVALID': return t('LINK_INVALID');
    case 'ASSET_INVALID': return t('ASSET_INVALID');
    case 'QUOTA_EXCEEDED': return t('QUOTA_EXCEEDED');
    case 'FORBIDDEN': return t('FORBIDDEN');
    case 'NOT_FOUND': return t('NOT_FOUND');
    case 'CONFLICT': return t('CONFLICT');
    case 'VALIDATION': return t('VALIDATION');
    default: return t('generic');
  }
}
