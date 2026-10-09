import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import { revalidateSite } from '@/lib/site/revalidate';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';

/**
 * Acciones de publicación. Se cargan con `import()` al pulsar un botón: el chunk del editor (297 KB de 300) no puede pagarlas desde el inicio.
 * `needsSave`: lo pendiente no se pudo guardar; `server`: el servidor rechazó con un detalle legible; `generic`: cualquier otro fallo.
 */
export class PublishFailure extends Error {
  constructor(readonly kind: 'needsSave' | 'server' | 'generic', message = '') {
    super(message);
  }
}

/** Guarda lo pendiente, publica y revalida la caché de la portada pública. */
export async function runPublish(flush: () => Promise<SiteContent>, note: string): Promise<{ view: SiteHomeAdmin; published: SiteContent }> {
  let published: SiteContent;
  try { published = await flush(); } catch { throw new PublishFailure('needsSave'); }
  let view: SiteHomeAdmin;
  try {
    view = await api.post<SiteHomeAdmin>('tenant/site/home/publish', note ? { note } : {});
  } catch (e) {
    throw isApiError(e) && e.message ? new PublishFailure('server', e.message) : new PublishFailure('generic');
  }
  await revalidateSite();
  return { view, published };
}

/** Espera al guardado en vuelo y devuelve el borrador al estado publicado (la caché pública no cambia: no se revalida). */
export async function runDiscard(settle: () => Promise<void>): Promise<SiteHomeAdmin> {
  await settle();
  return api.post<SiteHomeAdmin>('tenant/site/home/discard');
}

export async function runSetting(showToSignedIn: boolean): Promise<void> {
  await api.put<SiteHomeAdmin>('tenant/site/home/settings', { showToSignedIn });
  void revalidateSite();
}
