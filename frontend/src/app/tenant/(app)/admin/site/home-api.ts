import { api, apiFetch } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';

/** Llamadas del editor de la portada que hacen falta desde el principio (cargar y guardar el borrador). Las de publicar viven en `publish-actions`. */
/** Otra sesión cambió el borrador desde la versión que conocemos (guardar, publicar, descartar y restaurar usan el mismo código). */
export const isVersionConflict = (e: unknown): boolean => isApiError(e) && e.status === 409 && e.code === 'VERSION_CONFLICT';
export const fetchHome = () => api.get<SiteHomeAdmin>('tenant/site/home');
export const saveDraft = (content: SiteContent, expectedVersion: number) => api.put<{ draftVersion: number }>('tenant/site/home/draft', { expectedVersion, content });

/** Los navegadores rechazan un `keepalive` con más de 64 KiB de cuerpo: por debajo de este margen se usa; por encima no (ver `saveDraftOnExit`). */
const KEEPALIVE_MAX_BODY = 60_000;

/**
 * Último intento al desmontar el editor con cambios sin guardar. Pasa por `apiFetch` (si el access caducó, refresca y reintenta). Un cuerpo
 * pequeño va con `keepalive`, que sobrevive a una descarga de la página; uno grande va sin él (el navegador lo rechazaría y se perdería en
 * silencio): este camino solo corre al desmontar dentro de la app, donde el contexto de JavaScript sigue vivo hasta terminar la petición.
 */
export function saveDraftOnExit(content: SiteContent, expectedVersion: number): void {
  const body = { expectedVersion, content };
  apiFetch('tenant/site/home/draft', { method: 'PUT', body, keepalive: new TextEncoder().encode(JSON.stringify(body)).length < KEEPALIVE_MAX_BODY }).catch(() => undefined);
}
