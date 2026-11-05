'use client';
import { useTranslations } from 'next-intl';
import { Suspense, lazy, useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, RadioGroup, Skeleton, useToast } from '@/components/ui';
import type { ItemBlock } from '@/lib/api/types';
import { useCreateActivity, useUpdateActivity } from '@/lib/community/activity';
import { communityErrorMessage } from '@/lib/community/errors';
import type { ActivityDto, SpacePolicyCode } from '@/lib/community/types';
import { BODY_PROBLEM_KEY, bodyProblem } from '@/lib/community/validate';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';

/**
 * El editor Markdown del muro va en su propio chunk: el diálogo no lo descarga hasta que se abre. `React.lazy` como el propio diálogo
 * (`./lazy`): un `next/dynamic` dentro de un chunk de `React.lazy` deja en el manifiesto de la ruta un chunk que Turbopack no emite.
 */
const Editor = lazy(() => import('../community/editor').then((m) => ({ default: m.Editor })));

const POLICIES: readonly SpacePolicyCode[] = ['OPEN', 'SINGLE_DEBATE', 'ONE_PER_STUDENT', 'RESPOND_FIRST'];
/** Mismos topes que el servidor: título 200 (`ForumMarkdownValidator.MAX_TITLE_LENGTH`) y consigna 10 000. */
const TITLE_MAX = 200;
const PROMPT_MAX = 10_000;

export interface AddForumDialogProps {
  open: boolean; onOpenChange: (open: boolean) => void; courseId: string;
  /** Alta: la sección donde se crea. */
  sectionId?: string;
  /** Alta: el apartado de la sección (ausente = el que decide el backend). */
  block?: ItemBlock;
  /** Edición: la actividad que se cambia (el formulario parte de sus valores). */
  activity?: ActivityDto;
  onCloseAutoFocus?: (e: Event) => void;
}

/** «Foro» del menú «Agregar»: crea el ítem de material + el espacio de la actividad (spec §8). Con `activity`, la edita. */
export function AddForumDialog({ open, onOpenChange, courseId, sectionId, block, activity, onCloseAutoFocus }: AddForumDialogProps) {
  const t = useTranslations('community.activity');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t(activity ? 'editDialogTitle' : 'dialogTitle')} description={t(activity ? 'editDialogBody' : 'dialogBody')} closeLabel={tc('close')} size="lg" onCloseAutoFocus={onCloseAutoFocus}>
        <ForumForm courseId={courseId} sectionId={sectionId} block={block} activity={activity} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

interface Errors { title?: string; prompt?: string; dueAt?: string; closeAt?: string }

// El formulario se monta al abrir: su estado empieza siempre vacío.
function ForumForm({ courseId, sectionId, block, activity, onClose }: { courseId: string; sectionId?: string; block?: ItemBlock; activity?: ActivityDto; onClose: () => void }) {
  const t = useTranslations('community.activity');
  const tCommunity = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const create = useCreateActivity(courseId);
  const update = useUpdateActivity(courseId, activity?.spaceId ?? '');
  const uid = useId();
  const [title, setTitle] = useState(activity?.title ?? '');
  const [prompt, setPrompt] = useState(activity?.prompt ?? '');
  const [policy, setPolicy] = useState<SpacePolicyCode>(activity?.policy ?? 'OPEN');
  const [acceptAnswers, setAcceptAnswers] = useState(activity?.acceptAnswers ?? false);
  const [dueAt, setDueAt] = useState(toLocalInput(activity?.dueAt));
  const [closeAt, setCloseAt] = useState(toLocalInput(activity?.closeAt));
  const [errors, setErrors] = useState<Errors>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  // El cerrojo síncrono evita crear dos foros con un doble clic (el estado `pending` llega en el render siguiente).
  const locked = useRef(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (locked.current) return;
    const cleanTitle = title.trim();
    const cleanPrompt = prompt.trim();
    const due = toIsoOrNull(dueAt);
    const close = toIsoOrNull(closeAt);
    const problem = bodyProblem(cleanPrompt);
    const next: Errors = {
      title: !cleanTitle ? t('titleRequired') : cleanTitle.length > TITLE_MAX ? t('titleTooLong', { max: TITLE_MAX }) : undefined,
      prompt: !cleanPrompt ? t('promptRequired') : cleanPrompt.length > PROMPT_MAX ? t('promptTooLong', { max: PROMPT_MAX })
        : problem ? tCommunity(BODY_PROBLEM_KEY[problem]) : undefined,
      dueAt: dueAt && !due ? t('invalidDate') : undefined,
      closeAt: closeAt && !close ? t('invalidDate') : due && close && new Date(close) < new Date(due) ? t('closeBeforeDue') : undefined,
    };
    setErrors(next);
    setFormError(null);
    if (next.title || next.prompt || next.dueAt || next.closeAt) return;
    locked.current = true;
    setPending(true);
    try {
      if (activity) {
        // Las fechas viajan siempre (`useUpdateActivity`); la política solo si cambió: con mensajes publicados el servidor rechaza cambiarla.
        await update.mutateAsync({ title: cleanTitle, prompt: cleanPrompt, acceptAnswers, ...(policy === activity.policy ? {} : { policy }), dueAt: due, closeAt: close });
      } else {
        await create.mutateAsync({ sectionId: sectionId ?? '', title: cleanTitle, prompt: cleanPrompt, policy, acceptAnswers, dueAt: due, closeAt: close, ...(block ? { block } : {}) });
      }
      toast({ title: t(activity ? 'saved' : 'created'), tone: 'success' });
      onClose();
    } catch (err) {
      setFormError(communityErrorMessage(err, tErr));
      locked.current = false;
      setPending(false);
    }
  };

  const policyId = `${uid}-policy`;
  const promptId = `${uid}-prompt`;
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor={`${uid}-title`} label={t('titleLabel')} error={errors.title} required requiredLabel={tc('required')}>
        <Input id={`${uid}-title`} value={title} maxLength={TITLE_MAX} onChange={(e) => setTitle(e.target.value)} disabled={pending} invalid={Boolean(errors.title)} />
      </Field>
      <div className="grid gap-3">
        <span className="text-sm font-medium text-fg-default">{t('prompt')}</span>
        <p id={`${promptId}-help`} className="text-xs text-fg-muted">{t('promptHelp')}</p>
        <Suspense fallback={<Skeleton className="h-40" />}><Editor id={promptId} label={t('prompt')} value={prompt} onChange={setPrompt} maxLength={PROMPT_MAX} invalid={Boolean(errors.prompt)} disabled={pending}
          describedBy={[`${promptId}-help`, errors.prompt ? `${promptId}-error` : null].filter(Boolean).join(' ')} /></Suspense>
        {errors.prompt ? <p id={`${promptId}-error`} className="text-sm text-status-danger-fg">{errors.prompt}</p> : null}
      </div>
      <div className="grid gap-3">
        <span id={policyId} className="text-sm font-medium text-fg-default">{t('policy')}</span>
        <RadioGroup aria-labelledby={policyId} value={policy} onValueChange={(v) => setPolicy(v as SpacePolicyCode)} className="gap-3"
          options={POLICIES.map((p) => ({ value: p, label: t(`policies.${p}.label`), description: t(`policies.${p}.description`), disabled: pending }))} />
      </div>
      <Checkbox id={`${uid}-accept`} checked={acceptAnswers} onCheckedChange={setAcceptAnswers} disabled={pending} label={t('acceptAnswers')} description={t('acceptAnswersHelp')} />
      <div className="grid gap-7 sm:grid-cols-2">
        <Field htmlFor={`${uid}-due`} label={t('dueAt')} help={t('dueAtHelp')} error={errors.dueAt}>
          <Input id={`${uid}-due`} type="datetime-local" value={dueAt} onChange={(e) => setDueAt(e.target.value)} disabled={pending} invalid={Boolean(errors.dueAt)} />
        </Field>
        <Field htmlFor={`${uid}-close`} label={t('closeAt')} help={t('closeAtHelp')} error={errors.closeAt}>
          <Input id={`${uid}-close`} type="datetime-local" value={closeAt} onChange={(e) => setCloseAt(e.target.value)} disabled={pending} invalid={Boolean(errors.closeAt)} />
        </Field>
      </div>
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose} disabled={pending}>{tc('cancel')}</Button>
        <Button type="submit" loading={pending}>{t(activity ? 'save' : 'create')}</Button>
      </DialogFooter>
    </form>
  );
}
