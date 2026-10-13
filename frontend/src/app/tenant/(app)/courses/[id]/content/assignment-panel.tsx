'use client';
import { AlertTriangle, Award, CheckCircle2, Clock, Lock, Paperclip, X } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Badge, Button, Field, FormMessage, IconButton, Input, Link, Skeleton, Textarea, UploadRow } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import type { MaterialItemDto } from '@/lib/api/types';
import { assignmentErrorMessage } from '@/lib/assignment/errors';
import { assignmentKey, useAssignment, useAssignmentUpload, useSubmit } from '@/lib/assignment/hooks';
import { canEditSubmission, nextBoundary, SUBMISSION_CONTENT_TYPES, validateSubmission, wordCount } from '@/lib/assignment/rules';
import type { AssignmentDto, SubmissionDto } from '@/lib/assignment/types';
import { UnsupportedFileTypeError } from '@/lib/material/errors';
import { contentTypeOf } from '@/lib/material/files';
import { formatBytes } from '@/lib/utils/datetime';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const ACCEPT = [...SUBMISSION_CONTENT_TYPES].join(',');
const isAbort = (e: unknown) => e instanceof DOMException && e.name === 'AbortError';
/** Un enlace solo se vuelve `<a>` si es https: nada de `javascript:` ni `data:` salido del DTO. */
const safeLink = (url: string | null) => { try { return url !== null && new URL(url).protocol === 'https:' ? url : null; } catch { return null; } };

/** Tope del texto de una entrega (`SubmissionService.MAX_TEXT_LENGTH`). */
const MAX_TEXT_LENGTH = 200_000;
const MIN_REFETCH_MS = 5_000;
const MAX_REFETCH_MS = 24 * 3_600_000;

/**
 * La ventana la decide el servidor: en vez de adelantarla con el reloj del dispositivo, se relee la tarea UNA vez poco después de la
 * próxima frontera (apertura, entrega, cierre). Cada frontera se relee a lo sumo una vez, de modo que un reloj local adelantado no
 * puede provocar un ciclo de lecturas.
 */
function useBoundaryRefetch(courseId: string, dto: AssignmentDto, fetchedAt: number) {
  const qc = useQueryClient();
  const handled = useRef(new Set<number>());
  const boundary = nextBoundary(dto, fetchedAt);
  useEffect(() => {
    if (boundary === null || handled.current.has(boundary)) return;
    const wait = boundary - Date.now() + 2_000;
    const delay = Math.min(MAX_REFETCH_MS, Math.max(MIN_REFETCH_MS, wait));
    const timer = setTimeout(() => {
      // Si el retraso se recortó a 24 h la frontera aún no llegó: la lectura reprograma (cambia `fetchedAt`) sin darla por atendida.
      if (delay >= wait) handled.current.add(boundary);
      void qc.invalidateQueries({ queryKey: assignmentKey(courseId, dto.itemId) });
    }, delay);
    return () => clearTimeout(timer);
  }, [boundary, fetchedAt, qc, courseId, dto.itemId]);
}

/** La tarea (ítem `ASSIGNMENT`) dentro del aula: enunciado, fechas, estado y entrega del estudiante; para quien califica, el acceso al panel de entregas. */
export function AssignmentPanel({ courseId, item }: { courseId: string; item: MaterialItemDto }) {
  const t = useTranslations('assignment.panel');
  const tc = useTranslations('common');
  const q = useAssignment(courseId, item.id);
  if (q.isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-24" /><Skeleton className="h-16" /><Skeleton className="h-40" /></div>;
  if (!q.data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void q.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  return <AssignmentBody courseId={courseId} dto={q.data} fetchedAt={q.dataUpdatedAt} />;
}

function AssignmentBody({ courseId, dto, fetchedAt }: { courseId: string; dto: AssignmentDto; fetchedAt: number }) {
  const t = useTranslations('assignment.panel');
  const tc = useTranslations('common');
  const f = useFormatter();
  const win = dto.window;
  useBoundaryRefetch(courseId, dto, fetchedAt);
  const sub = dto.submission;
  const graded = Boolean(sub?.gradedAt);
  const editable = canEditSubmission(dto);
  const [editing, setEditing] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const statusRef = useRef<HTMLDivElement>(null);
  const [focusTick, setFocusTick] = useState(0);
  const date = (iso: string) => f.dateTime(new Date(iso), { dateStyle: 'long', timeStyle: 'short' });

  // Tras entregar el foco va al resultado (estado «Entregada»); la tarea ya se releyó antes de que `mutateAsync` resolviera.
  useEffect(() => {
    if (focusTick > 0) statusRef.current?.focus();
  }, [focusTick]);

  const showForm = !dto.canGrade && editable && (sub === null || editing);
  const dates: Array<[string, string]> = [];
  if (dto.openAt) dates.push([t('opensAt'), date(dto.openAt)]);
  if (dto.dueAt) dates.push([t('dueAt'), date(dto.dueAt)]);
  if (dto.cutoffAt) dates.push([t('cutoffAt'), date(dto.cutoffAt)]);
  dates.push([t('maxPoints'), f.number(dto.maxPoints, { maximumFractionDigits: 2 })]);

  let status: { Icon: typeof Clock; tone: string; title: string; detail: string | null };
  if (graded && sub) status = { Icon: Award, tone: 'text-status-success-fg', title: t('graded'), detail: sub.gradedAt ? t('gradedAt', { date: date(sub.gradedAt) }) : null };
  else if (sub) status = { Icon: CheckCircle2, tone: 'text-status-success-fg', title: t('submitted'), detail: sub.submittedAt ? t('submittedAt', { date: date(sub.submittedAt) }) : null };
  else if (win === 'NOT_OPEN') status = { Icon: Clock, tone: 'text-fg-muted', title: t('statusNotOpen'), detail: dto.openAt ? t('notOpenDetail', { date: date(dto.openAt) }) : null };
  else if (win === 'CLOSED') status = { Icon: Lock, tone: 'text-status-danger-fg', title: t('statusClosed'), detail: t('closedDetail') };
  else if (win === 'LATE') status = { Icon: AlertTriangle, tone: 'text-status-warning-fg', title: t('statusLate'), detail: dto.cutoffAt ? t('lateDetailCutoff', { date: date(dto.cutoffAt) }) : t('lateDetailNoCutoff') };
  else status = { Icon: Clock, tone: 'text-status-info-fg', title: t('statusOpen'), detail: dto.dueAt ? t('openDetailDue', { date: date(dto.dueAt) }) : t('openDetailNoDue') };
  const { Icon } = status;

  return (
    <div className="grid gap-6">
      <section aria-labelledby={`${dto.itemId}-instructions`} className="grid gap-2">
        <h3 id={`${dto.itemId}-instructions`} className="text-sm font-semibold text-fg-primary">{t('instructions')}</h3>
        <p className="whitespace-pre-line break-words text-sm text-fg-default">{dto.instructions}</p>
      </section>

      <dl className="grid gap-x-8 gap-y-2 text-sm sm:grid-cols-2" aria-label={t('dates')}>
        {dates.map(([label, value]) => (
          <div key={label} className="flex flex-wrap gap-x-2">
            <dt className="text-fg-muted">{label}:</dt>
            <dd className="font-medium text-fg-primary">{value}</dd>
          </div>
        ))}
      </dl>

      <div ref={statusRef} role="status" tabIndex={-1} data-testid="assignment-status"
        className="grid gap-2 rounded-lg border border-border-subtle bg-bg-surface p-5 outline-none focus-visible:focus-ring">
        <div className="flex flex-wrap items-center gap-3">
          <Icon {...ICON} className={`size-icon ${status.tone}`} />
          <span className="font-semibold text-fg-primary">{status.title}</span>
          {sub?.late ? <Badge tone="warning" size="sm"><AlertTriangle {...ICON} className="size-3.5" />{t('lateBadge')}</Badge> : null}
          {graded && sub?.points !== null && sub?.points !== undefined
            ? <span className="ml-auto text-lg font-semibold tabular-nums text-fg-primary">{t('pointsOf', { points: f.number(sub.points, { maximumFractionDigits: 2 }), max: f.number(dto.maxPoints, { maximumFractionDigits: 2 }) })}</span> : null}
        </div>
        {status.detail ? <p className="text-sm text-fg-muted">{status.detail}</p> : null}
        {graded && sub?.feedback ? (
          <div className="grid gap-1 border-t border-border-subtle pt-3">
            <span className="text-xs font-medium text-fg-muted">{t('feedback')}</span>
            <p className="whitespace-pre-line break-words text-sm text-fg-default">{sub.feedback}</p>
          </div>
        ) : null}
        {sub && !graded && !editable && !dto.canGrade && win === 'CLOSED' ? <p className="text-sm text-fg-muted">{t('lockedNote')}</p> : null}
      </div>

      {notice ? <Alert tone="warning" onDismiss={() => setNotice(null)} dismissLabel={tc('close')}>{notice}</Alert> : null}

      {dto.canGrade ? (
        <div className="flex flex-wrap items-center gap-4">
          <Link href={`/courses/${encodeURIComponent(courseId)}/assignments/${encodeURIComponent(dto.itemId)}`} variant="button" buttonVariant="primary">{t('viewSubmissions')}</Link>
          <span className="text-sm text-fg-muted">{t('pendingToGrade', { count: dto.pendingToGrade ?? 0 })}</span>
        </div>
      ) : null}

      {sub && !dto.canGrade && !showForm ? (
        <div className="grid gap-4">
          <SubmittedContent sub={sub} />
          {editable ? <div><Button variant="secondary" onClick={() => setEditing(true)}>{t('replace')}</Button></div> : null}
        </div>
      ) : null}

      {showForm ? (
        <SubmissionForm key={sub?.id ?? 'new'} courseId={courseId} dto={dto} initial={sub} onCancel={sub ? () => setEditing(false) : undefined}
          lateWarning={win === 'LATE' && sub !== null && !sub.late}
          onSubmitted={() => { setEditing(false); setNotice(null); setFocusTick((n) => n + 1); }} onConflict={setNotice} />
      ) : null}
    </div>
  );
}

function SubmittedContent({ sub }: { sub: SubmissionDto }) {
  const t = useTranslations('assignment.panel');
  const link = safeLink(sub.linkUrl);
  return (
    <section aria-label={t('yourSubmission')} className="grid gap-4 rounded-lg border border-border-subtle p-5">
      {sub.text ? <div className="grid gap-1"><span className="text-xs font-medium text-fg-muted">{t('submittedText')}</span><p className="whitespace-pre-line break-words text-sm text-fg-default">{sub.text}</p></div> : null}
      {sub.linkUrl ? (
        <div className="grid gap-1">
          <span className="text-xs font-medium text-fg-muted">{t('submittedLink')}</span>
          {link ? <a href={link} target="_blank" rel="noopener noreferrer" className="break-all text-sm font-medium text-fg-link underline-offset-4 hover:underline focus-visible:focus-ring">{link}</a>
            : <p className="break-all text-sm text-fg-default">{sub.linkUrl}</p>}
        </div>
      ) : null}
      {sub.files.length > 0 ? (
        <div className="grid gap-1">
          <span className="text-xs font-medium text-fg-muted">{t('submittedFiles')}</span>
          <ul className="grid gap-1 text-sm text-fg-default">
            {sub.files.map((file) => (
              <li key={file.assetId} className="flex flex-wrap items-center gap-2"><Paperclip {...ICON} className="size-icon text-fg-muted" /><span className="break-all">{file.filename}</span><span className="text-xs text-fg-muted">{formatBytes(file.sizeBytes)}</span></li>
            ))}
          </ul>
        </div>
      ) : null}
    </section>
  );
}

interface FileItem { key: string; sig: string; name: string; contentType: string; sizeBytes: number; state: 'uploading' | 'done' | 'failed'; progress: number; assetId?: string; file?: File; error?: string }
type FieldName = 'text' | 'link' | 'files';

function SubmissionForm({ courseId, dto, initial, lateWarning, onCancel, onSubmitted, onConflict }: {
  courseId: string; dto: AssignmentDto; initial: SubmissionDto | null; lateWarning: boolean; onCancel?: () => void; onSubmitted: () => void; onConflict: (message: string) => void;
}) {
  const t = useTranslations('assignment.panel');
  const te = useTranslations('assignment.errors');
  const tc = useTranslations('common');
  const f = useFormatter();
  const uid = useId();
  const submit = useSubmit(courseId, dto.itemId);
  const upload = useAssignmentUpload(courseId, dto.itemId);
  const [text, setText] = useState(initial?.text ?? '');
  const [link, setLink] = useState(initial?.linkUrl ?? '');
  const [files, setFiles] = useState<FileItem[]>(() => (initial?.files ?? []).map((x) => ({ key: x.assetId, sig: x.assetId, name: x.filename, contentType: x.contentType, sizeBytes: x.sizeBytes, state: 'done', progress: 1, assetId: x.assetId })));
  const [pickError, setPickError] = useState<string | null>(null);
  const [server, setServer] = useState<{ field: FieldName; message: string } | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const locked = useRef(false);
  const controllers = useRef(new Map<string, AbortController>());
  const titleRef = useRef<HTMLHeadingElement>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const replacing = initial !== null;
  const seq = useRef(0);

  // Al abrir «Reemplazar entrega» el foco va al título del formulario; al cerrarlo se cancelan las subidas en curso.
  useEffect(() => {
    if (replacing) titleRef.current?.focus();
    const live = controllers.current;
    return () => { live.forEach((c) => c.abort()); live.clear(); };
  }, [replacing]);

  const patch = (key: string, next: Partial<FileItem>) => setFiles((cur) => cur.map((x) => (x.key === key ? { ...x, ...next } : x)));

  const start = (key: string, file: File) => {
    const ctrl = new AbortController();
    controllers.current.set(key, ctrl);
    patch(key, { state: 'uploading', progress: 0, error: undefined });
    upload(file, { signal: ctrl.signal, onProgress: (p) => patch(key, { progress: p / 100 }) })
      .then((done) => patch(key, { state: 'done', progress: 1, assetId: done.assetId, sizeBytes: done.sizeBytes }))
      .catch((e: unknown) => {
        if (isAbort(e)) return;
        patch(key, { state: 'failed', error: e instanceof UnsupportedFileTypeError ? t('typeNotAllowed', { name: file.name }) : assignmentErrorMessage(e, te) });
      })
      .finally(() => { if (controllers.current.get(key) === ctrl) controllers.current.delete(key); });
  };

  const remove = (key: string) => {
    controllers.current.get(key)?.abort();
    controllers.current.delete(key);
    setFiles((cur) => cur.filter((x) => x.key !== key));
    setServer((s) => (s?.field === 'files' ? null : s));
  };

  const pick = (list: FileList | null) => {
    if (!list || list.length === 0) return;
    const problems: string[] = [];
    const accepted: FileItem[] = [];
    let count = files.length;
    const seen = new Set(files.map((x) => x.sig));
    for (const file of Array.from(list)) {
      const sig = `${file.name}|${file.size}|${file.lastModified}`;
      if (seen.has(sig)) continue;
      seen.add(sig);
      const contentType = contentTypeOf(file);
      if (count >= dto.maxFiles) { problems.push(t('tooManyFiles', { max: dto.maxFiles })); break; }
      if (!SUBMISSION_CONTENT_TYPES.has(contentType)) { problems.push(t('typeNotAllowed', { name: file.name })); continue; }
      if (file.size <= 0 || file.size > dto.maxFileBytes) { problems.push(t('fileTooLarge', { name: file.name, max: formatBytes(dto.maxFileBytes) })); continue; }
      count += 1;
      accepted.push({ key: `${uid}-${seq.current++}`, sig, name: file.name, contentType, sizeBytes: file.size, state: 'uploading', progress: 0, file });
    }
    setPickError(problems.length > 0 ? problems.join(' ') : null);
    setServer((s) => (s?.field === 'files' ? null : s));
    if (accepted.length === 0) return;
    setFiles((cur) => [...cur, ...accepted]);
    accepted.forEach((a) => start(a.key, a.file!));
  };

  // Validación local (el servidor repite las reglas): por campo para mostrar cada error junto a su control.
  const live = files.filter((x) => x.state !== 'failed');
  const overall = validateSubmission(dto, { text, linkUrl: link, files: live.map((x) => ({ contentType: x.contentType, sizeBytes: x.sizeBytes })) });
  const textIssue = !dto.acceptText ? undefined : dto.maxWords !== null && wordCount(text) > dto.maxWords ? t('tooManyWords', { max: dto.maxWords })
    : text.trim().length > MAX_TEXT_LENGTH ? t('textTooLong', { max: f.number(MAX_TEXT_LENGTH) }) : undefined;
  const linkIssue = dto.acceptLink && link.trim() !== '' && validateSubmission(dto, { text: '', linkUrl: link, files: [] }) === 'linkNotHttps' ? t('linkNotHttps') : undefined;
  const filesIssue = dto.acceptFiles && live.length > dto.maxFiles ? t('tooManyFiles', { max: dto.maxFiles }) : undefined;
  const uploading = files.some((x) => x.state === 'uploading');
  const failed = files.some((x) => x.state === 'failed');
  const blocked = overall !== null || Boolean(textIssue || linkIssue || filesIssue) || uploading || failed || pending;
  const hint = uploading ? t('waitUploads') : failed ? t('fixFailed') : overall === 'empty' ? t('needContent') : null;
  const textError = textIssue ?? (server?.field === 'text' ? server.message : undefined);
  const linkError = linkIssue ?? (server?.field === 'link' ? server.message : undefined);
  const filesError = filesIssue ?? (server?.field === 'files' ? server.message : undefined) ?? pickError ?? undefined;

  const onSubmit = async (e: FormEvent) => {
    e.preventDefault();
    if (locked.current || blocked) return;
    locked.current = true;
    setPending(true);
    setServer(null);
    setFormError(null);
    try {
      await submit.mutateAsync({
        text: dto.acceptText && text.trim() !== '' ? text.trim() : null,
        linkUrl: dto.acceptLink && link.trim() !== '' ? link.trim() : null,
        assetIds: dto.acceptFiles ? files.filter((x) => x.state === 'done' && x.assetId).map((x) => x.assetId!) : [],
      });
      onSubmitted();
    } catch (err) {
      const message = assignmentErrorMessage(err, te);
      if (isApiError(err) && err.status === 409) onConflict(message);
      else if (isApiError(err) && err.status === 422) {
        const fe = err.fieldErrors;
        const field: FieldName = err.code === 'LINK_INVALID' || fe.linkUrl || fe.link ? 'link'
          : err.code === 'ASSET_INVALID' || fe.assetIds ? 'files'
          : fe.text ? 'text' : dto.acceptText ? 'text' : dto.acceptLink ? 'link' : 'files';
        setServer({ field, message });
      } else setFormError(message);
      locked.current = false;
      setPending(false);
    }
  };

  const filesId = `${uid}-files`;
  return (
    <form onSubmit={onSubmit} noValidate className="grid gap-6 rounded-lg border border-border-subtle p-5" aria-labelledby={`${uid}-title`}>
      <h3 id={`${uid}-title`} ref={titleRef} tabIndex={-1} className="text-base font-semibold text-fg-primary outline-none focus-visible:focus-ring">{initial ? t('replaceTitle') : t('formTitle')}</h3>
      {lateWarning ? <Alert tone="warning">{t('replaceLate')}</Alert> : null}
      {formError ? <Alert tone="danger">{formError}</Alert> : null}

      {dto.acceptText ? (
        <Field htmlFor={`${uid}-text`} label={t('textLabel')} error={textError}
          help={dto.maxWords !== null ? t('textCount', { count: wordCount(text), max: dto.maxWords }) : t('textCountNoMax', { count: wordCount(text) })}>
          <Textarea id={`${uid}-text`} value={text} rows={8} readOnly={pending} onChange={(e) => { setText(e.target.value); setServer((s) => (s?.field === 'text' ? null : s)); }} />
        </Field>
      ) : null}

      {dto.acceptLink ? (
        <Field htmlFor={`${uid}-link`} label={t('linkLabel')} help={t('linkHelp')} error={linkError}>
          <Input id={`${uid}-link`} type="url" inputMode="url" autoComplete="off" placeholder="https://" value={link} readOnly={pending}
            onChange={(e) => { setLink(e.target.value); setServer((s) => (s?.field === 'link' ? null : s)); }} />
        </Field>
      ) : null}

      {dto.acceptFiles ? (
        <div role="group" aria-labelledby={`${filesId}-label`} className="grid gap-4">
          <span id={`${filesId}-label`} className="text-sm font-medium text-fg-default">{t('filesLabel')}</span>
          <FormMessage id={`${filesId}-help`} tone="info">{t('filesHelp', { max: dto.maxFiles, size: formatBytes(dto.maxFileBytes) })}</FormMessage>
          {files.length > 0 ? (
            <ul className="grid gap-3">
              {files.map((x) => (
                <li key={x.key} className="flex items-start gap-2">
                  {x.state === 'done' ? (
                    <div className="flex min-w-0 flex-1 items-center gap-3 rounded-lg border border-border-subtle bg-bg-surface px-4 py-3">
                      <Paperclip {...ICON} className="size-icon shrink-0 text-fg-muted" />
                      <span className="min-w-0 flex-1 truncate text-sm font-medium text-fg-primary">{x.name}</span>
                      <span className="shrink-0 text-xs text-fg-muted">{formatBytes(x.sizeBytes)}</span>
                    </div>
                  ) : (
                    <UploadRow className="min-w-0 flex-1" name={x.name} state={x.state === 'failed' ? 'failed' : 'uploading'} progress={x.progress} error={x.error}
                      labels={{ state: x.state === 'failed' ? t('uploadFailed') : t('uploading'), progress: t('uploadProgress', { name: x.name }), pause: '', resume: '', // sin pausar: la subida solo se cancela o reintenta
                        retry: t('retryUpload', { name: x.name }), cancel: t('cancelUpload', { name: x.name }) }}
                      onCancel={() => remove(x.key)} onRetry={x.file ? () => start(x.key, x.file!) : undefined} />
                  )}
                  {x.state !== 'uploading' ? (
                    <IconButton label={t('removeFile', { name: x.name })} variant="ghost" disabled={pending} onClick={() => remove(x.key)}><X {...ICON} /></IconButton>
                  ) : null}
                </li>
              ))}
            </ul>
          ) : null}
          <div>
            <input ref={fileInput} type="file" multiple hidden accept={ACCEPT} tabIndex={-1} aria-hidden onChange={(e) => { pick(e.target.files); e.target.value = ''; }} />
            <Button variant="secondary" disabled={pending || files.length >= dto.maxFiles} onClick={() => fileInput.current?.click()} leading={<Paperclip {...ICON} />}
              aria-describedby={[`${filesId}-help`, filesError ? `${filesId}-error` : null].filter(Boolean).join(' ')}>{t('pickFiles')}</Button>
          </div>
          {filesError ? <FormMessage id={`${filesId}-error`} tone="error">{filesError}</FormMessage> : null}
        </div>
      ) : null}

      <div className="flex flex-wrap items-center gap-4">
        <Button type="submit" disabled={blocked} loading={pending} aria-describedby={hint ? `${uid}-hint` : undefined}>{t('submit')}</Button>
        {onCancel ? <Button variant="secondary" onClick={onCancel} disabled={pending}>{tc('cancel')}</Button> : null}
        {hint ? <p id={`${uid}-hint`} className="text-sm text-fg-muted">{hint}</p> : null}
      </div>
    </form>
  );
}
