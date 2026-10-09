import type { SiteContent } from './types';

/** Portada por defecto (sin documento publicado): un héroe con el nombre de la institución y el acceso al login. Los textos salen de `site.default.*`. */
export function defaultHome(tenantName: string, t: (key: 'subtitle' | 'signIn') => string, locale: string): SiteContent {
  return {
    schemaVersion: 1,
    blocks: [{
      id: 'default-hero',
      type: 'hero',
      props: {
        title: { [locale]: tenantName },
        subtitle: { [locale]: t('subtitle') },
        align: 'center',
        primaryButton: { label: { [locale]: t('signIn') }, href: '/login' },
      },
    }],
  };
}
