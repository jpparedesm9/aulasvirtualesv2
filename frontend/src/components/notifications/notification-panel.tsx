'use client';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { Button, EmptyState, Link, Skeleton, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { NotificationItem, NotificationPage } from '@/lib/api/types';
import { useNavigate } from '@/lib/nav/use-navigate';
import { PANEL_SIZE } from '@/lib/notifications/constants';
import { isInternalPath } from '@/lib/notifications/internal-path';
import { NotificationRow } from './notification-row';

const KEY = ['notifications', 'panel'];

/** Contenido del panel de la campana. Se carga al abrir por primera vez y se monta en cada apertura: la lista se pide siempre al abrir (y así llega en el idioma activo). */
export default function NotificationPanel({ onClose, onChanged, unread }: { onClose: () => void; onChanged: () => void; unread: number }) {
  const t = useTranslations('notifications');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const query = useQuery({ queryKey: KEY, queryFn: () => api.get<NotificationPage>(`tenant/notifications?limit=${PANEL_SIZE}`), gcTime: 0, staleTime: 0 });
  const patch = (fn: (i: NotificationItem) => NotificationItem) =>
    qc.setQueryData<NotificationPage>(KEY, (p) => (p ? { ...p, items: p.items.map(fn) } : p));

  const activate = (item: NotificationItem) => {
    if (!item.read) {
      patch((i) => (i.id === item.id ? { ...i, read: true } : i));
      // No bloquea la navegación: si falla, el contador se corrige en la siguiente consulta.
      api.post(`tenant/notifications/${item.id}/read`).then(onChanged, () => undefined);
    }
    if (isInternalPath(item.link)) { navigate.push(item.link); onClose(); }
  };
  const markAll = async () => {
    try { await api.post('tenant/notifications/read-all'); } catch { toast({ title: te('generic'), tone: 'danger' }); return; }
    patch((i) => ({ ...i, read: true }));
    onChanged();
  };

  const items = query.data?.items ?? [];
  return (
    <div className="flex max-h-[min(32rem,70dvh)] flex-col">
      <div className="flex items-center justify-between gap-4 border-b border-border-subtle px-6 py-4">
        <h2 className="text-sm font-semibold text-fg-primary">{t('panelTitle')}</h2>
        <Button variant="ghost" size="sm" onClick={markAll} disabled={unread === 0 && !items.some((i) => !i.read)}>{t('markAll')}</Button>
      </div>
      <div className="min-h-0 flex-1 overflow-y-auto">
        {query.isPending ? (
          <div className="flex flex-col gap-4 p-6" role="status" aria-label={tc('loading')}><Skeleton variant="text" /><Skeleton variant="text" /><Skeleton variant="text" /></div>
        ) : query.isError ? (
          <div role="alert" className="flex flex-col items-start gap-4 p-6 text-sm text-fg-muted">{t('loadError')}<Button variant="secondary" size="sm" onClick={() => query.refetch()}>{tc('retry')}</Button></div>
        ) : items.length === 0 ? (
          <EmptyState className="m-6" title={t('empty')} description={t('emptyHint')} />
        ) : (
          <ul aria-label={t('list')}>{items.map((i) => <NotificationRow key={i.id} item={i} onActivate={activate} />)}</ul>
        )}
      </div>
      <div className="flex items-center justify-between gap-4 border-t border-border-subtle px-6 py-4 text-sm">
        <Link href="/notifications" onClick={onClose}>{t('viewAll')}</Link>
        <Link href="/profile/notifications" onClick={onClose}>{t('preferences')}</Link>
      </div>
    </div>
  );
}
