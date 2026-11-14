'use client';
import { useTranslations } from 'next-intl';
import { useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, Select, useToast } from '@/components/ui';
import type { ItemBlock } from '@/lib/api/types';
import { BLOCK_META, BLOCKS } from '@/lib/material/blocks';
import { quizErrorMessage } from '@/lib/quiz/errors';
import { useCreateQuiz } from '@/lib/quiz/hooks';
import { SETTINGS_LIMITS } from '@/lib/quiz/settings-form';

export interface AddQuizDialogProps {
  open: boolean; onOpenChange: (open: boolean) => void; courseId: string; sectionId: string;
  /** El apartado desde cuyo menú se abrió; ausente (la cabecera de la unidad): se propone «Evaluación». */
  block?: ItemBlock;
  onCloseAutoFocus?: (e: Event) => void;
}

/** «Cuestionario» del menú «Agregar»: crea el cuestionario en borrador con su título, en el apartado elegido (spec §10). */
export function AddQuizDialog({ open, onOpenChange, courseId, sectionId, block, onCloseAutoFocus }: AddQuizDialogProps) {
  const t = useTranslations('quiz.add');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('title')} description={t('body')} closeLabel={tc('close')} onCloseAutoFocus={onCloseAutoFocus}>
        <QuizForm courseId={courseId} sectionId={sectionId} initialBlock={block ?? 'ASSESSMENT'} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

function QuizForm({ courseId, sectionId, initialBlock, onClose }: { courseId: string; sectionId: string; initialBlock: ItemBlock; onClose: () => void }) {
  const t = useTranslations('quiz.add');
  const te = useTranslations('quiz.errors');
  const tu = useTranslations('units');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const create = useCreateQuiz(courseId);
  const titleRef = useRef<HTMLInputElement>(null);
  const [title, setTitle] = useState('');
  const [block, setBlock] = useState<ItemBlock>(initialBlock);
  const [titleError, setTitleError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (create.isPending) return;
    const clean = title.trim();
    if (!clean || clean.length > SETTINGS_LIMITS.title) {
      setTitleError(t('titleError', { max: SETTINGS_LIMITS.title }));
      titleRef.current?.focus();
      return;
    }
    setTitleError(null);
    setFormError(null);
    try {
      await create.mutateAsync({ sectionId, input: { title: clean, block } });
      toast({ title: t('created'), tone: 'success' });
      onClose();
    } catch (e) {
      setFormError(quizErrorMessage(e, te, 'quiz'));
    }
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor={`${uid}-title`} label={t('titleLabel')} error={titleError} required requiredLabel={tc('required')}>
        <Input ref={titleRef} id={`${uid}-title`} value={title} maxLength={SETTINGS_LIMITS.title} onChange={(e) => setTitle(e.target.value)} invalid={Boolean(titleError)} />
      </Field>
      <Field htmlFor={`${uid}-block`} label={t('blockLabel')} help={t('blockHelp')}>
        <Select id={`${uid}-block`} value={block} onValueChange={(v) => setBlock(v as ItemBlock)} options={BLOCKS.map((b) => ({ value: b, label: tu(BLOCK_META[b].labelKey) }))} />
      </Field>
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose} disabled={create.isPending}>{tc('cancel')}</Button>
        <Button type="submit" loading={create.isPending}>{t('create')}</Button>
      </DialogFooter>
    </form>
  );
}
