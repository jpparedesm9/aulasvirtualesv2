import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import { isVersionConflict } from './home-api';
import { revalidateSite } from '@/lib/site/revalidate';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';

/**
 * Acciones de publicación. Se cargan con `import()` al pulsar un botón: el chunk del editor (297 KB de 300) no puede pagarlas desde el inicio.
 * `needsSave`: lo pendiente no se pudo guardar; `conflict`: otra sesión cambió el borrador (409 `VERSION_CONFLICT`); `server`: el servidor rechazó con un detalle legible; `generic`: cualquier otro fallo.
 */
export class PublishFailure extends Error {
  constructor(readonly kind: 'needsSave' | 'server' | 'generic' | 'conflict', message = '') {
    super(message);
  }
}

/** Guarda lo pendiente, publica y revalida la caché de la portada pública. */
export async function runPublish(flush: () => Promise<SiteContent>, note: string, getVersion: () => number): Promise<{ view: SiteHomeAdmin; published: SiteContent }> {
  let published: SiteContent;
  try { published = await flush(); } catch { throw new PublishFailure('needsSave'); }
  let view: SiteHomeAdmin;
  try {
    // La versión se lee tras guardar: es la del borrador que se acaba de enviar.
    view = await api.post<SiteHomeAdmin>('tenant/site/home/publish', { ...(note ? { note } : {}), expectedVersion: getVersion() });
  } catch (e) {
    if (isVersionConflict(e)) throw new PublishFailure('conflict');
    throw isApiError(e) && e.message ? new PublishFailure('server', e.message) : new PublishFailure('generic');
  }
  await revalidateSite();
  return { view, published };
}

/** Espera al guardado en vuelo y devuelve el borrador al estado publicado (la caché pública no cambia: no se revalida). */
export async function runDiscard(settle: () => Promise<void>, getVersion: () => number): Promise<SiteHomeAdmin> {
  await settle();
  try {
    return await api.post<SiteHomeAdmin>('tenant/site/home/discard', { expectedVersion: getVersion() });
  } catch (e) {
    throw isVersionConflict(e) ? new PublishFailure('conflict') : e;
  }
}

export async function runSetting(showToSignedIn: boolean): Promise<void> {
  await api.put<SiteHomeAdmin>('tenant/site/home/settings', { showToSignedIn });
  void revalidateSite();
}
