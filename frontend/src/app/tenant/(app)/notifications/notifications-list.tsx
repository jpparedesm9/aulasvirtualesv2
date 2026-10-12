'use client';
import { useInfiniteQuery, useQueryClient, type InfiniteData } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { NotificationRow } from '@/components/notifications/notification-row';
import { Button, EmptyState, Skeleton, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { NotificationItem, NotificationPage } from '@/lib/api/types';
import { useNavigate } from '@/lib/nav/use-navigate';
import { LIST_SIZE } from '@/lib/notifications/constants';
import { isInternalPath } from '@/lib/notifications/internal-path';
import { notifyChanged } from '@/lib/notifications/notify-changed';
import { useUnreadCount } from '@/lib/notifications/use-unread-count';

const KEY = ['notifications', 'list'];
type Pages = InfiniteData<NotificationPage, string | null>;

/** Lista completa de avisos con «Cargar más» (cursor del backend). */
export function NotificationsList() {
  const t = useTranslations('notifications');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const { count: unread } = useUnreadCount();
  const query = useInfiniteQuery({
    queryKey: KEY, gcTime: 0, staleTime: 0, initialPageParam: null as string | null,
    queryFn: ({ pageParam }) => api.get<NotificationPage>(`tenant/notifications?limit=${LIST_SIZE}${pageParam ? `&cursor=${encodeURIComponent(pageParam)}` : ''}`),
    getNextPageParam: (last) => last.nextCursor,
  });
  const patch = (fn: (i: NotificationItem) => NotificationItem) =>
    qc.setQueryData<Pages>(KEY, (d) => (d ? { ...d, pages: d.pages.map((p) => ({ ...p, items: p.items.map(fn) })) } : d));

  // Una página nueva puede repetir avisos de la anterior si llegaron otros entre peticiones: se descartan por id.
  const seen = new Set<string>();
  const items = (query.data?.pages ?? []).flatMap((p) => p.items).filter((i) => !seen.has(i.id) && seen.add(i.id));

  const activate = (item: NotificationItem) => {
    if (!item.read) {
      patch((i) => (i.id === item.id ? { ...i, read: true } : i));
      api.post(`tenant/notifications/${item.id}/read`).then(notifyChanged, () => undefined);
    }
    if (isInternalPath(item.link)) navigate.push(item.link);
  };
  const markAll = async () => {
    try { await api.post('tenant/notifications/read-all'); } catch { toast({ title: te('generic'), tone: 'danger' }); return; }
    patch((i) => ({ ...i, read: true }));
    notifyChanged();
  };

  if (query.isPending) return <div className="flex flex-col gap-4" role="status" aria-label={tc('loading')}><Skeleton variant="text" /><Skeleton variant="text" /><Skeleton variant="text" /></div>;
  if (query.isError && !query.data) {
    return <div role="alert" className="flex flex-col items-start gap-4 text-sm text-fg-muted">{t('loadError')}<Button variant="secondary" size="sm" onClick={() => query.refetch()}>{tc('retry')}</Button></div>;
  }
  if (items.length === 0) return <EmptyState title={t('empty')} description={t('emptyHint')} />;
  return (
    <div className="flex flex-col gap-5">
      <div className="flex justify-end">
        <Button variant="ghost" size="sm" onClick={markAll} disabled={unread === 0 && !items.some((i) => !i.read)}>{t('markAll')}</Button>
      </div>
      <ul aria-label={t('listTitle')} className="overflow-hidden rounded-lg border border-border-subtle bg-bg-elevated">
        {items.map((i) => <NotificationRow key={i.id} item={i} onActivate={activate} />)}
      </ul>
      {query.hasNextPage ? (
        <Button variant="secondary" className="self-center" loading={query.isFetchingNextPage} onClick={() => query.fetchNextPage()}>{t('loadMore')}</Button>
      ) : null}
    </div>
  );
}
