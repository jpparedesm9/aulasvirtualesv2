import { getTranslations } from 'next-intl/server';
import { AuthLayout } from '@/components/app/auth-layout';
import { Link } from '@/components/ui';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';

/** Un código que no existe (o es de otra institución): el mismo mensaje, con el 404 de `notFound()`. */
export default async function CertificateNotFound() {
  const t = await getTranslations('certificates.verify');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  return (
    <AuthLayout brand={{ name: tenant?.name ?? '', logoUrl: theme.logoUrl }} title={t('notFoundTitle')} subtitle={t('notFoundBody')}
      footer={<Link href="/verificar">{t('tryAgain')}</Link>}>
      <></>
    </AuthLayout>
  );
}
