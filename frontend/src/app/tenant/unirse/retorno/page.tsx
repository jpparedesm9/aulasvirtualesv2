import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { AuthLayout } from '@/components/app/auth-layout';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { returnProvider } from './provider';
import { ReturnView } from './return-view';

/**
 * `return_url` de PayPal y retorno de `/pagar` de PagoPlux: `/unirse/retorno?sub=<id>`. PayPal añade sus propios parámetros: solo sirven para
 * decidir la redacción de los avisos (PayPal o neutra); el estado lo da siempre `POST /return`.
 */
export default async function JoinReturnPage({ searchParams }: { searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const sp = await searchParams;
  const sub = Array.isArray(sp.sub) ? sp.sub[0] : sp.sub;
  const t = await getTranslations('membership.return');
  const { host } = await tenantRequest();
  const [tenant, theme] = await Promise.all([getTenant(host), getTheme(host)]);
  if (!tenant) notFound();
  const valid = sub && /^[0-9a-f-]{36}$/i.test(sub) ? sub : null;
  return (
    <AuthLayout brand={{ name: tenant.name, logoUrl: theme.logoUrl }} title={t('title')}>
      <ReturnView subscriptionId={valid} provider={returnProvider(sp)} />
    </AuthLayout>
  );
}
