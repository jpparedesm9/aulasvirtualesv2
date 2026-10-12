'use client';
import { ArrowLeft } from 'lucide-react';
import Link from 'next/link';
import { useLocale, useTranslations } from 'next-intl';
import { isApiError } from '@/lib/api/problem';
import { Alert, Button, EmptyState, Skeleton, useToast } from '@/components/ui';
import { ForumMarkdown } from '@/lib/community/forum-markdown';
import { communityErrorMessage } from '@/lib/community/errors';
import { useReports, useResolveReport, useSpace } from '@/lib/community/hooks';
import type { ReportResolution, ReportView, SpaceInfo } from '@/lib/community/types';
import { relativeTime } from '@/lib/utils/datetime';

function BackLink({ courseId }: { courseId: string }) {
  const t = useTranslations('community.replies');
  return (
    <Link href={`/courses/${encodeURIComponent(courseId)}/community`} className="inline-flex items-center gap-3 text-sm text-fg-link hover:underline focus-visible:focus-ring">
      <ArrowLeft className="size-icon" aria-hidden strokeWidth={1.75} />{t('back')}
    </Link>
  );
}

function Report({ courseId, report, onResolve }: { courseId: string; report: ReportView; onResolve: (r: ReportView, resolution: ReportResolution) => void }) {
  const t = useTranslations('community');
  const locale = useLocale();
  const { post, topic } = report;
  return (
    <li className="grid gap-4 rounded-xl border border-border-subtle bg-bg-surface p-6">
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-xs text-fg-muted">
        <span>{t('moderation.reportedBy', { name: report.reporter?.name ?? t('author.deleted') })}</span>
        <span>{relativeTime(report.createdAt, locale)}</span>
      </div>
      <p className="break-words text-sm text-fg-primary"><span className="font-medium">{t('moderation.reason')}: </span>{report.reason}</p>
      <div className="rounded-md border border-border-subtle bg-bg-sunken p-5">
        <p className="mb-3 text-xs text-fg-muted">{t('wall.by', { name: post.author?.name ?? t('author.deleted') })}</p>
        {post.body ? <ForumMarkdown source={post.body} className="break-words text-sm text-fg-primary" /> : <p className="text-sm italic text-fg-muted">{t('moderation.contentUnavailable')}</p>}
      </div>
      <div className="flex flex-wrap items-center gap-4">
        <Button size="sm" variant="danger" onClick={() => onResolve(report, 'HIDDEN')}>{t('moderation.hide')}</Button>
        <Button size="sm" variant="secondary" onClick={() => onResolve(report, 'DISMISSED')}>{t('moderation.dismiss')}</Button>
        <Link href={`/courses/${encodeURIComponent(courseId)}/community/${encodeURIComponent(topic.id)}`} className="text-sm text-fg-link hover:underline focus-visible:focus-ring">
          {t('moderation.openTopic')}{topic.title ? <span className="sr-only">: {topic.title}</span> : null}
        </Link>
      </div>
    </li>
  );
}

function Queue({ courseId }: { courseId: string }) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const { toast } = useToast();
  const reports = useReports(courseId);
  const resolve = useResolveReport(courseId);
  const items = reports.data?.pages.flatMap((p) => p.items) ?? [];
  const onResolve = (r: ReportView, resolution: ReportResolution) =>
    resolve.mutate({ reportId: r.id, resolution }, {
      onSuccess: () => toast({ title: t('moderation.resolved'), tone: 'success' }),
      // Otra persona ya lo resolvió: el reporte ya no está pendiente, no es un fallo (el hook lo deja fuera de la cola).
      onError: (e) => (isApiError(e) && e.code === 'CONFLICT'
        ? toast({ title: t('moderation.alreadyResolved'), tone: 'info' })
        : toast({ title: communityErrorMessage(e, tErr), tone: 'danger' })),
    });
  if (reports.isPending) return <div className="grid gap-4" role="status" aria-label={t('moderation.loading')}><Skeleton className="h-32" /><Skeleton className="h-32" /></div>;
  if (reports.isError && !reports.data) return <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void reports.refetch()}>{t('wall.retry')}</Button>}>{t('errors.load')}</Alert>;
  if (items.length === 0) return <EmptyState illustration="success" title={t('moderation.queueEmpty')} />;
  return (
    <div className="grid gap-5">
      <ul className="grid gap-4" aria-label={t('moderation.queue')}>{items.map((r) => <Report key={r.id} courseId={courseId} report={r} onResolve={onResolve} />)}</ul>
      {reports.isFetchNextPageError ? <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void reports.fetchNextPage()}>{t('wall.retry')}</Button>}>{t('errors.load')}</Alert> : null}
      {reports.hasNextPage ? <div className="flex justify-center"><Button variant="secondary" loading={reports.isFetchingNextPage} onClick={() => void reports.fetchNextPage()}>{t('wall.loadMore')}</Button></div> : null}
    </div>
  );
}

/** Cola de reportes pendientes: solo para quien modera; el resto ve el estado «sin permiso» y no se pide la cola. */
export function ReportsView({ courseId, initialSpace }: { courseId: string; initialSpace?: SpaceInfo }) {
  const t = useTranslations('community');
  const space = useSpace(courseId, { initialData: initialSpace });
  return (
    <div className="grid gap-7">
      <header className="grid gap-4">
        <BackLink courseId={courseId} />
        <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{t('moderation.title')}</h1>
        <p className="text-sm text-fg-muted">{t('moderation.description')}</p>
      </header>
      {space.isPending ? <Skeleton className="h-32" />
        : space.data?.canModerate ? <Queue courseId={courseId} />
        : <Alert tone="info">{t('moderation.denied')}</Alert>}
    </div>
  );
}
