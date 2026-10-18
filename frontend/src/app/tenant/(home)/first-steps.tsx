'use client';
import { useTranslations } from 'next-intl';
import { Card, CardContent, CardHeader, CardTitle, Link } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';

interface DomainView { id: string; kind: string; verificationStatus: string }

/**
 * «Primeros pasos» para el administrador con un dominio propio sin verificar. Los dominios se piden desde el navegador (por el BFF) en vez
 * de en el servidor: antes eran un viaje más al backend después de /me en cada carga del panel del administrador.
 */
export function FirstSteps() {
  const t = useTranslations('home');
  const { data } = useApiQuery<DomainView[]>(['domains'], 'tenant/domains', { staleTime: 60_000 });
  if (!data?.some((d) => d.kind === 'CUSTOM' && d.verificationStatus !== 'VERIFIED')) return null;
  return (
    <Card>
      <CardHeader><CardTitle>{t('firstSteps')}</CardTitle></CardHeader>
      <CardContent>
        <p className="text-fg-muted">{t('firstStepsDescription')}</p>
        <ul className="mt-6 grid gap-4 text-sm">
          <li><Link href="/admin/domains">{t('stepDomain')}</Link></li>
          <li><Link href="/admin/users">{t('stepUsers')}</Link></li>
          <li><Link href="/admin/theme">{t('stepTheme')}</Link></li>
        </ul>
      </CardContent>
    </Card>
  );
}
