import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { PageHeader } from '@/components/app/page-header';
import { requireSession } from '@/lib/auth/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';
import { MyCertificatesView } from './my-certificates-view';

/** «Mis certificados»: lo que la persona ha recibido en cualquier curso de la institución. */
export default async function MyCertificatesPage() {
  const t = await getTranslations('certificates.my');
  await requireSession('/profile/certificates');
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <MyCertificatesView institution={tenant.name} />
    </>
  );
}
