'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { scormApi, scormResultsApi } from './api';
import type { CreateScormInput, LaunchView, PersonDetail, PersonPage, ResultFilter, ScormActivity, ScormCreated, ScormMe, ScormPackage, ScormPatch } from './types';

export { scormAvailabilityKey, useScormAvailability } from './availability';

/** Todo lo de una actividad (configuración, paquetes, vista del estudiante, resultados): invalidarla lo refresca entero. */
export const scormKey = (courseId: string, itemId: string) => ['scorm', courseId, itemId] as const;
export const scormStaffKey = (courseId: string, itemId: string) => [...scormKey(courseId, itemId), 'staff'] as const;
export const scormMeKey = (courseId: string, itemId: string) => [...scormKey(courseId, itemId), 'me'] as const;
export const scormResultsKey = (courseId: string, itemId: string) => [...scormKey(courseId, itemId), 'results'] as const;
const peopleKey = (courseId: string, itemId: string) => [...scormResultsKey(courseId, itemId), 'people'] as const;

/** Cada cuánto se relee el estado de un paquete mientras se procesa. */
export const PROCESSING_POLL_MS = 3_000;

/** Crea la actividad: refresca el material del curso (el ítem nuevo). */
export function useCreateScorm(courseId: string) {
  const qc = useQueryClient();
  return useMutation<ScormCreated, Error, { sectionId: string; input: CreateScormInput }>({
    mutationFn: ({ sectionId, input }) => scormApi.create(courseId, sectionId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['material', courseId] }),
  });
}

const processing = (a: ScormActivity | undefined) => a?.current?.status === 'PROCESSING' || a?.replacement?.status === 'PROCESSING';

/** La actividad para el personal. Se relee cada {@link PROCESSING_POLL_MS} mientras un paquete (vigente o reemplazo) está `PROCESSING`. */
export function useScormStaff(courseId: string, itemId: string, enabled = true) {
  return useQuery<ScormActivity>({
    queryKey: scormStaffKey(courseId, itemId), queryFn: () => scormApi.get(courseId, itemId), enabled,
    refetchInterval: (q) => (processing(q.state.data) ? PROCESSING_POLL_MS : false),
  });
}

/** `PATCH` de la configuración; el título también cambia el material. */
export function useSaveScorm(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<ScormActivity, Error, ScormPatch>({
    mutationFn: (patch) => scormApi.update(courseId, itemId, patch),
    onSuccess: (saved) => {
      qc.setQueryData(scormStaffKey(courseId, itemId), saved);
      return Promise.all([qc.invalidateQueries({ queryKey: scormMeKey(courseId, itemId) }), qc.invalidateQueries({ queryKey: ['material', courseId] })]);
    },
  });
}

/** Un paquete recién subido (vigente o reemplazo): se relee la actividad para verlo `PROCESSING`. */
export function useRefreshScormStaff(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return (_pkg?: ScormPackage) => qc.invalidateQueries({ queryKey: scormStaffKey(courseId, itemId) });
}

/**
 * La vista del estudiante. Se lee de nuevo cada vez que se monta (`refetchOnMount: 'always'`): al volver del reproductor las fechas,
 * los intentos y la nota cambiaron, y una copia vieja ofrecería «Comenzar» sobre un intento ya empezado.
 */
export function useScormMe(courseId: string, itemId: string, enabled = true) {
  return useQuery<ScormMe>({ queryKey: scormMeKey(courseId, itemId), queryFn: () => scormApi.me(courseId, itemId), enabled, refetchOnMount: 'always' });
}

// ---- reproductor

/** Aparte de {@link scormKey} a propósito: invalidar la actividad no debe relanzar (y recargar) el contenido abierto. */
export const scormLaunchKey = (courseId: string, itemId: string, newAttempt: boolean) => ['scorm-launch', courseId, itemId, newAttempt ? 'new' : 'resume'] as const;

/**
 * El lanzamiento del reproductor, pedido **en cada montaje** (`refetchOnMount: 'always'`, sin caché tras desmontar): el token y el estado
 * cambian. Nunca se relanza solo (foco, red): relanzar recarga el contenido. `prepare` corre antes de cada lanzamiento (las copias locales
 * pendientes se envían antes, R7). Usar solo con `isFetchedAfterMount`.
 */
export function useScormLaunch(courseId: string, itemId: string, { newAttempt = false }: { newAttempt?: boolean } = {}, prepare?: () => Promise<void>) {
  return useQuery<LaunchView>({
    queryKey: scormLaunchKey(courseId, itemId, newAttempt),
    queryFn: async () => {
      await prepare?.();
      return scormApi.launch(courseId, itemId, { newAttempt });
    },
    refetchOnMount: 'always', refetchOnWindowFocus: false, refetchOnReconnect: false, staleTime: Infinity, gcTime: 0, retry: false,
  });
}

// ---- resultados del personal

/** La tabla de personas, de 50 en 50 por cursor; cambiar el filtro empieza de nuevo. */
export function useScormResults(courseId: string, itemId: string, filter: ResultFilter, enabled = true) {
  return useInfiniteQuery<PersonPage, Error, { pages: PersonPage[]; pageParams: (string | null)[] }, readonly unknown[], string | null>({
    queryKey: [...peopleKey(courseId, itemId), 'list', filter.group ?? 'ALL', filter.state ?? 'ALL'],
    queryFn: ({ pageParam }) => scormResultsApi.people(courseId, itemId, filter, pageParam),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
    refetchOnMount: 'always',
    enabled,
  });
}

/** Los intentos de una persona; `userId` nulo: sin consulta. */
export function useScormPerson(courseId: string, itemId: string, userId: string | null) {
  return useQuery<PersonDetail>({
    queryKey: [...peopleKey(courseId, itemId), 'one', userId ?? ''], queryFn: () => scormResultsApi.person(courseId, itemId, userId!), enabled: !!userId, refetchOnMount: 'always',
  });
}

/** Borra todos los intentos de una persona: refresca la tabla, la actividad (su recuento) y la vista del estudiante. */
export function useDeleteScormAttempts(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<{ deleted: number }, Error, string>({
    mutationFn: (userId) => scormResultsApi.deleteAttempts(courseId, itemId, userId),
    onSuccess: () => Promise.all([
      qc.invalidateQueries({ queryKey: scormResultsKey(courseId, itemId) }),
      qc.invalidateQueries({ queryKey: scormStaffKey(courseId, itemId) }),
      qc.invalidateQueries({ queryKey: scormMeKey(courseId, itemId) }),
    ]),
  });
}
