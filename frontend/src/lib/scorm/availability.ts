'use client';
import { useQuery } from '@tanstack/react-query';
import { api } from '@/lib/api/client';

/**
 * File: scorm/availability.ts
 *
 * Disponibilidad de SCORM. Módulo aparte a propósito: el menú «Agregar» de la ficha del curso solo necesita saber si hay SCORM y se monta al cargar la página,
 * así que no debe arrastrar el cliente completo (`api.ts`, `hooks.ts`) al presupuesto de bundle de esa ruta.
 */
export const scormAvailabilityKey = ['scorm', 'availability'] as const;

/**
 * Function: fetchScormAvailability
 *
 * Hay origen de contenido y clave de firma: sin ellos «Paquete SCORM» no se ofrece.
 */
export const fetchScormAvailability = () => api.get<{ available: boolean }>('tenant/scorm/availability');

/**
 * Function: useScormAvailability
 *
 * «Agregar → Paquete SCORM» solo con origen de contenido y clave; no cambia mientras la página vive (`staleTime: Infinity`).
 */
export function useScormAvailability() {
  return useQuery<{ available: boolean }>({ queryKey: scormAvailabilityKey, queryFn: fetchScormAvailability, staleTime: Infinity });
}
