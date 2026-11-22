import type { LaunchView, ScoStatus } from './types';

/**
 * File: scorm/cmi.ts
 *
 * Lo que el aula sabe del CMI de un módulo durante una visita: el del lanzamiento más lo que el módulo guardó después. Sirve para volver a
 * un módulo ya visitado (`navigate`) o recargar la contenedora sin perder lo hecho en esta visita, y para el estado del índice. Imita lo
 * mínimo de `CmiNormalizer.launchCmi` del backend: `session_time` es de solo escritura (no vuelve al módulo) y `entry` se recalcula.
 */

type Version = LaunchView['version'];

const WRITE_ONLY = new Set(['cmi.core.session_time', 'cmi.session_time']);
const present = (v: string | undefined) => v != null && v.trim() !== '';

/**
 * Function: mergeCmi
 *
 * El CMI tras aplicar `changes` (solo elementos `cmi.*`), con `entry` como lo calcularía el lanzamiento: `resume` si el módulo salió con
 * `suspend` o, sin salida declarada, si guardó datos de suspensión o ubicación; si no, vacío. Los elementos de solo escritura
 * (`session_time`) no se guardan.
 */
export function mergeCmi(version: Version, cmi: Record<string, string>, changes: Record<string, string>): Record<string, string> {
  const out = { ...cmi };
  let changed = false;
  for (const [k, v] of Object.entries(changes)) {
    if (!k.startsWith('cmi.') || WRITE_ONLY.has(k)) continue;
    out[k] = v;
    changed = true;
  }
  if (!changed) return out;
  const v12 = version === '1.2';
  const exit = (out[v12 ? 'cmi.core.exit' : 'cmi.exit'] ?? '').trim();
  const resume = exit === 'suspend' || (exit === '' && (present(out['cmi.suspend_data']) || present(out[v12 ? 'cmi.core.lesson_location' : 'cmi.location'])));
  out[v12 ? 'cmi.core.entry' : 'cmi.entry'] = resume ? 'resume' : '';
  return out;
}

/**
 * Function: scoStatus
 *
 * El estado de un módulo que ya guardó algo (nunca `NOT_STARTED`), con el mismo mapeo que el backend.
 */
export function scoStatus(version: Version, cmi: Record<string, string>): ScoStatus {
  if (version === '1.2') {
    switch (cmi['cmi.core.lesson_status']) {
      case 'passed': return 'PASSED';
      case 'failed': return 'FAILED';
      case 'completed': return 'COMPLETED';
      default: return 'IN_PROGRESS';
    }
  }
  const success = cmi['cmi.success_status'];
  if (success === 'passed') return 'PASSED';
  if (success === 'failed') return 'FAILED';
  return cmi['cmi.completion_status'] === 'completed' ? 'COMPLETED' : 'IN_PROGRESS';
}
