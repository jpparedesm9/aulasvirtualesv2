/**
 * File: scorm/browser-storage.ts
 *
 * Lo que el autoguardado del reproductor SCORM deja en el navegador (`scorm:<attemptId>:<scoId>`, ver `autosave.ts`) y cómo se borra.
 * Módulo aparte y sin dependencias: lo importa el cierre de sesión del shell (todas las rutas) sin arrastrar el autoguardado.
 *
 * Cada copia lleva `courseId` e `itemId` (así se encuentran las de una actividad antes de saber el intento, para enviarlas antes del
 * lanzamiento), el `seq` del último `commit`, los cambios fusionados desde el último guardado confirmado, si hubo `terminate` y la hora.
 */

/**
 * Type: EnumerableStorage
 *
 * Lo que hace falta para recorrer todas las claves (`localStorage`).
 */
export type EnumerableStorage = Pick<Storage, 'getItem' | 'removeItem' | 'key' | 'length'>;

/**
 * Interface: ScormCopy
 *
 * Copia local de un `commit` sin confirmar de un módulo.
 */
export interface ScormCopy { courseId: string; itemId: string; seq: number; changes: Record<string, string>; terminate: boolean; at: number }

/**
 * Constant: SCORM_STORAGE_MAX_AGE_MS
 *
 * Lo que una copia sin confirmar puede quedarse en el navegador (equipos compartidos): 24 h.
 */
export const SCORM_STORAGE_MAX_AGE_MS = 24 * 60 * 60 * 1000;
const PREFIX = 'scorm:';

/**
 * Function: scormStorageKey
 *
 * Clave de la copia de un módulo de un intento: `scorm:<attemptId>:<scoId>`.
 */
export const scormStorageKey = (attemptId: string, scoId: string) => `${PREFIX}${attemptId}:${scoId}`;

const isChanges = (v: unknown): v is Record<string, string> =>
  typeof v === 'object' && v !== null && !Array.isArray(v) && Object.values(v as Record<string, unknown>).every((x) => typeof x === 'string');

/**
 * Function: freshCopy
 *
 * Una copia válida y escrita hace menos de 24 h (las sin hora o ilegibles cuentan como viejas).
 */
export function freshCopy(raw: string | null, now: number): ScormCopy | null {
  let c: Partial<ScormCopy> | null;
  try { c = JSON.parse(raw ?? 'null'); } catch { return null; }
  if (!c || typeof c !== 'object') return null;
  if (typeof c.courseId !== 'string' || typeof c.itemId !== 'string' || typeof c.seq !== 'number' || !Number.isSafeInteger(c.seq) || c.seq < 1) return null;
  if (!isChanges(c.changes) || typeof c.at !== 'number' || Math.abs(now - c.at) > SCORM_STORAGE_MAX_AGE_MS) return null;
  return { courseId: c.courseId, itemId: c.itemId, seq: c.seq, changes: c.changes, terminate: c.terminate === true, at: c.at };
}

/** Las claves que empiezan por `prefix` (se copian antes de borrar: borrar cambia los índices). */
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
 * Function: readScormCopies
 *
 * Las copias frescas que cumplen `match`, con su intento y su módulo (de la clave).
 */
export function readScormCopies(storage: EnumerableStorage | null | undefined, now: number, match: (c: ScormCopy, attemptId: string) => boolean): { attemptId: string; scoId: string; copy: ScormCopy }[] {
  if (!storage) return [];
  const out: { attemptId: string; scoId: string; copy: ScormCopy }[] = [];
  try {
    for (const key of keysWith(storage, PREFIX)) {
      const [attemptId, scoId] = key.slice(PREFIX.length).split(':');
      const copy = freshCopy(storage.getItem(key), now);
      if (attemptId && scoId && copy && match(copy, attemptId)) out.push({ attemptId, scoId, copy });
    }
  } catch { /* ídem */ }
  return out;
}

/** Borra las copias de un intento (terminado, abierto en revisión o en vista previa). */
export function clearAttemptScormStorage(storage: EnumerableStorage | null | undefined, attemptId: string) {
  removeAll(storage, `${PREFIX}${attemptId}:`);
}

/** Borra las copias de todos los intentos (al cerrar sesión). */
export function clearAllScormStorage(storage: EnumerableStorage | null | undefined) {
  removeAll(storage, PREFIX);
}

/** Borra las copias de más de 24 h (o ilegibles, o sin hora) de todos los intentos. */
export function pruneScormStorage(storage: EnumerableStorage | null | undefined, now: number = Date.now()) {
  removeAll(storage, PREFIX, (k) => freshCopy(storage!.getItem(k), now) != null);
}
