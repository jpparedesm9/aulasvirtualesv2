'use client';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { userImportApi } from './api';
import { isActiveImport, type UserImportJob } from './types';

export const userImportsKey = ['user-imports'] as const;
const POLL_MS = 3000;
/** Terminado el trabajo, las bienvenidas siguen saliendo a su ritmo: se releen más despacio hasta que se asientan todas. */
const WELCOME_POLL_MS = 15_000;

const welcomesPending = (j: UserImportJob) => j.welcomesDelivered + j.welcomesFailed < j.welcomesQueued;

/** Cada 3 s mientras está en cola o en marcha; cada 15 s mientras queden bienvenidas sin asentar; si no, nada. */
function pollInterval(j: UserImportJob | undefined): number | false {
  if (!j) return false;
  if (isActiveImport(j.status)) return POLL_MS;
  return welcomesPending(j) ? WELCOME_POLL_MS : false;
}

/**
 * El trabajo que sigue el diálogo: el recién lanzado (`started`) o, si no, el activo de la institución al abrir (así se retoma una carga
 * en curso). Una vez adoptado se sigue SOLO por su id: la lista deja de leerse, y una relectura de la lista (p. ej. al reconectar) ya no
 * puede soltarlo cuando termina. Se lee mientras el diálogo está abierto (el hook vive en su contenido) según {@link pollInterval}.
 * `checking`: aún no se sabe si hay un trabajo activo. `pollFailed`: la última lectura falló; se conserva el último estado y se reintenta
 * en la pasada siguiente (sin reintentos propios: el sondeo ya lo es). `lastFinished`: sin trabajo que seguir, la carga terminada más
 * reciente de la lista (la lista viene ordenada de más reciente a más antigua), para volver a su resumen y su informe tras cerrar el diálogo.
 */
export function useActiveImport(started: UserImportJob | null) {
  const [adopted, setAdopted] = useState<UserImportJob | null>(null);
  const list = useQuery({ queryKey: userImportsKey, queryFn: userImportApi.list, enabled: started === null && adopted === null, gcTime: 0, refetchOnReconnect: false });
  const found = list.data?.find((j) => isActiveImport(j.status)) ?? null;
  // Adopción durante el render (patrón de React para estado derivado): no hace falta un efecto ni un render intermedio sin trabajo.
  if (started === null && adopted === null && found !== null) setAdopted(found);
  const tracked = started ?? adopted ?? found;
  const polled = useQuery({
    queryKey: [...userImportsKey, tracked?.id],
    queryFn: () => userImportApi.get(tracked!.id),
    enabled: tracked !== null,
    initialData: tracked ?? undefined,
    retry: false,
    refetchInterval: (q) => pollInterval(q.state.data),
  });
  const lastFinished = tracked === null ? list.data?.find((j) => !isActiveImport(j.status)) ?? null : null;
  return {
    job: tracked ? polled.data ?? tracked : null,
    checking: tracked === null && started === null && list.isPending,
    pollFailed: tracked !== null && polled.isError,
    lastFinished,
  };
}
