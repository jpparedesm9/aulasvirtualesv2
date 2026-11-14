import { normalizePoints } from '@/lib/assignment/rules';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';
import type { AttemptMethod, CompletionRule, ScormActivity, ScormPatch, ScoreMethod } from './types';

/** Mismos topes que el servidor (`ScormService`). */
export const SETTINGS_LIMITS = { title: 255, attempts: 10, maxPoints: 1000 } as const;
/** Valor del selector de intentos sin tope. */
export const UNLIMITED = 'unlimited';

/** El formulario: textos tal como se escriben (fechas `datetime-local`, nota con coma o punto). */
export interface SettingsState {
  title: string; openAt: string; closeAt: string; /** `'1'`…`'10'` o {@link UNLIMITED}. */ attempts: string;
  scoreMethod: ScoreMethod; attemptMethod: AttemptMethod; maxPoints: string; completion: CompletionRule;
}

/** Campos que pueden llevar error, en orden visual (el primero con error recibe el foco). */
export const SETTINGS_FIELDS = ['title', 'openAt', 'closeAt', 'maxAttempts', 'scoreMethod', 'attemptMethod', 'maxPoints', 'completion'] as const;
export type SettingsField = (typeof SETTINGS_FIELDS)[number];
/** Campo → motivo (los del servidor: `length`, `range`, `beforeOpen`, `invalid`…). */
export type SettingsErrors = Partial<Record<SettingsField, string>>;

export function settingsFrom(a: Pick<ScormActivity, 'title' | 'settings'>): SettingsState {
  const s = a.settings;
  return {
    title: a.title, openAt: toLocalInput(s.openAt), closeAt: toLocalInput(s.closeAt), attempts: s.maxAttempts === null ? UNLIMITED : String(s.maxAttempts),
    scoreMethod: s.scoreMethod, attemptMethod: s.attemptMethod, maxPoints: String(s.maxPoints), completion: s.completion,
  };
}

/** Las reglas del servidor, antes de enviar: título, fechas en orden y nota en (0, 1000] con 2 decimales. */
export function validateSettings(s: SettingsState): SettingsErrors {
  const e: SettingsErrors = {};
  const title = s.title.trim();
  if (!title || title.length > SETTINGS_LIMITS.title) e.title = 'length';
  const open = toIsoOrNull(s.openAt);
  const close = toIsoOrNull(s.closeAt);
  if (s.openAt && !open) e.openAt = 'invalid';
  if (s.closeAt && !close) e.closeAt = 'invalid';
  else if (open && close && new Date(open).getTime() >= new Date(close).getTime()) e.closeAt = 'beforeOpen';
  const points = normalizePoints(s.maxPoints);
  if (points === null || points <= 0 || points > SETTINGS_LIMITS.maxPoints) e.maxPoints = 'range';
  return e;
}

/**
 * El `PATCH` con SOLO lo que cambió respecto de lo guardado: un campo ausente no se toca y `null` lo quita (fechas e intentos). Así
 * guardar no pisa lo que otra persona cambió en un campo que esta no tocó.
 */
export function toPatch(s: SettingsState, initial: SettingsState): ScormPatch {
  const p: ScormPatch = {};
  if (s.title.trim() !== initial.title.trim()) p.title = s.title.trim();
  if (s.openAt !== initial.openAt) p.openAt = toIsoOrNull(s.openAt);
  if (s.closeAt !== initial.closeAt) p.closeAt = toIsoOrNull(s.closeAt);
  if (s.attempts !== initial.attempts) p.maxAttempts = s.attempts === UNLIMITED ? null : Number(s.attempts);
  if (s.scoreMethod !== initial.scoreMethod) p.scoreMethod = s.scoreMethod;
  if (s.attemptMethod !== initial.attemptMethod) p.attemptMethod = s.attemptMethod;
  if (normalizePoints(s.maxPoints) !== normalizePoints(initial.maxPoints)) p.maxPoints = normalizePoints(s.maxPoints)!;
  if (s.completion !== initial.completion) p.completion = s.completion;
  return p;
}
