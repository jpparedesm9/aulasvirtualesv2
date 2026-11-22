'use client';
import { useQuery } from '@tanstack/react-query';
import { gamificationApi } from './api';
import { courseBadgesKey } from './keys';
import type { CourseBadges } from './types';

export { courseBadgesKey };

/**
 * Function: useCourseBadges
 *
 * Insignias de todo el curso en UNA petición por pantalla (no por página del informe); la vista busca cada fila por `userId`.
 * Con `isError` y datos previos TanStack conserva `data`: la vista debe seguir mostrándolos.
 */
export function useCourseBadges(courseId: string) {
  return useQuery<CourseBadges>({ queryKey: courseBadgesKey(courseId), queryFn: () => gamificationApi.courseBadges(courseId) });
}
