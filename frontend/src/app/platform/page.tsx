import { getTranslations } from 'next-intl/server';
import { redirect } from 'next/navigation';
import { Link } from '@/components/ui/link';
import { getSession } from '@/lib/auth/server';

export default async function LandingPage() {
  if ((await getSession())?.kind === 'PLATFORM') redirect('/console/tenants');
  const t = await getTranslations('platform');
  return (
    <main className="flex min-h-dvh flex-col items-center justify-center gap-8 bg-bg-app p-6 text-center">
      <img src="/brand/logo-lockup.svg" alt="Aulas Virtuales" width={200} height={40} />
      <h1 className="max-w-2xl text-display font-semibold tracking-tighter text-fg-primary">{t('landingTitle')}</h1>
      <p className="max-w-xl text-lg text-fg-muted">{t('landingSubtitle')}</p>
      <div className="flex flex-col items-center gap-6">
        <Link variant="button" size="lg" href="/register">{t('cta')}</Link>
        <Link href="/login">{t('platformAccess')}</Link>
      </div>
    </main>
  );
}
