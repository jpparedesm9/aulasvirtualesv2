'use client';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import { Button } from './button';

export interface PaginationProps { page: number; size: number; total: number; onPageChange: (page: number) => void; labels: { previous: string; next: string; navigation?: string; status: (from: number, to: number, total: number) => string } }

/** `page` es 0-based. */
export function Pagination({ page, size, total, onPageChange, labels }: PaginationProps) {
  const from = total === 0 ? 0 : page * size + 1;
  const to = Math.min(total, (page + 1) * size);
  const last = Math.max(0, Math.ceil(total / size) - 1);
  return (
    <nav className="flex items-center justify-between gap-6 py-4" aria-label={labels.navigation ?? 'Paginación'}>
      <p aria-live="polite" className="text-xs tabular-nums text-fg-muted">{labels.status(from, to, total)}</p>
      <div className="flex gap-4">
        <Button variant="secondary" size="sm" disabled={page <= 0} onClick={() => onPageChange(page - 1)} leading={<ChevronLeft className="size-icon" strokeWidth={1.75} aria-hidden />}>{labels.previous}</Button>
        <Button variant="secondary" size="sm" disabled={page >= last} onClick={() => onPageChange(page + 1)} trailing={<ChevronRight className="size-icon" strokeWidth={1.75} aria-hidden />}>{labels.next}</Button>
      </div>
    </nav>
  );
}
