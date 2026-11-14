'use client';
import { Pencil, Plus, Search, Trash2 } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Button, Dialog, DialogContent, DialogFooter, Field, FormMessage, IconButton, Input, RadioGroup, Skeleton, Table, TableBody, TableCell,
  TableHead, TableHeader, TableRow, useToast,
} from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { PageResponse, ParticipantDto } from '@/lib/api/types';
import { isApiError } from '@/lib/api/problem';
import { fieldProblems, quizErrorMessage } from '@/lib/quiz/errors';
import { useDeleteOverride, useOverrides, useSaveOverride } from '@/lib/quiz/hooks';
import { SETTINGS_LIMITS } from '@/lib/quiz/settings-form';
import type { OverrideInput, QuizDto, QuizOverride } from '@/lib/quiz/types';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';
import { useDebounced } from '../use-debounced';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Excepciones por estudiante (spec §8, `course:update`): fechas, tiempo e intentos propios; lo vacío se hereda del cuestionario. */
export function QuizOverrides({ courseId, quiz }: { courseId: string; quiz: QuizDto }) {
  const t = useTranslations('quiz.overrides');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const f = useFormatter();
  const { toast } = useToast();
  const uid = useId();
  const list = useOverrides(courseId, quiz.itemId);
  const remove = useDeleteOverride(courseId, quiz.itemId);
  const canChange = quiz.canEdit && !quiz.readOnly;
  const [editing, setEditing] = useState<QuizOverride | 'new' | null>(null);
  const [removing, setRemoving] = useState<QuizOverride | null>(null);
  const name = (o: QuizOverride) => o.displayName ?? t('unknown');
  const date = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'long', timeStyle: 'short' }) : t('inherited'));
  const inherited = (v: number | null, text: (v: number) => string) => (v === null ? t('inherited') : text(v));

  return (
    <section aria-labelledby={`${uid}-heading`} className="grid gap-5">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div className="grid gap-1">
          <h3 id={`${uid}-heading`} className="text-base font-semibold text-fg-primary">{t('heading')}</h3>
          <p className="max-w-prose text-sm text-fg-muted">{t('description')}</p>
        </div>
        {canChange ? <Button variant="secondary" size="sm" leading={<Plus {...ICON} />} onClick={() => setEditing('new')}>{t('add')}</Button> : null}
      </div>
      {list.isPending ? <Skeleton className="h-24" aria-hidden /> : list.isError ? (
        <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void list.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
      ) : list.data.length === 0 ? <p className="text-sm text-fg-muted">{t('empty')}</p> : (
        <Table stack aria-labelledby={`${uid}-heading`}>
          <TableHeader>
            <TableRow>
              <TableHead>{t('student')}</TableHead><TableHead>{t('openAt')}</TableHead><TableHead>{t('closeAt')}</TableHead>
              <TableHead>{t('timeLimit')}</TableHead><TableHead>{t('attempts')}</TableHead>
              {canChange ? <TableHead><span className="sr-only">{tc('actions')}</span></TableHead> : null}
            </TableRow>
          </TableHeader>
          <TableBody>
            {list.data.map((o) => (
              <TableRow key={o.userId}>
                <TableCell rowHeader>{name(o)}</TableCell>
                <TableCell label={t('openAt')}>{date(o.openAt)}</TableCell>
                <TableCell label={t('closeAt')}>{date(o.closeAt)}</TableCell>
                <TableCell label={t('timeLimit')}>{inherited(o.timeLimitMinutes, (m) => t('minutes', { minutes: m }))}</TableCell>
                <TableCell label={t('attempts')}>{inherited(o.maxAttempts, String)}</TableCell>
                {canChange ? (
                  <TableCell className="whitespace-nowrap text-right">
                    <IconButton variant="ghost" size="sm" label={t('edit', { name: name(o) })} onClick={() => setEditing(o)}><Pencil {...ICON} className="size-icon" /></IconButton>
                    <IconButton variant="ghost" size="sm" label={t('remove', { name: name(o) })} onClick={() => setRemoving(o)}><Trash2 {...ICON} className="size-icon" /></IconButton>
                  </TableCell>
                ) : null}
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}

      {editing ? <OverrideDialog courseId={courseId} itemId={quiz.itemId} existing={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
      <AlertDialog open={removing !== null} onOpenChange={(o) => { if (!o) setRemoving(null); }}>
        {removing ? (
          <AlertDialogContent title={t('removeTitle', { name: name(removing) })} description={t('removeBody')} confirmLabel={t('removeConfirm')} cancelLabel={tc('cancel')} tone="danger"
            onConfirm={async () => { await remove.mutateAsync(removing.userId); setRemoving(null); toast({ title: t('removed'), tone: 'success' }); }}
            onError={(e) => toast({ title: quizErrorMessage(e, te, 'quiz'), tone: 'danger' })} />
        ) : null}
      </AlertDialog>
    </section>
  );
}

type Key = 'student' | 'openAt' | 'closeAt' | 'timeLimit' | 'attempts';
const ORDER: readonly Key[] = ['student', 'openAt', 'closeAt', 'timeLimit', 'attempts'];
const SERVER: Record<string, Key> = { openAt: 'openAt', closeAt: 'closeAt', timeLimitMinutes: 'timeLimit', maxAttempts: 'attempts' };
const whole = (s: string): number | null => (/^\d+$/.test(s.trim()) ? Number(s.trim()) : null);

/** Crear (eligiendo al estudiante) o reemplazar la excepción de una persona. */
function OverrideDialog({ courseId, itemId, existing, onClose }: { courseId: string; itemId: string; existing: QuizOverride | null; onClose: () => void }) {
  const t = useTranslations('quiz.overrides');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const id = (k: string) => `${uid}-${k}`;
  const save = useSaveOverride(courseId, itemId);
  const [search, setSearch] = useState('');
  const q = useDebounced(search.trim(), 300);
  const candidates = useApiQuery<PageResponse<ParticipantDto>>(['quiz-override-candidates', courseId, q],
    `tenant/courses/${encodeURIComponent(courseId)}/participants?role=student&status=ACTIVE&size=20&query=${encodeURIComponent(q)}`, { enabled: !existing && q.length > 0 });
  const [userId, setUserId] = useState(existing?.userId ?? '');
  const [openAt, setOpenAt] = useState(toLocalInput(existing?.openAt));
  const [closeAt, setCloseAt] = useState(toLocalInput(existing?.closeAt));
  const [timeLimit, setTimeLimit] = useState(existing?.timeLimitMinutes ? String(existing.timeLimitMinutes) : '');
  const [attempts, setAttempts] = useState(existing?.maxAttempts ? String(existing.maxAttempts) : '');
  const [errors, setErrors] = useState<Partial<Record<Key, string>>>({});
  const [formError, setFormError] = useState<string | null>(null);
  // El primer campo con error recibe el foco cuando el envío terminó.
  const focusKey = useRef<Key | null>(null);
  const [focusTick, setFocusTick] = useState(0);
  useEffect(() => {
    if (!focusKey.current || save.isPending) return;
    document.getElementById(`${uid}-${focusKey.current}`)?.focus();
    focusKey.current = null;
  }, [focusTick, save.isPending, uid]);
  const show = (next: Partial<Record<Key, string>>) => { setErrors(next); focusKey.current = ORDER.find((k) => next[k]) ?? null; setFocusTick((n) => n + 1); };

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (save.isPending) return;
    const open = toIsoOrNull(openAt);
    const close = toIsoOrNull(closeAt);
    const minutes = whole(timeLimit);
    const max = whole(attempts);
    const next: Partial<Record<Key, string>> = {
      student: userId ? undefined : t('errors.student'),
      openAt: openAt && !open ? t('errors.invalidDate') : undefined,
      closeAt: closeAt && !close ? t('errors.invalidDate') : open && close && new Date(open) >= new Date(close) ? t('errors.beforeOpen') : undefined,
      timeLimit: timeLimit.trim() && (minutes === null || minutes < 1 || minutes > SETTINGS_LIMITS.timeLimit) ? t('errors.timeLimit') : undefined,
      attempts: attempts.trim() && (max === null || max < 1 || max > SETTINGS_LIMITS.attempts) ? t('errors.attempts') : undefined,
    };
    setFormError(null);
    if (ORDER.some((k) => next[k])) { show(next); return; }
    const input: OverrideInput = { ...(open ? { openAt: open } : {}), ...(close ? { closeAt: close } : {}), ...(minutes ? { timeLimitMinutes: minutes } : {}), ...(max ? { maxAttempts: max } : {}) };
    if (Object.keys(input).length === 0) { setErrors({}); setFormError(t('errors.empty')); return; }
    setErrors({});
    try {
      await save.mutateAsync({ userId, input });
      toast({ title: t('saved'), tone: 'success' });
      onClose();
    } catch (e) {
      const server: Partial<Record<Key, string>> = {};
      for (const p of fieldProblems(e)) {
        const k = SERVER[p.field];
        if (k) server[k] = k === 'closeAt' && p.reason === 'beforeOpen' ? t('errors.beforeOpen') : k === 'timeLimit' ? t('errors.timeLimit') : k === 'attempts' ? t('errors.attempts') : t('errors.invalidDate');
      }
      if (Object.keys(server).length) show(server);
      else if (fieldProblems(e).some((p) => p.reason === 'empty')) setFormError(t('errors.empty'));
      // 404: la persona ya no es estudiante del curso o quien llama no la ve.
      else if (isApiError(e) && e.code === 'NOT_FOUND') setFormError(t('errors.studentNotFound'));
      else setFormError(quizErrorMessage(e, te, 'quiz'));
    }
  };

  const options = (candidates.data?.content ?? []).map((p) => ({ value: p.user.id, label: p.user.displayName, description: p.user.email }));
  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={existing ? t('editTitle', { name: existing.displayName ?? t('unknown') }) : t('newTitle')} description={t('description')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-6">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          {existing ? null : (
            <div className="grid gap-4">
              <Field htmlFor={id('student')} label={t('search')} help={t('searchHelp')} error={errors.student} required requiredLabel={tc('required')}>
                <Input id={id('student')} type="search" autoComplete="off" value={search} onChange={(e) => setSearch(e.target.value)} leadingIcon={<Search strokeWidth={1.75} />} />
              </Field>
              {q && candidates.isSuccess && options.length === 0 ? <FormMessage>{t('noMatches')}</FormMessage> : null}
              {options.length > 0 ? (
                <RadioGroup aria-label={t('matches')} value={userId} options={options} onValueChange={(v) => { setUserId(v); setErrors((e) => ({ ...e, student: undefined })); }} />
              ) : null}
            </div>
          )}
          <div className="grid gap-6 sm:grid-cols-2">
            <Field htmlFor={id('openAt')} label={t('openAtLabel')} help={t('inheritHelp')} error={errors.openAt}>
              <Input id={id('openAt')} type="datetime-local" value={openAt} onChange={(e) => setOpenAt(e.target.value)} />
            </Field>
            <Field htmlFor={id('closeAt')} label={t('closeAtLabel')} help={t('inheritHelp')} error={errors.closeAt}>
              <Input id={id('closeAt')} type="datetime-local" value={closeAt} onChange={(e) => setCloseAt(e.target.value)} />
            </Field>
            <Field htmlFor={id('timeLimit')} label={t('timeLimitLabel')} help={t('inheritHelp')} error={errors.timeLimit}>
              <Input id={id('timeLimit')} type="number" inputMode="numeric" min={1} max={SETTINGS_LIMITS.timeLimit} value={timeLimit} onChange={(e) => setTimeLimit(e.target.value)} />
            </Field>
            <Field htmlFor={id('attempts')} label={t('attemptsLabel')} help={t('inheritHelp')} error={errors.attempts}>
              <Input id={id('attempts')} type="number" inputMode="numeric" min={1} max={SETTINGS_LIMITS.attempts} value={attempts} onChange={(e) => setAttempts(e.target.value)} />
            </Field>
          </div>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={onClose} disabled={save.isPending}>{tc('cancel')}</Button>
            <Button type="submit" loading={save.isPending}>{t('save')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
