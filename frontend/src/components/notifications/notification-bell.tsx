'use client';
import { Bell } from 'lucide-react';
import dynamic from 'next/dynamic';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Badge, IconButton, Popover, PopoverContent, PopoverTrigger, Spinner } from '@/components/ui';
import { COUNT_CAP } from '@/lib/notifications/constants';
import { useUnreadCount } from '@/lib/notifications/use-unread-count';

function PanelLoading() {
  const t = useTranslations('common');
  return <div className="grid place-items-center p-8"><Spinner size="md" label={t('loading')} /></div>;
}

/** Lista, filas y formato de horas pesan: el panel baja al abrir la campana por primera vez; en el chunk inicial solo van el botón y el contador. */
const NotificationPanel = dynamic(() => import('./notification-panel'), { loading: () => <PanelLoading /> });

/** Campana de la cabecera con el contador de avisos sin leer y el panel de los últimos avisos. */
export function NotificationBell() {
  const t = useTranslations('notifications');
  const { count, refresh } = useUnreadCount();
  const [open, setOpen] = useState(false);
  const more = count >= COUNT_CAP;
  const label = more ? t('labelMore') : count > 0 ? t('labelUnread', { count }) : t('label');
  return (
    <Popover open={open} onOpenChange={(o) => { setOpen(o); if (o) refresh(); }}>
      <PopoverTrigger asChild>
        <IconButton label={label} variant="ghost" className="relative">
          <Bell className="size-icon" strokeWidth={1.75} aria-hidden />
          {/* El nombre accesible del botón ya incluye el número: la insignia es solo visual. */}
          {count > 0 ? <Badge aria-hidden tone="danger" size="sm" className="absolute -right-1 -top-1 min-w-7 justify-center px-1.5">{more ? t('badgeMore') : count}</Badge> : null}
        </IconButton>
      </PopoverTrigger>
      <PopoverContent align="end" aria-label={t('panelTitle')} className="w-[min(24rem,calc(100vw-2rem))] p-0">
        <NotificationPanel onClose={() => setOpen(false)} onChanged={refresh} unread={count} />
      </PopoverContent>
    </Popover>
  );
}
