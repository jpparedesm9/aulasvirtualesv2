'use client';
import { useQuery } from '@tanstack/react-query';
import { userImportApi } from './api';
import { isActiveImport, type UserImportJob } from './types';

export const userImportsKey = ['user-imports'] as const;
const POLL_MS = 3000;

/**
 * El trabajo que sigue el diálogo: el recién lanzado (`started`) o, si no, el activo de la institución al abrir (así se retoma una carga
 * en curso). Se sondea cada 3 s mientras está en cola o en marcha y se deja de sondear al terminar. `checking`: aún no se sabe si hay
 * un trabajo activo. La lista no se guarda en caché (`gcTime: 0`): cada apertura pregunta de nuevo.
 */
export function useActiveImport(started: UserImportJob | null) {
  const list = useQuery({ queryKey: userImportsKey, queryFn: userImportApi.list, enabled: started === null, gcTime: 0 });
  const tracked = started ?? list.data?.find((j) => isActiveImport(j.status)) ?? null;
  const polled = useQuery({
    queryKey: [...userImportsKey, tracked?.id],
    queryFn: () => userImportApi.get(tracked!.id),
    enabled: tracked !== null,
    initialData: tracked ?? undefined,
    refetchInterval: (q) => (q.state.data && isActiveImport(q.state.data.status) ? POLL_MS : false),
  });
  return { job: tracked ? polled.data ?? tracked : null, checking: started === null && list.isPending };
}
