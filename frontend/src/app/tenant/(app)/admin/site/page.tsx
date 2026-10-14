import { notFound } from 'next/navigation';
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { isBrandNew } from '@/lib/site/brand-new';
import { siteStyleFor } from '@/lib/site/styles';
import { buildTemplate } from '@/lib/site/templates';
import type { SiteHomeAdmin } from '@/lib/site/types';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { LazySiteEditor } from './lazy';

export default async function SiteEditorPage() {
  const t = await getTranslations('admin.site');
  const { data: [initial, tenant, themeCode] } = await requireCapability('/admin/site', 'tenant:site:manage', (access) => {
    const host = tenantRequest().then((r) => r.host);
    return Promise.all([
      serverApi<SiteHomeAdmin>('/api/tenant/site/home', access),
      host.then(getTenant),
      // Sin tema (fallo del backend) la vista previa usa el estilo de referencia: no se bloquea el editor.
      host.then(getTheme).then((theme) => theme.themeCode, () => null),
    ]);
  });
  if (!tenant) notFound();
  // Institución nueva: el editor parte de la portada completa de ejemplo de su tema (se arma aquí: las plantillas no viajan al editor).
  const startContent = isBrandNew(initial)
    ? buildTemplate('portada-completa', { defaultLocale: tenant.defaultLocale, locales: tenant.supportedLocales, tenantName: tenant.name, fallbackName: t('templates.fallbackName'), style: siteStyleFor(themeCode) })
    : undefined;
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazySiteEditor initial={initial} defaultLocale={tenant.defaultLocale} locales={tenant.supportedLocales} tenantName={tenant.name} themeCode={themeCode ?? undefined} startContent={startContent} />
    </>
  );
}
