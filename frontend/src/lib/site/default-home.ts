import type { SiteStyle } from './styles';
import { buildTemplate } from './templates';
import type { SiteContent } from './types';

/**
 * Portada por defecto (sin documento publicado): la portada completa de ejemplo con el diseño del tema —héroe con el nombre de la
 * institución, cifras, programas, testimonios, preguntas y pie—, con el arte del tema en lugar de imágenes. El administrador parte de la
 * misma portada en el editor y solo cambia textos e imágenes.
 */
export function defaultHome(tenantName: string, opts: { defaultLocale: string; locales: readonly string[]; style: SiteStyle; fallbackName?: string }): SiteContent {
  const locales = opts.locales.includes(opts.defaultLocale) ? opts.locales : [...opts.locales, opts.defaultLocale];
  // Ids estables: la portada por defecto se pinta en el servidor en cada visita y no debe cambiar de una a otra.
  let n = 0;
  return buildTemplate('portada-completa', { defaultLocale: opts.defaultLocale, locales, tenantName, fallbackName: opts.fallbackName, style: opts.style }, () => `d${n++}`);
}
