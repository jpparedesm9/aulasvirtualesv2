import { getTranslations } from 'next-intl/server';
import { AuthLayout } from '@/components/app/auth-layout';
import { Link } from '@/components/ui';
import { verificationBrand } from '@/lib/certificates/verify-brand';
import { tenantRequest } from '@/lib/tenant/request';

/** Un código que no existe (o es de otra institución): el mismo mensaje, con el 404 de `notFound()`. Nunca lanza (institución suspendida). */
export default async function CertificateNotFound() {
  const t = await getTranslations('certificates.verify');
  const { host } = await tenantRequest();
  const brand = await verificationBrand(host);
  return (
    <AuthLayout brand={brand} title={t('notFoundTitle')} subtitle={t('notFoundBody')}
      footer={<Link href="/verificar">{t('tryAgain')}</Link>}>
      <></>
    </AuthLayout>
  );
}
