'use client';
import { Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, EmptyState, IconButton, LoadMore, Skeleton, useToast } from '@/components/ui';
import { quizErrorMessage } from '@/lib/quiz/errors';
import { useArchiveQuestion, useQuestions } from '@/lib/quiz/hooks';
import type { QuestionFilter, QuestionSummary } from '@/lib/quiz/types';

/**
 * Preguntas activas del banco con el filtro actual, de 50 en 50. El nombre abre el editor (o la consulta, en solo lectura). «Eliminar»
 * borra la pregunta o, si un cuestionario la usa, el servidor la archiva: el aviso dice cuál de las dos pasó.
 */
export function QuestionList({ courseId, filter, canManage, onOpen }: { courseId: string; filter: QuestionFilter; canManage: boolean; onOpen: (id: string) => void }) {
  const t = useTranslations('quiz.bank');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const query = useQuestions(courseId, filter);
  const archive = useArchiveQuestion(courseId);
  const [deleting, setDeleting] = useState<QuestionSummary | null>(null);
  const items = query.data?.pages.flatMap((p) => p.items) ?? [];
  const filtered = !!(filter.category || filter.type || filter.q?.trim());

  const confirmDelete = async () => {
    if (!deleting) return;
    try {
      const { archived } = await archive.mutateAsync(deleting.id);
      toast({ title: archived ? t('archived') : t('deleted'), tone: archived ? 'info' : 'success' });
    } catch (e) {
      toast({ title: quizErrorMessage(e, te), tone: 'danger' });
    }
    setDeleting(null);
  };

  if (query.isPending) return <Skeleton className="h-64" aria-hidden />;
  if (query.isError && items.length === 0) return <Alert tone="danger">{quizErrorMessage(query.error, te)}</Alert>;
  if (items.length === 0) {
    return filtered
      ? <EmptyState illustration="search" title={t('emptyFiltered')} />
      : <EmptyState title={t('empty')} description={canManage ? t('emptyBody') : undefined} />;
  }
  return (
    <div className="grid gap-6">
      <ul aria-label={t('list')} className="divide-y divide-border-subtle rounded-xl border border-border-subtle bg-bg-surface">
        {items.map((q) => (
          <li key={q.id} className="flex items-center gap-4 px-6 py-5">
            <div className="grid min-w-0 flex-1 gap-2">
              <button type="button" onClick={() => onOpen(q.id)} aria-label={t(canManage ? 'edit' : 'view', { name: q.name })}
                className="min-w-0 truncate rounded-sm text-left text-sm font-medium text-fg-primary underline-offset-4 hover:underline focus-visible:focus-ring">
                {q.name}
              </button>
              <div className="flex flex-wrap items-center gap-3 text-xs text-fg-muted">
                <Badge tone="neutral">{t(`types.${q.type}`)}</Badge>
                {q.type === 'DESCRIPTION' ? null : <span>{t('points', { points: q.defaultPoints })}</span>}
                {q.origin === 'MANUAL' ? null : <span>{t(`origin.${q.origin}`)}</span>}
              </div>
            </div>
            {canManage ? (
              <IconButton label={t('delete', { name: q.name })} variant="ghost" size="sm" onClick={() => setDeleting(q)}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
            ) : null}
          </li>
        ))}
      </ul>
      <LoadMore hasNextPage={!!query.hasNextPage} isFetching={query.isFetchingNextPage} paused={query.isFetchNextPageError} onLoadMore={() => void query.fetchNextPage()} label={t('loadMore')} />
      <AlertDialog open={deleting !== null} onOpenChange={(o) => { if (!o) setDeleting(null); }}>
        {deleting ? (
          <AlertDialogContent title={t('deleteTitle', { name: deleting.name })} description={t('deleteBody')} confirmLabel={t('deleteConfirm')} cancelLabel={tc('cancel')}
            tone="danger" loading={archive.isPending} onConfirm={confirmDelete} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
