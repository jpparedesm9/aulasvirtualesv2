import { api } from '@/lib/api/client';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';

/** Llamadas del editor de la portada que hacen falta desde el principio (cargar y guardar el borrador). Las de publicar viven en `publish-actions`. */
export const fetchHome = () => api.get<SiteHomeAdmin>('tenant/site/home');
export const saveDraft = (content: SiteContent, expectedVersion: number) => api.put<{ draftVersion: number }>('tenant/site/home/draft', { expectedVersion, content });

/** Último intento al abandonar el editor con cambios sin guardar: `keepalive` deja que la petición termine aunque la página se descargue. */
export function saveDraftOnExit(content: SiteContent, expectedVersion: number): void {
  try {
    void fetch('/bff/tenant/site/home/draft', {
      method: 'PUT', keepalive: true, credentials: 'same-origin',
      headers: { 'content-type': 'application/json' }, body: JSON.stringify({ expectedVersion, content }),
    }).catch(() => undefined);
  } catch { /* el cuerpo supera el límite de keepalive o no hay fetch: no hay nada más que hacer */ }
}
