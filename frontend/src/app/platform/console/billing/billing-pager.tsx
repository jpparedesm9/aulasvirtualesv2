'use client';
import { useTranslations } from 'next-intl';
import { Pagination } from '@/components/ui';

/**
 * Paginación de las listas del portal de cobros. El backend devuelve un arreglo sin total: una página llena implica que puede haber
 * otra (`count === size`), así que el total que recibe `Pagination` es el mínimo que explica los botones.
 */
export function BillingPager({ page, count, size, onPageChange }: { page: number; count: number; size: number; onPageChange: (page: number) => void }) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const hasMore = count >= size;
  if (page === 0 && !hasMore) return null;
  const total = page * size + count + (hasMore ? 1 : 0);
  return (
    <Pagination page={page} size={size} total={total} onPageChange={onPageChange}
      labels={{
        previous: tc('previous'), next: tc('next'), navigation: tc('pagination'),
        status: () => (count === 0 ? t('pageEmpty') : t('pageRange', { from: page * size + 1, to: page * size + count })),
      }} />
  );
}
