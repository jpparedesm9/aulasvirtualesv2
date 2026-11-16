'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { Alert, Dialog, DialogContent, Skeleton } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { activityLabelKey } from '@/lib/gradebook/activity-kind';
import { errorKey } from '@/lib/gradebook/errors';
import { formatPoints, NO_GRADE } from '@/lib/gradebook/format';
import { useCellHistory } from '@/lib/gradebook/hooks';
import type { GridColumn, GridRow, HistoryValue } from '@/lib/gradebook/types';

/**
 * Historial de una celda (la cuadrícula, una importación, un cierre o reapertura, la exoneración…), del más reciente al más antiguo. Si el
 * ítem o la actividad se borró mientras la cuadrícula estaba abierta, el servidor responde 404: se explica que ya no está en el libro (su
 * historial se conserva en la base) en vez de un error genérico.
 */
export function CellHistoryDialog({ courseId, row, column, open, onOpenChange }: { courseId: string; row: GridRow; column: GridColumn; open: boolean; onOpenChange: (o: boolean) => void }) {
  const t = useTranslations('gradebook');
  const tc = useTranslations('common');
  const f = useFormatter();
  const locale = useLocale();
  const { data, isPending, isError, error } = useCellHistory(courseId, column.ref, row.userId);
  const show = (v: HistoryValue | null) => {
    if (!v) return NO_GRADE;
    if (v.exempt || v.state === 'EXEMPT') return t('exemptState');
    if (v.state === 'MISSED') return `${formatPoints(v.points ?? 0, locale)} (${t('missed')})`;
    if (v.label) return v.label;
    return formatPoints(v.points, locale);
  };
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('historyTitle', { name: row.name, item: column.name })} closeLabel={tc('close')}>
        {isPending ? <div className="grid gap-4" aria-hidden><Skeleton className="h-12" /><Skeleton className="h-12" /></div>
          : isError ? (isApiError(error) && error.code === 'NOT_FOUND' ? <Alert tone="info">{t('historyGone')}</Alert>
            : <Alert tone="danger">{t(errorKey(error) as 'errors.generic')}</Alert>)
            : data.length === 0 ? <p className="text-sm text-fg-muted">{t('historyEmpty')}</p> : (
              <ol className="grid gap-5">
                {data.map((h) => (
                  <li key={h.id} className="grid gap-1 rounded-lg p-5 ring-1 ring-inset ring-border-subtle">
                    <p className="flex flex-wrap gap-x-4 text-xs text-fg-muted">
                      <time dateTime={h.at}>{f.dateTime(new Date(h.at), { dateStyle: 'medium', timeStyle: 'short' })}</time>
                      <span>{h.source === 'ACTIVITY' ? t(activityLabelKey(column.kind)) : t(`source.${h.source}`)}</span>
                      <span>{h.actorName ?? t('system')}</span>
                    </p>
                    <p className="text-sm font-medium tabular-nums text-fg-default">{show(h.before)} → {show(h.after)}</p>
                    {h.reason ? <p className="text-sm text-fg-default">{t('reasonWas', { reason: h.reason })}</p> : null}
                  </li>
                ))}
              </ol>
            )}
      </DialogContent>
    </Dialog>
  );
}
