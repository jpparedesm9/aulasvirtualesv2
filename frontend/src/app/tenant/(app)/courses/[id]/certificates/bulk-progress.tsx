'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { useEffect } from 'react';
import { certificatesKey, useOrdersProgress } from '@/lib/certificates/hooks';

/** Avance de las órdenes en bloque: «Procesando…» hasta que terminan y entonces «Terminada» (y se refresca la lista una vez). */
export function BulkProgress({ courseId, orderIds }: { courseId: string; orderIds: string[] }) {
  const t = useTranslations('certificates.orders');
  const qc = useQueryClient();
  const progress = useOrdersProgress(courseId, orderIds);
  const finished = progress?.finished ?? false;
  useEffect(() => { if (finished) void qc.invalidateQueries({ queryKey: certificatesKey(courseId) }); }, [finished, qc, courseId]);
  return (
    <p role="status" className="text-sm text-fg-muted empty:hidden">
      {orderIds.length === 0 ? null : !progress ? t('starting') : progress.finished
        ? t('finished', { done: progress.done, total: progress.total, failed: progress.failed })
        : t('running', { processed: progress.done + progress.failed, total: progress.total })}
    </p>
  );
}
