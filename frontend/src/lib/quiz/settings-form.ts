import { normalizePoints } from '@/lib/assignment/rules';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';
import type { GradeMethod, Paging, QuizDto, QuizPatch, ReviewMoment } from './types';

/** Mismos topes que el servidor (`QuizService`). */
export const SETTINGS_LIMITS = { title: 255, password: 50, timeLimit: 600, attempts: 10, maxPoints: 1000 } as const;
/** Valor del selector de intentos sin tope. */
export const UNLIMITED = 'unlimited';

/** Lo que el estudiante ve en un momento de la revisión, además de la nota. */
export type ReviewExtras = Omit<ReviewMoment, 'marks'>;

/** El formulario de la configuración: textos tal como se escriben (fechas `datetime-local`, números con coma o punto). */
export interface SettingsState {
  title: string; openAt: string; closeAt: string;
  /** Vacío: sin límite de tiempo. */ timeLimit: string;
  /** `'1'`…`'10'` o {@link UNLIMITED}. */ attempts: string;
  gradeMethod: GradeMethod; maxPoints: string; password: string; shuffleQuestions: boolean; shuffleOptions: boolean; paging: Paging;
  /** «Nota solo después del cierre»: `review.afterAttempt.marks = false`. Exige fecha de cierre. */ marksOnlyAfterClose: boolean;
  afterAttempt: ReviewExtras; afterClose: ReviewExtras;
}

/** Campos del formulario que pueden llevar un error, en orden visual (el primero con error recibe el foco). */
export const SETTINGS_FIELDS = ['title', 'openAt', 'closeAt', 'timeLimit', 'maxAttempts', 'gradeMethod', 'maxPoints', 'password', 'paging', 'review'] as const;
export type SettingsField = (typeof SETTINGS_FIELDS)[number];
/** Campo → motivo (los del servidor: `length`, `range`, `beforeOpen`, `needsCloseDate`, `invalid`…). */
export type SettingsErrors = Partial<Record<SettingsField, string>>;

/** Campo del cuerpo del servidor → campo del formulario. */
export const SERVER_SETTINGS_FIELD: Record<string, SettingsField> = {
  title: 'title', openAt: 'openAt', closeAt: 'closeAt', timeLimitMinutes: 'timeLimit', maxAttempts: 'maxAttempts', gradeMethod: 'gradeMethod',
  maxPoints: 'maxPoints', password: 'password', paging: 'paging', review: 'review',
};

const extras = ({ correctness, rightAnswer, feedback }: ReviewMoment): ReviewExtras => ({ correctness, rightAnswer, feedback });

export function settingsFrom(q: QuizDto): SettingsState {
  return {
    title: q.title, openAt: toLocalInput(q.openAt), closeAt: toLocalInput(q.closeAt), timeLimit: q.timeLimitMinutes ? String(q.timeLimitMinutes) : '',
    attempts: q.maxAttempts === null ? UNLIMITED : String(q.maxAttempts), gradeMethod: q.gradeMethod, maxPoints: String(q.maxPoints), password: q.password ?? '',
    shuffleQuestions: q.shuffleQuestions, shuffleOptions: q.shuffleOptions, paging: q.paging, marksOnlyAfterClose: !q.review.afterAttempt.marks,
    afterAttempt: extras(q.review.afterAttempt), afterClose: extras(q.review.afterClose),
  };
}

const wholeNumber = (s: string): number | null => (/^\d+$/.test(s.trim()) ? Number(s.trim()) : null);

/** Las reglas del servidor, antes de enviar: título, fechas en orden, tiempo 1–600, nota (0, 1000] con 2 decimales, clave ≤ 50 y la nota tras el cierre. */
export function validateSettings(s: SettingsState): SettingsErrors {
  const e: SettingsErrors = {};
  const title = s.title.trim();
  if (!title || title.length > SETTINGS_LIMITS.title) e.title = 'length';
  const open = toIsoOrNull(s.openAt);
  const close = toIsoOrNull(s.closeAt);
  if (s.openAt && !open) e.openAt = 'invalid';
  if (s.closeAt && !close) e.closeAt = 'invalid';
  else if (open && close && new Date(open).getTime() >= new Date(close).getTime()) e.closeAt = 'beforeOpen';
  if (s.timeLimit.trim() !== '') {
    const minutes = wholeNumber(s.timeLimit);
    if (minutes === null || minutes < 1 || minutes > SETTINGS_LIMITS.timeLimit) e.timeLimit = 'range';
  }
  const points = normalizePoints(s.maxPoints);
  if (points === null || points <= 0 || points > SETTINGS_LIMITS.maxPoints) e.maxPoints = 'range';
  if (s.password.trim().length > SETTINGS_LIMITS.password) e.password = 'length';
  if (s.marksOnlyAfterClose && !close) e.review = 'needsCloseDate';
  return e;
}

/** El `PATCH` con toda la configuración (un formulario válido). La clave vacía la quita; la nota siempre se ve tras el cierre. */
export function toPatch(s: SettingsState): QuizPatch {
  return {
    title: s.title.trim(), openAt: toIsoOrNull(s.openAt), closeAt: toIsoOrNull(s.closeAt),
    timeLimitMinutes: s.timeLimit.trim() === '' ? null : wholeNumber(s.timeLimit), maxAttempts: s.attempts === UNLIMITED ? null : Number(s.attempts),
    gradeMethod: s.gradeMethod, maxPoints: normalizePoints(s.maxPoints)!, password: s.password.trim() || null,
    shuffleQuestions: s.shuffleQuestions, shuffleOptions: s.shuffleOptions, paging: s.paging,
    review: { afterAttempt: { marks: !s.marksOnlyAfterClose, ...s.afterAttempt }, afterClose: { marks: true, ...s.afterClose } },
  };
}
