import { Wrench } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { Link } from '@/components/ui';

/** Franja en flujo al inicio del shell para quien puede entrar durante el mantenimiento (los demás no llegan al shell). */
export function MaintenanceBanner({ href }: { href: string }) {
  const t = useTranslations('site.maintenance');
  return (
    <div className="flex flex-wrap items-center justify-center gap-x-6 gap-y-1 bg-status-warning-soft px-6 py-2 text-sm text-status-warning-fg">
      <span className="inline-flex items-center gap-3 font-medium"><Wrench className="size-icon" strokeWidth={1.75} aria-hidden />{t('bannerText')}</span>
      <Link href={href} className="text-status-warning-fg underline">{t('bannerLink')}</Link>
    </div>
  );
}
