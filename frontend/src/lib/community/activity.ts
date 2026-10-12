'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { forumApi } from './api';
import { activityRootKey, scopeKey } from './keys';
import type { ActivityDto, CreateActivityInput, UpdateActivityInput } from './types';

export const activityByItemKey = (courseId: string, itemId: string) => [...activityRootKey(courseId), itemId] as const;

/** Resuelve un ítem FORUM del material a su actividad (espacio, consigna, política, fechas, estado, participación y permisos). */
export function useActivityByItem(courseId: string, itemId: string, initialData?: ActivityDto) {
  return useQuery<ActivityDto>({ queryKey: activityByItemKey(courseId, itemId), queryFn: () => forumApi.activityByItem(courseId, itemId), initialData });
}

/** Crea el ítem FORUM + su espacio; el material (lista del editor y del estudiante) se refresca. */
export function useCreateActivity(courseId: string) {
  const qc = useQueryClient();
  return useMutation<ActivityDto, Error, CreateActivityInput>({
    mutationFn: (input) => forumApi.createActivity(courseId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['material', courseId] }),
  });
}

/**
 * Edita la actividad. Las fechas se envían siempre (`null` explícito = sin fecha): el PUT del backend las reemplaza y trataría una
 * fecha ausente como «borrar». El título puede haber cambiado, así que también se refresca el material.
 */
export function useUpdateActivity(courseId: string, spaceId: string) {
  const qc = useQueryClient();
  return useMutation<ActivityDto, Error, UpdateActivityInput>({
    mutationFn: (input) => forumApi.updateActivity(courseId, spaceId, input),
    onSuccess: (activity) => {
      qc.setQueryData(activityByItemKey(courseId, activity.itemId), activity);
      // Todo lo del espacio de la actividad se vuelve a pedir: las fechas o la política cambian `writable`/permisos, el título y la
      // consigna son el tema semilla (lista e hilo) y `acceptAnswers` decide si se ven las respuestas aceptadas. El muro no se toca.
      return Promise.all([qc.invalidateQueries({ queryKey: ['material', courseId] }), qc.invalidateQueries({ queryKey: scopeKey(courseId, activity.spaceId) })]);
    },
  });
}
