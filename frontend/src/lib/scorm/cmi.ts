import type { LaunchView, ScoStatus } from './types';

/**
 * File: scorm/cmi.ts
 *
 * What the classroom knows of a module's CMI during a visit: the launch one plus what the module saved afterwards. It serves to return to
 * an already visited module (`navigate`) or reload the container without losing what was done in this visit, and for the index status. It imitates the
 * minimum of the backend's `CmiNormalizer.launchCmi`: `session_time` is write-only (it does not return to the module) and `entry` is recalculated.
 */

type Version = LaunchView['version'];

const WRITE_ONLY = new Set(['cmi.core.session_time', 'cmi.session_time']);
const present = (v: string | undefined) => v != null && v.trim() !== '';

/**
 * Function: mergeCmi
 *
 * The CMI after applying `changes` (only `cmi.*` elements), with `entry` as the launch would compute it: `resume` if the module exited with
 * `suspend` or, without a declared exit, if it saved suspend or location data; otherwise empty. Write-only elements
 * (`session_time`) are not stored.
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
 * The status of a module that already saved something (never `NOT_STARTED`), with the same mapping as the backend.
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
