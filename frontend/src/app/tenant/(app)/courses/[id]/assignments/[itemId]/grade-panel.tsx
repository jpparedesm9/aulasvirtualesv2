'use client';
import { Download } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useRef, useState, type FormEvent } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Field, Skeleton, Textarea, buttonVariants, useToast, Input } from '@/components/ui';
import { assignmentErrorMessage } from '@/lib/assignment/errors';
import { useGrade, useReturn, useSubmissionDetail } from '@/lib/assignment/hooks';
import { isHttpsUrl, normalizePoints } from '@/lib/assignment/rules';
import type { SubmissionDetailDto } from '@/lib/assignment/types';
import { isApiError } from '@/lib/api/problem';
import { cn } from '@/lib/utils/cn';
import { formatBytes } from '@/lib/utils/datetime';

/** Mismo tope que el servidor (`GradingService.MAX_FEEDBACK`). */
const FEEDBACK_MAX = 10_000;

export interface GradePanelProps {
  courseId: string; itemId: string; userId: string; displayName: string; maxPoints: number;
  /** Curso de solo lectura (periodo cerrado): la entrega y la nota se ven, pero calificar y devolver quedan desactivados. */
  readOnly?: boolean;
  /** La calificación se guardó (`graded`) o la entrega se devolvió (`returned`): quien llama cierra el panel y mueve el foco. */
  onDone: (kind: 'graded' | 'returned') => void;
}

/** La entrega de un estudiante (texto, enlace, archivos) y el formulario para calificarla o devolverla. Se monta con la entrega elegida. */
export function GradePanel({ courseId, itemId, userId, displayName, maxPoints, readOnly = false, onDone }: GradePanelProps) {
  const t = useTranslations('assignment.grade');
  const detail = useSubmissionDetail(courseId, itemId, userId);
  if (!detail.data) {
    if (!detail.isError) return <div className="grid gap-5 p-6" role="status" aria-label={t('loading')}><Skeleton className="h-6 w-48" /><Skeleton className="h-32" /></div>;
    return (
      <div className="p-6">
        <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void detail.refetch()}>{t('retry')}</Button>}>{t('loadError')}</Alert>
      </div>
    );
  }
  return <GradeBody key={detail.data.submission.id} courseId={courseId} itemId={itemId} userId={userId} displayName={displayName} maxPoints={maxPoints} readOnly={readOnly} data={detail.data} onDone={onDone} />;
}

function GradeBody({ courseId, itemId, userId, displayName, maxPoints, readOnly, data, onDone }: GradePanelProps & { data: SubmissionDetailDto }) {
  const t = useTranslations('assignment.grade');
  const tErr = useTranslations('assignment.errors');
  const tc = useTranslations('common');
  const format = useFormatter();
  const { toast } = useToast();
  const grade = useGrade(courseId, itemId, userId);
  const ret = useReturn(courseId, itemId, userId);
  const sub = data.submission;
  const [points, setPoints] = useState(sub.points !== null ? String(sub.points) : '');
  const [feedback, setFeedback] = useState(sub.feedback ?? '');
  const [pointsError, setPointsError] = useState<string | null>(null);
  const [feedbackError, setFeedbackError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [confirm, setConfirm] = useState(false);
  const [saving, setSaving] = useState(false);
  const pointsRef = useRef<HTMLInputElement>(null);
  const locked = useRef(false);
  const when = (iso: string) => format.dateTime(new Date(iso), { dateStyle: 'long', timeStyle: 'short' });
  const maxLabel = format.number(maxPoints);
  const graded = sub.gradedAt !== null;

  const save = async (e: FormEvent) => {
    e.preventDefault();
    if (locked.current || readOnly) return;
    const n = normalizePoints(points);
    const cleanFeedback = feedback.trim();
    setFormError(null);
    const pe = n === null ? t('pointsInvalid') : n > maxPoints ? t('pointsTooHigh', { max: maxLabel }) : null;
    const fe = cleanFeedback.length > FEEDBACK_MAX ? t('feedbackTooLong', { max: format.number(FEEDBACK_MAX) }) : null;
    setPointsError(pe);
    setFeedbackError(fe);
    if (pe || n === null) { pointsRef.current?.focus(); return; }
    if (fe) return;
    locked.current = true;
    setSaving(true);
    try {
      await grade.mutateAsync({ points: n, feedback: cleanFeedback || null });
      toast({ title: t('saved'), tone: 'success' });
      onDone('graded');
    } catch (err) {
      const fieldMessage = isApiError(err) ? err.fieldErrors.points : undefined;
      if (fieldMessage) { setPointsError(fieldMessage); pointsRef.current?.focus(); } else setFormError(assignmentErrorMessage(err, tErr));
    } finally {
      locked.current = false;
      setSaving(false);
    }
  };

  return (
    <div className="grid gap-7 p-6">
      <div className="flex flex-wrap items-center gap-3">
        <Badge tone={graded ? 'success' : sub.late ? 'warning' : 'accent'}>{graded ? t('graded') : sub.late ? t('late') : t('submitted')}</Badge>
        {graded && sub.late ? <Badge tone="warning">{t('late')}</Badge> : null}
        {sub.submittedAt ? <span className="text-xs text-fg-muted">{t('submittedAt', { date: when(sub.submittedAt) })}</span> : null}
      </div>

      <section className="grid gap-5" aria-label={displayName}>
        {sub.text ? (
          <div className="grid gap-2"><h3 className="text-sm font-medium text-fg-default">{t('text')}</h3><p className="whitespace-pre-line break-words text-sm text-fg-default">{sub.text}</p></div>
        ) : null}
        {sub.linkUrl ? (
          <div className="grid gap-2">
            <h3 className="text-sm font-medium text-fg-default">{t('link')}</h3>
            {isHttpsUrl(sub.linkUrl)
              ? <a href={sub.linkUrl} target="_blank" rel="noopener noreferrer" className="break-all text-sm text-fg-link underline focus-visible:focus-ring">{sub.linkUrl}</a>
              : <p className="break-all text-sm text-fg-default">{t('linkUnsafe', { url: sub.linkUrl })}</p>}
          </div>
        ) : null}
        {data.files.length > 0 ? (
          <div className="grid gap-2">
            <h3 className="text-sm font-medium text-fg-default">{t('files')}</h3>
            <ul className="grid gap-3">
              {data.files.map((f) => (
                <li key={f.assetId} className="flex flex-wrap items-center gap-3">
                  <a href={f.url} target="_blank" rel="noopener noreferrer" aria-label={t('download', { name: f.filename })} className={cn(buttonVariants({ variant: 'secondary', size: 'sm' }), 'max-w-full')}>
                    <Download className="size-icon" aria-hidden strokeWidth={1.75} /><span className="truncate">{f.filename}</span>
                  </a>
                  <span className="text-xs text-fg-muted">{formatBytes(f.sizeBytes)}</span>
                </li>
              ))}
            </ul>
          </div>
        ) : null}
        {!sub.text && !sub.linkUrl && data.files.length === 0 ? <p className="text-sm text-fg-muted">{t('noContent')}</p> : null}
      </section>

      <form onSubmit={save} noValidate className="grid gap-5">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="grade-points" label={t('points')} help={t('pointsHelp', { max: maxLabel })} error={pointsError ?? undefined} required requiredLabel={tc('required')}>
          <Input ref={pointsRef} id="grade-points" inputMode="decimal" value={points} onChange={(e) => setPoints(e.target.value)} disabled={saving || readOnly} invalid={Boolean(pointsError)} />
        </Field>
        <Field htmlFor="grade-feedback" label={t('feedback')} help={t('feedbackHelp')} error={feedbackError ?? undefined}>
          <Textarea id="grade-feedback" rows={4} value={feedback} onChange={(e) => setFeedback(e.target.value)} disabled={saving || readOnly} invalid={Boolean(feedbackError)} />
        </Field>
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={saving} disabled={readOnly}>{t('save')}</Button>
          {graded ? <Button variant="secondary" onClick={() => setConfirm(true)} disabled={saving || readOnly}>{t('returnSubmission')}</Button> : null}
        </div>
      </form>

      <AlertDialog open={confirm} onOpenChange={setConfirm}>
        <AlertDialogContent tone="danger" title={t('returnTitle', { name: displayName })} description={t('returnBody')} confirmLabel={t('returnConfirm')} cancelLabel={tc('cancel')}
          onError={(err) => { setConfirm(false); setFormError(assignmentErrorMessage(err, tErr)); }}
          onConfirm={async () => {
            await ret.mutateAsync();
            setConfirm(false);
            toast({ title: t('returned'), tone: 'success' });
            onDone('returned');
          }} />
      </AlertDialog>
    </div>
  );
}
