'use client';
import { useLocale, useTranslations } from 'next-intl';
import type { NotificationItem } from '@/lib/api/types';
import { cn } from '@/lib/utils/cn';

const UNITS: [Intl.RelativeTimeFormatUnit, number][] = [['day', 86_400], ['hour', 3_600], ['minute', 60]];

/** «hace 5 minutos» / «ahora» en el idioma activo, sin dependencias. */
function relativeTime(iso: string, locale: string): string {
  const seconds = Math.round((new Date(iso).getTime() - Date.now()) / 1000);
  const rtf = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' });
  for (const [unit, size] of UNITS) if (Math.abs(seconds) >= size) return rtf.format(Math.trunc(seconds / size), unit);
  return rtf.format(0, 'second');
}

/** Fila de un aviso (título, texto, hora relativa e indicador de «sin leer» que no depende solo del color). Reutilizada por la lista completa. */
export function NotificationRow({ item, onActivate }: { item: NotificationItem; onActivate: (item: NotificationItem) => void }) {
  const t = useTranslations('notifications');
  const locale = useLocale();
  return (
    <li className="border-b border-border-subtle last:border-b-0">
      <button type="button" onClick={() => onActivate(item)} className="flex w-full items-start gap-4 px-6 py-4 text-left hover:bg-fill-subtle focus-visible:focus-ring">
        <span aria-hidden className={cn('mt-2 size-2 shrink-0 rounded-full', item.read ? 'border border-border-default' : 'bg-accent')} />
        <span className="min-w-0 flex-1">
          {item.read ? null : <span className="sr-only">{t('unread')}: </span>}
          <span className={cn('block truncate text-sm text-fg-primary', item.read ? 'font-normal' : 'font-semibold')}>{item.title}</span>
          <span className="line-clamp-2 block text-sm text-fg-muted">{item.body}</span>
          <time dateTime={item.createdAt} className="mt-1 block text-xs text-fg-subtle">{relativeTime(item.createdAt, locale)}</time>
        </span>
      </button>
    </li>
  );
}
