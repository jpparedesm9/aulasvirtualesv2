/**
 * File: scorm/protocol.ts
 *
 * `postMessage` messages between the classroom page and the container (`/player/<token>`). The frontend copies this file as-is (Task 12):
 * if it changes here, it changes there.
 *
 * - The container only accepts messages whose `event.origin` equals the classroom origin signed in the token and `event.source === window.parent`,
 *   and always sends with `postMessage(message, classroomOrigin)`.
 * - On startup it sends `ready`; the classroom replies with `init`. `navigate` switches module (what is pending from the previous one is sent first).
 * - `seq`: the classroom sends the module's saved `seq`; the container adds 1 on each `commit` or `terminate` it sends.
 * - `changes`: the CMI elements the module changed with `SetValue`/`LMSSetValue` since the previous send (the last value of each).
 * - In `REVIEW` and `PREVIEW` no `commit` is sent and `terminate` goes with empty `changes`: the classroom never saves outside `NORMAL`.
 * - `error`: `load` (the start is not a valid package path), `api` (the SCORM API did not start) or `missing` (the start file is not
 *   in the package: the container probes it with `HEAD` when opening the module and gets a 404).
 */
/**
 * Type: ScormVersion
 *
 * Version of the package's standard.
 */
export type ScormVersion = '1.2' | '2004';
/**
 * Type: LaunchMode
 *
 * Launch mode: only in `NORMAL` does the classroom save what the module does.
 */
export type LaunchMode = 'NORMAL' | 'REVIEW' | 'PREVIEW';

/**
 * Interface: LoadMessage
 *
 * From the classroom to the container.
 */
export interface LoadMessage {
  type: 'init' | 'navigate';
  version: ScormVersion;
  mode: LaunchMode;
  /** `launchPath`: the start relative to the package (`href` with its `parameters`), as the launch provides it. */
  sco: { id: string; launchPath: string };
  /** The launch CMI, flat (`element → value`). */
  cmi: Record<string, string>;
  seq: number;
}

export type ToPlayer = LoadMessage;

/**
 * Type: ToAula
 *
 * From the container to the classroom.
 */
export type ToAula =
  | { type: 'ready' }
  | { type: 'commit' | 'terminate'; scoId: string; seq: number; changes: Record<string, string> }
  | { type: 'error'; code: 'load' | 'api' | 'missing' };

/**
 * Function: isToPlayer
 *
 * Is `data` a well-formed message from the classroom?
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
