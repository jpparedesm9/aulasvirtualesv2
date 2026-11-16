'use client';
import { Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type ChangeEvent, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, IconButton, Input, Select, Skeleton, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { fieldErrorMessage, fieldProblems, quizErrorMessage } from '@/lib/quiz/errors';
import { useBankCategories, useQuestion, useSaveQuestion } from '@/lib/quiz/hooks';
import { emptyForm, formFrom, LIMITS, toInput, validateForm, type FormErrors, type QuestionForm } from '@/lib/quiz/question-form';
import type { QuestionDto, QuestionImage, QuestionType, QuizUse } from '@/lib/quiz/types';
import { MAX_QUESTION_IMAGES, QUESTION_IMAGE_TYPES, uploadQuestionImage } from '@/lib/quiz/upload';
import { MarkdownField } from './fields';
import { TypeEditor } from './type-editors';

/** Qué abre el editor: una pregunta nueva de un tipo (en una categoría; nula = la por omisión) o una existente. */
export type EditorTarget = { create: QuestionType; categoryId: string | null } | { edit: string };

/**
 * Crear o editar una pregunta del banco: datos comunes (categoría, nombre, enunciado con vista previa, imágenes, puntaje, retroalimentación)
 * y el editor de su tipo. Valida con las reglas del servidor antes de enviar y coloca los errores del 422 en su campo. Si la pregunta ya
 * tiene intentos en algún cuestionario, avisa y ofrece «Guardar como pregunta nueva» (deja la original y esos intentos intactos).
 * Con `readOnly` (periodo cerrado) solo se consulta.
 */
export function QuestionEditorDialog({ courseId, open, onOpenChange, target, onSaved, readOnly = false }: {
  courseId: string; open: boolean; onOpenChange: (open: boolean) => void; target: EditorTarget; /** Con la pregunta guardada; las listas del banco ya se refrescan solas. */ onSaved?: (saved: QuestionDto) => void; readOnly?: boolean;
}) {
  const tc = useTranslations('common');
  const t = useTranslations('quiz.bank');
  const te = useTranslations('quiz.errors');
  const editing = 'edit' in target ? target.edit : null;
  const question = useQuestion(courseId, editing);
  const type = 'create' in target ? target.create : question.data?.type;
  const title = !type ? tc('loading') : t(`editor.${'create' in target ? 'newTitle' : readOnly ? 'viewTitle' : 'editTitle'}`, { type: t(`types.${type}`) });
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={title} closeLabel={tc('close')} size="lg">
        {'create' in target ? (
          <EditorForm courseId={courseId} initial={emptyForm(target.create, target.categoryId)} onClose={() => onOpenChange(false)} onSaved={onSaved} readOnly={readOnly} />
        ) : question.data ? (
          <EditorForm key={question.data.id} courseId={courseId} question={question.data} initial={formFrom(question.data)} onClose={() => onOpenChange(false)} onSaved={onSaved} readOnly={readOnly} />
        ) : question.isError ? (
          <Alert tone="danger">{quizErrorMessage(question.error, te)}</Alert>
        ) : <Skeleton className="h-72" aria-hidden />}
      </DialogContent>
    </Dialog>
  );
}

/** Campos comunes que el formulario pinta; un error del servidor fuera de ellos (y de `data.*`) va al aviso general. */
const COMMON = new Set(['name', 'textMd', 'generalFeedbackMd', 'defaultPoints', 'categoryId', 'images']);

function EditorForm({ courseId, question, initial, onClose, onSaved, readOnly }: {
  courseId: string; question?: QuestionDto; initial: QuestionForm; onClose: () => void; onSaved?: (saved: QuestionDto) => void; readOnly: boolean;
}) {
  const t = useTranslations('quiz.bank.editor');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const formRef = useRef<HTMLFormElement>(null);
  const [form, setForm] = useState(initial);
  const [errors, setErrors] = useState<FormErrors>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [focusTick, setFocusTick] = useState(0);
  const save = useSaveQuestion(courseId);
  const categories = useBankCategories(courseId);
  const uses: QuizUse[] = question?.usedInQuizzesWithAttempts ?? [];

  // Tras marcar errores, el primer campo inválido recibe el foco (cuando ya no está deshabilitado por el envío).
  useEffect(() => {
    if (focusTick === 0 || save.isPending) return;
    const invalid = formRef.current?.querySelector<HTMLElement>('[aria-invalid="true"]');
    // Un grupo de opciones no recibe el foco: va a la opción marcada o, si no hay, a la primera.
    const target = invalid?.getAttribute('role') === 'radiogroup'
      ? invalid.querySelector<HTMLElement>('[role="radio"][aria-checked="true"]') ?? invalid.querySelector<HTMLElement>('[role="radio"]')
      : invalid;
    target?.focus();
  }, [focusTick, save.isPending]);

  const update = (patch: Partial<QuestionForm>, paths: string[] = []) => {
    setForm((f) => ({ ...f, ...patch }));
    if (paths.length > 0) setErrors((old) => Object.fromEntries(Object.entries(old).filter(([k]) => !paths.includes(k))));
    setFormError(null);
  };
  const message = (path: string) => (errors[path] ? fieldErrorMessage({ field: path, reason: errors[path] }, te) : undefined);
  const id = (k: string) => `${uid}-${k}`;

  const submit = async (asNew: boolean) => {
    if (save.isPending || readOnly) return;
    const local = validateForm(form);
    setErrors(local);
    if (Object.keys(local).length > 0) {
      setFormError(t('fixErrors'));
      setFocusTick((n) => n + 1);
      return;
    }
    setFormError(null);
    try {
      const saved = await save.mutateAsync({ id: question?.id, input: toInput(form), asNew });
      toast({ title: asNew ? t('savedAsNew') : t('saved'), tone: 'success' });
      onSaved?.(saved);
      onClose();
    } catch (e) {
      const problems = fieldProblems(e);
      if (isApiError(e) && e.code === 'VALIDATION' && problems.length > 0) {
        const mapped: FormErrors = {};
        for (const p of problems) {
          const key = p.field.startsWith('images') ? 'images' : p.field;
          if (!(key in mapped)) mapped[key] = p.reason;
        }
        setErrors(mapped);
        const stray = Object.keys(mapped).filter((k) => !COMMON.has(k) && !k.startsWith('data.'));
        setFormError(stray.length > 0 ? stray.map((k) => fieldErrorMessage({ field: k, reason: mapped[k]! }, te)).join(' ') : t('fixErrors'));
        setFocusTick((n) => n + 1);
      } else {
        setFormError(quizErrorMessage(e, te));
      }
    }
  };
  const onSubmit = (e: FormEvent) => { e.preventDefault(); void submit(false); };

  const categoryOptions = (categories.data ?? []).map((c) => ({ value: c.id, label: c.name }));
  const describes = form.type === 'DESCRIPTION';
  return (
    <form ref={formRef} onSubmit={onSubmit} noValidate className="grid gap-7">
      {readOnly ? <Alert tone="info">{t('readOnly')}</Alert> : null}
      {uses.length > 0 && !readOnly ? <Alert tone="warning" title={t('usedTitle')}>{t('usedBody', { titles: uses.map((u) => u.title).join(', ') })}</Alert> : null}
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <fieldset disabled={readOnly} className="grid min-w-0 gap-7">
        <div className="grid gap-5 sm:grid-cols-2">
          <Field htmlFor={id('name')} label={t('name')} help={t('nameHelp')} error={message('name')}>
            <Input id={id('name')} value={form.name} maxLength={LIMITS.name} autoComplete="off" invalid={!!message('name')} onChange={(e) => update({ name: e.target.value }, ['name'])} />
          </Field>
          <Field htmlFor={id('category')} label={t('category')} error={message('categoryId')}>
            <Select id={id('category')} value={form.categoryId ?? ''} placeholder={t('categoryDefault')} options={categoryOptions} invalid={!!message('categoryId')} onValueChange={(categoryId) => update({ categoryId }, ['categoryId'])} />
          </Field>
        </div>
        <MarkdownField id={id('text')} label={t('text')} previewLabel={t('previewText')} value={form.textMd} max={LIMITS.textMd} rows={5} error={message('textMd')} onChange={(textMd) => update({ textMd }, ['textMd'])} />
        <ImagesField courseId={courseId} images={form.images} error={message('images')} disabled={readOnly} onChange={(images) => update({ images }, ['images'])} />
        {describes ? null : (
          <Field htmlFor={id('points')} label={t('points')} help={t('pointsHelp')} error={message('defaultPoints')} className="sm:max-w-xs">
            <Input id={id('points')} inputMode="decimal" autoComplete="off" value={form.defaultPoints} invalid={!!message('defaultPoints')} onChange={(e) => update({ defaultPoints: e.target.value }, ['defaultPoints'])} />
          </Field>
        )}
        <TypeEditor form={form} update={update} message={message} uid={uid} />
        {describes ? null : (
          <MarkdownField id={id('feedback')} label={t('generalFeedback')} help={t('generalFeedbackHelp')} previewLabel={t('previewFeedback')} value={form.generalFeedbackMd} max={LIMITS.markdown} rows={3}
            error={message('generalFeedbackMd')} onChange={(generalFeedbackMd) => update({ generalFeedbackMd }, ['generalFeedbackMd'])} />
        )}
      </fieldset>
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{readOnly ? tc('close') : tc('cancel')}</Button>
        {readOnly ? null : (
          <>
            {question && uses.length > 0 ? <Button variant="secondary" loading={save.isPending && save.variables?.asNew === true} onClick={() => void submit(true)}>{t('saveAsNew')}</Button> : null}
            <Button type="submit" loading={save.isPending && save.variables?.asNew !== true}>{t('save')}</Button>
          </>
        )}
      </DialogFooter>
    </form>
  );
}

/** Hasta 5 imágenes de la pregunta, subidas como los archivos de una tarea (ticket → S3 → cerrar), que se muestran tras el enunciado. */
function ImagesField({ courseId, images, onChange, error, disabled }: { courseId: string; images: QuestionImage[]; onChange: (images: QuestionImage[]) => void; error?: string; disabled: boolean }) {
  const t = useTranslations('quiz.bank.editor');
  const te = useTranslations('quiz.errors');
  const uid = useId();
  const [uploading, setUploading] = useState<string | null>(null);
  const [uploadError, setUploadError] = useState<string | null>(null);
  // La lista más reciente: varias subidas seguidas se encadenan sobre ella, no sobre la del render en que empezaron.
  const latest = useRef(images);
  useEffect(() => { latest.current = images; }, [images]);
  const full = images.length >= MAX_QUESTION_IMAGES;

  const onFiles = async (e: ChangeEvent<HTMLInputElement>) => {
    const input = e.target;
    const files = Array.from(input.files ?? []).slice(0, MAX_QUESTION_IMAGES - latest.current.length);
    input.value = '';
    setUploadError(null);
    for (const file of files) {
      setUploading(file.name);
      try {
        const done = await uploadQuestionImage(courseId, file);
        latest.current = [...latest.current, done];
        onChange(latest.current);
      } catch (err) {
        setUploadError(quizErrorMessage(err, te));
        break;
      }
    }
    setUploading(null);
  };

  return (
    <div className="grid gap-4">
      <Field htmlFor={uid} label={t('images')} help={t('imagesHelp', { max: MAX_QUESTION_IMAGES })} error={uploadError ?? error}>
        <input id={uid} type="file" multiple accept={[...QUESTION_IMAGE_TYPES].join(',')} disabled={disabled || full || uploading !== null} onChange={onFiles}
          className="block w-full text-sm text-fg-default file:mr-5 file:rounded-md file:border-0 file:bg-fill-subtle file:px-6 file:py-3 file:text-sm file:font-medium disabled:opacity-50" />
      </Field>
      {/* Región viva siempre montada: solo cambia su texto (una que nace con él no se anuncia). */}
      <p role="status" className={uploading ? 'text-sm text-fg-muted' : 'sr-only'}>{uploading ? t('uploading', { name: uploading }) : ''}</p>
      {images.length > 0 ? (
        <ul className="flex flex-wrap gap-4">
          {images.map((img, i) => (
            <li key={img.assetId} className="relative">
              {img.url
                // Imágenes privadas con URL firmada de 10 minutos: `next/image` no aporta nada aquí.
                ? <img src={img.url} alt={t('imageAlt', { n: i + 1 })} className="size-24 rounded-md border border-border-subtle object-cover" />
                : <span className="flex size-24 items-center justify-center rounded-md border border-border-subtle p-2 text-center text-xs text-fg-muted">{t('imagePending', { n: i + 1 })}</span>}
              {disabled ? null : (
                <IconButton label={t('removeImage', { n: i + 1 })} size="sm" className="absolute -right-3 -top-3" onClick={() => onChange(images.filter((x) => x.assetId !== img.assetId))}>
                  <Trash2 className="size-icon-sm" strokeWidth={1.75} aria-hidden />
                </IconButton>
              )}
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}
