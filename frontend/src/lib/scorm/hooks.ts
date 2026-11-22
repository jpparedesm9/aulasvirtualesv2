'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { scormApi, scormResultsApi } from './api';
import type { CreateScormInput, LaunchView, PersonDetail, PersonPage, ResultFilter, ScormActivity, ScormCreated, ScormMe, ScormPackage, ScormPatch } from './types';

export { scormAvailabilityKey, useScormAvailability } from './availability';

/** Todo lo de una actividad (configuración, paquetes, vista del estudiante, resultados): invalidarla lo refresca entero. */
/**
 * File: scorm/hooks.ts
 *
 * Hooks de TanStack Query de las actividades SCORM: configuración y paquete (personal), vista del estudiante, lanzamiento del reproductor y
 * resultados.
 */

/**
 * Function: scormKey
 *
 * Raíz de la caché de una actividad SCORM.
 */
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

/**
 * Function: useScormStaff
 *
 * La actividad para el personal. Se relee cada <PROCESSING_POLL_MS> mientras un paquete (vigente o reemplazo) está `PROCESSING`.
 */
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

/**
 * Function: scormLaunchKey
 *
 * Aparte de <scormKey> a propósito: invalidar la actividad no debe relanzar (y recargar) el contenido abierto.
 */
export const scormLaunchKey = (courseId: string, itemId: string) => ['scorm-launch', courseId, itemId] as const;

/**
 * Interface: LaunchOptions
 *
 * Ganchos del lanzamiento de <useScormLaunch>.
 */
export interface LaunchOptions {
  /**
   * Se lee en **cada** lanzamiento (no forma parte de la clave): «nuevo intento» vale solo para el primer lanzamiento que sale bien. Si se
   * repitiera (recargar, «Reintentar» con el token vencido) y el último intento ya estuviera terminado, el servidor crearía otro.
   */
  newAttempt?: () => boolean;
  /** Corre antes de cada lanzamiento (las copias locales pendientes se envían antes, R7). */
  prepare?: () => Promise<void>;
  /** Tras cada lanzamiento que sale bien, con lo que se pidió. */
  launched?: (view: LaunchView, asked: { newAttempt: boolean }) => void;
}

/**
 * Function: useScormLaunch
 *
 * El lanzamiento del reproductor, pedido **en cada montaje** (`refetchOnMount: 'always'`, sin caché tras desmontar): el token y el estado
 * cambian. Nunca se relanza solo (foco, red): relanzar recarga el contenido. Usar solo con `isFetchedAfterMount`.
 */
export function useScormLaunch(courseId: string, itemId: string, { newAttempt, prepare, launched }: LaunchOptions = {}) {
  return useQuery<LaunchView>({
    queryKey: scormLaunchKey(courseId, itemId),
    queryFn: async () => {
      await prepare?.();
      const asked = { newAttempt: newAttempt?.() ?? false };
      const view = await scormApi.launch(courseId, itemId, asked);
      launched?.(view, asked);
      return view;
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
