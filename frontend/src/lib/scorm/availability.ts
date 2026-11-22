'use client';
import { useQuery } from '@tanstack/react-query';
import { api } from '@/lib/api/client';

/**
 * File: scorm/availability.ts
 *
 * SCORM availability. A separate module on purpose: the «Agregar» menu of the course page only needs to know whether SCORM exists and is mounted when the page loads,
 * so it must not drag the whole client (`api.ts`, `hooks.ts`) into that route's bundle budget.
 */
export const scormAvailabilityKey = ['scorm', 'availability'] as const;

/**
 * Function: fetchScormAvailability
 *
 * There is a content origin and a signing key: without them «Paquete SCORM» is not offered.
 */
export const fetchScormAvailability = () => api.get<{ available: boolean }>('tenant/scorm/availability');

/**
 * Function: useScormAvailability
 *
 * «Agregar → Paquete SCORM» only with a content origin and key; it does not change while the page lives (`staleTime: Infinity`).
 */
export function useScormAvailability() {
  return useQuery<{ available: boolean }>({ queryKey: scormAvailabilityKey, queryFn: fetchScormAvailability, staleTime: Infinity });
}
