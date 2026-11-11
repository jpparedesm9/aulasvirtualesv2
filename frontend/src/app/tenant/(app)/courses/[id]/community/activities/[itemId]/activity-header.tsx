'use client';
import { BarChart3, CalendarClock, Pencil, ShieldCheck } from 'lucide-react';
import { AppLink } from '@/components/ui/app-link';
import { useEffect, useRef, useState } from 'react';
import { useFormatter, useTranslations } from 'next-intl';
import { Alert, Badge, Button, buttonVariants } from '@/components/ui';
import { activityRules } from '@/lib/community/activity-rules';
import { ForumMarkdown } from '@/lib/community/forum-markdown';
import type { ActivityDto, ActivityState, SpaceInfo } from '@/lib/community/types';
import { cn } from '@/lib/utils/cn';
import { LazyAddForumDialog } from '../../../content/lazy';

const DUE_SOON_MS = 48 * 3_600_000;
const TONE: Record<ActivityState, 'neutral' | 'success' | 'warning' | 'danger'> = { UPCOMING: 'neutral', OPEN: 'success', OVERDUE: 'warning', CLOSED: 'danger' };

/**
 * Herramientas del docente. El informe de participación lo ve quien modera el foro o edita el curso (como el servidor); «Editar», solo quien edita el curso (`course:update`). «Editar» reutiliza el diálogo de «Agregar → Foro»
 * (se descarga y se monta al pulsarlo la primera vez); el servidor decide en firme quién edita (`course:update`).
 */
function TeacherTools({ activity, canReport, canEdit }: { activity: ActivityDto; canReport: boolean; canEdit: boolean }) {
  const t = useTranslations('community.activity');
  const [open, setOpen] = useState(false);
  const [mounted, setMounted] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  return (
    <div role="group" aria-label={t('tools')} className="flex flex-wrap items-center gap-3">
      {canReport ? (
        <AppLink href={`/courses/${encodeURIComponent(activity.courseId)}/community/activities/${encodeURIComponent(activity.itemId)}/participation`}
          className={cn(buttonVariants({ variant: 'secondary', size: 'sm' }))}>
          <BarChart3 className="size-icon" aria-hidden strokeWidth={1.75} />{t('participationLink')}
        </AppLink>
      ) : null}
      {canEdit ? <Button ref={trigger} size="sm" variant="secondary" leading={<Pencil className="size-icon" aria-hidden strokeWidth={1.75} />} onClick={() => { setMounted(true); setOpen(true); }}>{t('edit')}</Button> : null}
      {mounted && canEdit ? (
        <LazyAddForumDialog open={open} onOpenChange={setOpen} courseId={activity.courseId} activity={activity}
          onCloseAutoFocus={(e) => { e.preventDefault(); trigger.current?.focus(); }} />
      ) : null}
    </div>
  );
}

/** Consigna, estado (siempre con texto), fechas, política con su explicación y lo que le falta al estudiante. */
export function ActivityHeader({ activity, space, canEdit = false, viewAsEditor = canEdit }: {
  activity: ActivityDto; space: SpaceInfo;
  /** Edita el curso ahora (`CourseAccess.canUpdate`, rebajado en un curso de solo lectura), resuelto por el servidor de la página. */ canEdit?: boolean;
  /** Tiene `course:update` sin mirar el periodo (`CourseAccess.canViewAsEditor`): decide el informe de participación, que es una lectura. */ viewAsEditor?: boolean;
}) {
  const t = useTranslations('community.activity');
  const format = useFormatter();
  // El reloj se lee tras montar: en el servidor no hay insignia y el cliente no difiere en la hidratación.
  const [now, setNow] = useState<number | null>(null);
  // eslint-disable-next-line react-hooks/set-state-in-effect -- leer el reloj del navegador tras hidratar
  useEffect(() => setNow(Date.now()), []);
  const when = (iso: string) => <time dateTime={iso}>{format.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' })}</time>;
  const { missing, respondFirstLocked } = activityRules(activity, space);
  const dueSoon = activity.state === 'OPEN' && !!activity.dueAt && now !== null && new Date(activity.dueAt).getTime() - now <= DUE_SOON_MS;

  return (
    <header className="grid gap-5">
      <div className="grid gap-3">
        <h1 className="break-words text-2xl font-semibold tracking-tight text-fg-primary">{activity.title}</h1>
        <div role="group" aria-label={t('statusLabel')} className="flex flex-wrap items-center gap-3">
          <Badge tone={TONE[activity.state]}>{t(`states.${activity.state}`)}</Badge>
          {dueSoon ? <Badge tone="warning">{t('dueSoon')}</Badge> : null}
        </div>
        {space.canModerate || viewAsEditor ? <TeacherTools activity={activity} canReport canEdit={canEdit} /> : null}
      </div>
      <div className="break-words rounded-xl border border-border-subtle bg-bg-surface p-6 text-sm text-fg-default"><ForumMarkdown source={activity.prompt} /></div>
      {activity.dueAt || activity.closeAt ? (
        <dl aria-label={t('datesLabel')} className="flex flex-wrap items-center gap-x-8 gap-y-2 text-sm text-fg-muted">
          {activity.dueAt ? <div className="inline-flex items-center gap-3"><CalendarClock className="size-icon" aria-hidden strokeWidth={1.75} /><dt>{t('dueAt')}</dt><dd className="text-fg-default">{when(activity.dueAt)}</dd></div> : null}
          {activity.closeAt ? <div className="inline-flex items-center gap-3"><CalendarClock className="size-icon" aria-hidden strokeWidth={1.75} /><dt>{t('closeAt')}</dt><dd className="text-fg-default">{when(activity.closeAt)}</dd></div> : null}
        </dl>
      ) : null}
      <div className="flex items-start gap-3 text-sm text-fg-muted">
        <ShieldCheck className="mt-1 size-icon shrink-0" aria-hidden strokeWidth={1.75} />
        <p><span className="font-medium text-fg-default">{t(`policies.${activity.policy}.label`)}.</span> {t(`policies.${activity.policy}.description`)}</p>
      </div>
      {missing || respondFirstLocked ? (
        <section aria-label={t('participation')} className="grid gap-3">
          {missing ? <p className="text-sm font-medium text-fg-primary">{t(`missing.${missing}`)}</p> : null}
          {respondFirstLocked ? <Alert tone="info">{t(space.writable ? 'respondFirstNotice' : 'respondFirstClosedNotice')}</Alert> : null}
        </section>
      ) : null}
    </header>
  );
}
