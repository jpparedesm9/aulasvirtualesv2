import { Wrench } from 'lucide-react';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { Link } from '@/components/ui';
import { Markdown } from '@/lib/site/markdown';

export interface MaintenanceScreenProps {
  title: string;
  /** Markdown ya resuelto por el backend para el idioma de la petición. */
  message: string;
  /** ISO-8601 o `null`: el backend solo lo envía si la institución quiere mostrarlo. */
  endsAt: string | null;
}

/** Pantalla de mantenimiento: sin llamadas a la API ni formularios; «Comprobar de nuevo» es solo un enlace a `/`. */
export function MaintenanceScreen({ title, message, endsAt }: MaintenanceScreenProps) {
  const t = useTranslations('site.maintenance');
  const f = useFormatter();
  const locale = useLocale();
  const until = endsAt && !Number.isNaN(Date.parse(endsAt)) ? f.dateTime(new Date(endsAt), { year: 'numeric', month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', timeZoneName: 'short' }) : null;
  return (
    <div className="mx-auto flex max-w-xl flex-col items-center gap-6 py-12 text-center">
      <Wrench className="size-icon-lg text-accent" strokeWidth={1.75} aria-hidden />
      <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{title || t('defaultTitle')}</h1>
      <div role="status" className="flex flex-col gap-4">
        <Markdown source={message || t('defaultMessage')} locale={locale} className="text-fg-muted" />
        {until ? <p className="text-sm font-medium text-fg-primary">{t('estimatedBack', { date: until })}</p> : null}
      </div>
      <Link href="/" variant="button" buttonVariant="secondary">{t('retry')}</Link>
    </div>
  );
}
