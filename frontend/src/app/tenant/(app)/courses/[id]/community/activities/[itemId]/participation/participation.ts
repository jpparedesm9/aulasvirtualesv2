import type { ParticipationRow } from '@/lib/community/types';

export type SortKey = 'name' | 'participation' | 'late';

/**
 * Orden de las filas YA cargadas. El servidor pagina por (nombre, id) y no ordena por otra cosa: `name` conserva ese orden y los otros
 * dos reordenan solo lo que hay en pantalla (de mayor a menor; a igual valor, el orden del servidor, porque `sort` es estable).
 */
export function sortRows(rows: readonly ParticipationRow[], key: SortKey): ParticipationRow[] {
  if (key === 'name') return [...rows];
  const score = (r: ParticipationRow) => (key === 'late' ? r.late : r.topics + r.replies);
  return [...rows].sort((a, b) => score(b) - score(a));
}
