/**
 * File: scorm/protocol.ts
 *
 * Mensajes `postMessage` entre la página del aula y la contenedora (`/player/<token>`). El frontend copia este archivo tal cual (Tarea 12):
 * si cambia aquí, cambia allí.
 *
 * - La contenedora solo acepta mensajes con `event.origin` igual al origen del aula firmado en el token y `event.source === window.parent`,
 *   y siempre envía con `postMessage(mensaje, origenDelAula)`.
 * - Al arrancar envía `ready`; el aula responde con `init`. `navigate` cambia de módulo (antes se envía lo pendiente del anterior).
 * - `seq`: el aula manda el `seq` guardado del módulo; la contenedora suma 1 en cada `commit` o `terminate` que envía.
 * - `changes`: los elementos CMI que el módulo cambió con `SetValue`/`LMSSetValue` desde el envío anterior (el último valor de cada uno).
 * - En `REVIEW` y `PREVIEW` no se envía `commit` y `terminate` va con `changes` vacío: el aula nunca guarda fuera de `NORMAL`.
 * - `error`: `load` (el inicio no es una ruta válida del paquete), `api` (la API SCORM no arrancó) o `missing` (el archivo de inicio no
 *   está en el paquete: la contenedora lo sondea con `HEAD` al abrir el módulo y responde 404).
 */
/**
 * Type: ScormVersion
 *
 * Versión del estándar del paquete.
 */
export type ScormVersion = '1.2' | '2004';
/**
 * Type: LaunchMode
 *
 * Modo de lanzamiento: solo en `NORMAL` el aula guarda lo que haga el módulo.
 */
export type LaunchMode = 'NORMAL' | 'REVIEW' | 'PREVIEW';

/**
 * Interface: LoadMessage
 *
 * Del aula a la contenedora.
 */
export interface LoadMessage {
  type: 'init' | 'navigate';
  version: ScormVersion;
  mode: LaunchMode;
  /** `launchPath`: el inicio relativo al paquete (`href` con sus `parameters`), tal como lo da el lanzamiento. */
  sco: { id: string; launchPath: string };
  /** El CMI de lanzamiento, plano (`elemento → valor`). */
  cmi: Record<string, string>;
  seq: number;
}

export type ToPlayer = LoadMessage;

/**
 * Type: ToAula
 *
 * De la contenedora al aula.
 */
export type ToAula =
  | { type: 'ready' }
  | { type: 'commit' | 'terminate'; scoId: string; seq: number; changes: Record<string, string> }
  | { type: 'error'; code: 'load' | 'api' | 'missing' };

/**
 * Function: isToPlayer
 *
 * ¿Es `data` un mensaje del aula bien formado?
 */
export function isToPlayer(data: unknown): data is ToPlayer {
  if (typeof data !== 'object' || data === null) return false;
  const m = data as Record<string, unknown>;
  if (m.type !== 'init' && m.type !== 'navigate') return false;
  if (m.version !== '1.2' && m.version !== '2004') return false;
  if (m.mode !== 'NORMAL' && m.mode !== 'REVIEW' && m.mode !== 'PREVIEW') return false;
  if (typeof m.seq !== 'number' || !Number.isSafeInteger(m.seq) || m.seq < 0) return false;
  const sco = m.sco as Record<string, unknown> | null;
  if (typeof sco !== 'object' || sco === null || typeof sco.id !== 'string' || typeof sco.launchPath !== 'string') return false;
  if (typeof m.cmi !== 'object' || m.cmi === null || Array.isArray(m.cmi)) return false;
  return Object.values(m.cmi as Record<string, unknown>).every((v) => typeof v === 'string');
}
