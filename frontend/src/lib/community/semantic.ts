'use client';
import { useQuery } from '@tanstack/react-query';
import { forumApi } from './api';
import { semanticSearchKey } from './keys';
import type { SemanticPage } from './types';

export { semanticSearchKey };
export type { SemanticHit, SemanticPage, SemanticStatus } from './types';

/** Largo mínimo de la consulta (igual que la búsqueda por palabras; el servidor responde 422 fuera de 2 a 100). */
export const SEMANTIC_MIN_QUERY = 2;
/** Desde este parecido (0 a 1) un resultado se rotula «Muy parecido»; por debajo, «Parecido». */
export const SEMANTIC_STRONG_SCORE = 0.6;

export const similarityLevel = (score: number): 'strong' | 'some' => (score >= SEMANTIC_STRONG_SCORE ? 'strong' : 'some');

/** Búsqueda por significado (`q` ya recortado): una sola página, sin cursor. `enabled` permite apagarla cuando el modo activo es otro. */
export function useSemanticSearch(courseId: string, q: string, spaceId?: string, enabled = true) {
  return useQuery<SemanticPage, Error>({
    queryKey: semanticSearchKey(courseId, q, spaceId),
    queryFn: () => forumApi.semanticSearch(courseId, q, spaceId),
    enabled: enabled && q.length >= SEMANTIC_MIN_QUERY,
    // Endpoint de pago (cada consulta genera un embedding y gasta cupo): sin reintentos (tampoco ante 422), sin refresco al volver a la pestaña.
    retry: false,
    staleTime: 5 * 60_000,
    refetchOnWindowFocus: false,
  });
}
