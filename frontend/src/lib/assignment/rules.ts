import { MATERIAL_CONTENT_TYPES } from '@/lib/material/files';
import type { AssignmentDto, AssignmentWindow } from './types';

/** Longitud máxima de un enlace de entrega (el CHECK de `assignment_submission.link_url`). */
export const MAX_LINK_LENGTH = 2048;

/** Tipos de archivo de una entrega: los del material salvo SVG (`AssetTypePolicy.ASSIGNMENT_SUBMISSION`); sin vídeo. */
export const SUBMISSION_CONTENT_TYPES: ReadonlySet<string> = new Set([...MATERIAL_CONTENT_TYPES].filter((t) => t !== 'image/svg+xml'));

/** ¿Es un `https:` navegable? Para decidir si un enlace escrito por el estudiante se vuelve `<a>` (nunca `javascript:` ni `data:`). */
export function isHttpsUrl(url: string | null | undefined): url is string {
  if (!url) return false;
  try { return new URL(url).protocol === 'https:'; } catch { return false; }
}

type Dates = Pick<AssignmentDto, 'openAt' | 'dueAt' | 'cutoffAt'>;
const ms = (iso: string | null) => (iso === null ? null : Date.parse(iso));

/**
 * Ventana de entrega con las mismas fronteras que `AssignmentRules.window`: antes de `openAt` NOT_OPEN; pasado `cutoffAt` CLOSED;
 * pasado `dueAt` LATE; si no, OPEN. Los extremos exactos pertenecen al estado anterior (due exacto = OPEN, cutoff exacto = LATE).
 */
export function windowState(now: Date | number, dates: Dates): AssignmentWindow {
  const t = typeof now === 'number' ? now : now.getTime();
  const open = ms(dates.openAt), due = ms(dates.dueAt), cutoff = ms(dates.cutoffAt);
  if (open !== null && t < open) return 'NOT_OPEN';
  if (cutoff !== null && t > cutoff) return 'CLOSED';
  if (due !== null && t > due) return 'LATE';
  return 'OPEN';
}

/**
 * ¿Puede quien mira entregar o reemplazar su entrega? No si edita el curso o califica, si el curso es de solo lectura (periodo cerrado), si ya está
 * calificada o si la ventana no admite entregas.
 * La ventana es la que evaluó el SERVIDOR (`dto.window`): el reloj del dispositivo no la adelanta (un reloj adelantado ocultaría un
 * formulario que el servidor aún acepta). Los cambios de ventana llegan releyendo la tarea (ver `nextBoundary`).
 */
export function canEditSubmission(dto: AssignmentDto): boolean {
  if (dto.canGrade || dto.canEdit || dto.readOnly) return false;
  if (dto.submission?.gradedAt) return false;
  return dto.window === 'OPEN' || dto.window === 'LATE';
}

/** Primera frontera de la ventana (apertura, fecha de entrega o cierre) posterior a `after` (ms), o `null` si ya pasaron todas. */
export function nextBoundary(dates: Dates, after: number): number | null {
  const next = [ms(dates.openAt), ms(dates.dueAt), ms(dates.cutoffAt)].filter((t): t is number => t !== null && Number.isFinite(t) && t > after);
  return next.length === 0 ? null : Math.min(...next);
}

// Espacio en blanco como en `AssignmentRules.wordCount`: Character.isWhitespace (\t \n \v \f \r, U+001C–001F, espacio Unicode) o isSpaceChar (\p{Z}).
const SEPARATORS = /[\t\n\u000B\f\r\u001C-\u001F\p{Z}]+/u;

/** Palabras separadas por espacio en blanco o separadores Unicode (NBSP, U+2003, U+3000…); nulo o solo separadores ⇒ 0. */
export function wordCount(text: string | null | undefined): number {
  if (!text) return 0;
  return text.split(SEPARATORS).filter((w) => w.length > 0).length;
}

export type SubmissionIssue = 'empty' | 'tooManyWords' | 'tooManyFiles' | 'linkNotHttps' | 'typeNotAllowed' | 'fileTooLarge';

export interface SubmissionDraft { text: string; linkUrl: string; files: ReadonlyArray<{ contentType: string; sizeBytes?: number }> }

/** Enlace de entrega: solo https con host, sin credenciales y ≤ 2048 caracteres (como `AssignmentRules.requireLink`). */
function isHttpsLink(raw: string): boolean {
  if (raw.length === 0 || raw.length > MAX_LINK_LENGTH) return false;
  try {
    const u = new URL(raw);
    return u.protocol === 'https:' && u.hostname !== '' && u.username === '' && u.password === '';
  } catch { return false; }
}

/**
 * Primer problema de la entrega o `null` si es válida. Solo cuentan los tipos de entrega que la tarea acepta (lo demás no se
 * envía). El backend repite estas reglas: esto solo evita viajes inútiles.
 */
export function validateSubmission(dto: AssignmentDto, draft: SubmissionDraft): SubmissionIssue | null {
  const text = dto.acceptText ? draft.text.trim() : '';
  const link = dto.acceptLink ? draft.linkUrl.trim() : '';
  const files = dto.acceptFiles ? draft.files : [];
  if (text === '' && link === '' && files.length === 0) return 'empty';
  if (files.length > dto.maxFiles) return 'tooManyFiles';
  if (files.some((f) => !SUBMISSION_CONTENT_TYPES.has(f.contentType.split(';')[0]!.trim().toLowerCase()))) return 'typeNotAllowed';
  if (files.some((f) => f.sizeBytes !== undefined && (f.sizeBytes <= 0 || f.sizeBytes > dto.maxFileBytes))) return 'fileTooLarge';
  if (dto.maxWords !== null && wordCount(text) > dto.maxWords) return 'tooManyWords';
  if (link !== '' && !isHttpsLink(link)) return 'linkNotHttps';
  return null;
}

/**
 * Puntos tecleados → número para `GradeInput.points`: acepta coma o punto decimal, a lo más dos decimales, finito y ≥ 0; si no, `null`.
 * (El tope `maxPoints` lo valida quien llama con la tarea.)
 */
export function normalizePoints(input: string | number): number | null {
  if (typeof input === 'number') {
    if (!Number.isFinite(input) || input < 0) return null;
    return Math.abs(Math.round(input * 100) / 100 - input) < 1e-9 ? input : null;
  }
  const s = input.trim().replace(',', '.');
  if (!/^\d+(\.\d{1,2})?$/.test(s)) return null;
  return Number(s);
}
