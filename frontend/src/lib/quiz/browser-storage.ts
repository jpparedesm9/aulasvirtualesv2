import type { QuizResponse } from './types';

/**
 * File: quiz/browser-storage.ts
 *
 * Lo que el autoguardado de los cuestionarios deja en el navegador (`quiz:<attemptId>:<position>`, ver `autosave.ts`) y cómo se borra.
 * Módulo aparte y sin dependencias: lo importan el cierre de sesión de los shells (todas las rutas) sin arrastrar el autoguardado.
 */

/**
 * Type: EnumerableStorage
 *
 * Lo que hace falta para recorrer todas las claves (`localStorage`).
 */
export type EnumerableStorage = Pick<Storage, 'getItem' | 'removeItem' | 'key' | 'length'>;

/**
 * Constant: QUIZ_STORAGE_MAX_AGE_MS
 *
 * Lo que una respuesta sin confirmar puede quedarse en el navegador (24 h).
 */
export const QUIZ_STORAGE_MAX_AGE_MS = 24 * 60 * 60 * 1000;
const PREFIX = 'quiz:';

/**
 * Function: freshEntry
 *
 * Una entrada guardada: válida y escrita hace menos de `QUIZ_STORAGE_MAX_AGE_MS` (las sin hora, de antes de este cambio, cuentan como viejas; una hora más de 24 h en el futuro tampoco vale).
 */
export function freshEntry(raw: string | null, now: number): { response: QuizResponse | null; seq?: number } | null {
  let saved: { response?: QuizResponse | null; seq?: number; at?: unknown } | null;
  try { saved = JSON.parse(raw ?? 'null'); } catch { return null; }
  if (!saved || typeof saved !== 'object' || !('response' in saved)) return null;
  if (typeof saved.at !== 'number' || now - saved.at > QUIZ_STORAGE_MAX_AGE_MS || saved.at - now > QUIZ_STORAGE_MAX_AGE_MS) return null;
  return { response: saved.response ?? null, seq: saved.seq };
}

/**
 * Function: keysWith
 *
 * Las claves que empiezan por `prefix` (se copian antes de borrar: borrar cambia los índices).
 */
function keysWith(storage: EnumerableStorage, prefix: string): string[] {
  const out: string[] = [];
  for (let i = 0; i < storage.length; i++) {
    const k = storage.key(i);
    if (k?.startsWith(prefix)) out.push(k);
  }
  return out;
}

function removeAll(storage: EnumerableStorage | null | undefined, prefix: string, keep: (key: string) => boolean = () => false) {
  if (!storage) return;
  try {
    for (const k of keysWith(storage, prefix)) if (!keep(k)) storage.removeItem(k);
  } catch { /* sin permiso (navegación privada): no hay nada que borrar */ }
}

/**
 * Function: clearAttemptStorage
 *
 * Borra lo que quedó en el navegador de un intento (p. ej. al verlo ya enviado).
 */
export function clearAttemptStorage(storage: EnumerableStorage | null | undefined, attemptId: string) {
  removeAll(storage, `${PREFIX}${attemptId}:`);
}

/**
 * Function: clearAllQuizStorage
 *
 * Borra las respuestas sin confirmar de todos los intentos (al cerrar sesión).
 */
export function clearAllQuizStorage(storage: EnumerableStorage | null | undefined) {
  removeAll(storage, PREFIX);
}

/**
 * Function: hasPendingQuizAnswers
 *
 * Si quedan respuestas sin confirmar recientes (de menos de 24 h) en el navegador: el cierre de sesión las borraría.
 */
export function hasPendingQuizAnswers(storage: EnumerableStorage | null | undefined, now: number = Date.now()): boolean {
  if (!storage) return false;
  try {
    return keysWith(storage, PREFIX).some((k) => freshEntry(storage.getItem(k), now) != null);
  } catch {
    return false;
  }
}

/**
 * Function: pruneQuizStorage
 *
 * Borra las entradas de más de 24 h (o ilegibles, o sin hora) de todos los intentos.
 */
export function pruneQuizStorage(storage: EnumerableStorage | null | undefined, now: number = Date.now()) {
  removeAll(storage, PREFIX, (k) => freshEntry(storage!.getItem(k), now) != null);
}

/**
 * Function: browserStorage
 *
 * `localStorage` si existe y se puede usar (en navegación privada puede lanzar).
 */
export function browserStorage(): Storage | null {
  try {
    return typeof window !== 'undefined' && window.localStorage ? window.localStorage : null;
  } catch {
    return null;
  }
}
