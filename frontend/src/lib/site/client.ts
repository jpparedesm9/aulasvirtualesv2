'use client';
import { api } from '@/lib/api/client';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { apiFetch } from '@/lib/api/client';
import { useApiQuery } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import { putWithProgress } from '@/lib/material/upload';
import type { AssetView, CourseDto, PageResponse, UploadTicket } from '@/lib/api/types';

/** Formatos y tamaño que admite el servidor para las imágenes de la portada (`SITE_IMAGE`). */
export const SITE_IMAGE_TYPES = ['image/jpeg', 'image/png', 'image/webp', 'image/avif'] as const;
export const MAX_SITE_IMAGE_BYTES = 5 * 1024 * 1024;
/** Máximo de cursos destacados (spec §4). */
export const MAX_FEATURED_COURSES = 12;

export type SiteImageErrorReason = 'type' | 'size' | 'network' | 'server' | 'aborted';

/** Fallo de subida con un motivo estable para traducirlo; `detail` es el mensaje del servidor (422). */
export class SiteImageError extends Error {
  constructor(public readonly reason: SiteImageErrorReason, public readonly detail?: string) {
    super(detail ?? reason);
    this.name = 'SiteImageError';
  }
}

export interface UploadedSiteImage { assetId: string; url: string }

/** Comprobaciones previas: no se pide nada al servidor si el archivo no puede valer. */
export function checkSiteImage(file: File): SiteImageErrorReason | null {
  if (!(SITE_IMAGE_TYPES as readonly string[]).includes(file.type)) return 'type';
  if (file.size > MAX_SITE_IMAGE_BYTES) return 'size';
  return null;
}

/** Ticket → PUT directo a almacenamiento con las cabeceras firmadas → complete. `url` es la pública del activo. */
export async function uploadSiteImage(file: File, onProgress?: (percent: number) => void, signal?: AbortSignal): Promise<UploadedSiteImage> {
  const invalid = checkSiteImage(file);
  if (invalid) throw new SiteImageError(invalid);
  try {
    const ticket = await api.post<UploadTicket>('tenant/site/images', { filename: file.name, contentType: file.type, sizeBytes: file.size });
    onProgress?.(0);
    await putWithProgress(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
    // Cancelar justo al terminar el PUT no debe completar (ni registrar) la imagen.
    if (signal?.aborted) throw new SiteImageError('aborted');
    const asset = await api.post<AssetView>(`tenant/site/images/${encodeURIComponent(ticket.assetId)}/complete`);
    if (!asset.url) throw new SiteImageError('server');
    onProgress?.(100);
    return { assetId: ticket.assetId, url: asset.url };
  } catch (e) {
    if (e instanceof SiteImageError) throw e;
    if (signal?.aborted) throw new SiteImageError('aborted');
    if (isApiError(e) && e.status >= 400 && e.status < 500 && e.status !== 401) throw new SiteImageError('server', e.status === 422 ? e.message || undefined : undefined);
    throw new SiteImageError('network');
  }
}

/** Curso del selector: lo mínimo que muestran el selector y la vista previa. */
export interface PickerCourse { id: string; fullName: string; shortName: string; summary: string | null; visible: boolean }

export const toPickerCourse = (c: CourseDto): PickerCourse => ({ id: c.id, fullName: c.fullName, shortName: c.shortName, summary: c.summary || null, visible: c.visible });

/** Cursos de la institución (también los ocultos) por nombre; solo se consulta cuando `enabled` (selector abierto o bloque en la página). */
export function useSiteCourses({ enabled, query = '' }: { enabled: boolean; query?: string }) {
  const q = query.trim();
  const path = `tenant/courses?page=0&size=100&includeHidden=true${q ? `&query=${encodeURIComponent(q)}` : ''}`;
  return useApiQuery<PageResponse<CourseDto>>(['site-courses', q], path, { enabled, staleTime: 60_000 });
}

/**
 * Cursos por id (`tenant/courses/{id}`): `null` si no existe o no es accesible (404/403); cualquier otro fallo hace fallar la consulta.
 * Cada curso se guarda en caché por separado (`['site-course', id]`).
 */
export function useSiteCoursesById(ids: readonly string[], enabled: boolean) {
  const client = useQueryClient();
  return useQuery<Record<string, CourseDto | null>>({
    queryKey: ['site-courses-by-id', ...ids],
    enabled: enabled && ids.length > 0,
    queryFn: async () => {
      const entries = await Promise.all(ids.map(async (id) => {
        try {
          const course = await client.fetchQuery({ queryKey: ['site-course', id], queryFn: () => apiFetch<CourseDto>(`tenant/courses/${encodeURIComponent(id)}`), staleTime: 60_000, retry: false });
          return [id, course] as const;
        } catch (e) {
          if (isApiError(e) && (e.status === 404 || e.status === 403)) return [id, null] as const;
          throw e;
        }
      }));
      return Object.fromEntries(entries);
    },
  });
}
