'use client';
import { ArrowRight, Check, Sparkles } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState } from 'react';
import { Alert, Button, Field, Input, Select, Textarea, useToast } from '@/components/ui';
import type { ItemBlock } from '@/lib/api/types';
import { isBriefDirty, validateForPlan } from '@/lib/designer/brief-form';
import { useDesign, useSaveDesign } from '@/lib/designer/hooks';
import { DURATION_WEEKS, LANGUAGES, LEVEL_MAX, OBJECTIVE_MAX, TONES, type DesignBrief, type DesignDraft } from '@/lib/designer/types';
import { BLOCKS, BLOCK_META } from '@/lib/material/blocks';
import { materialErrorMessage } from '@/lib/material/errors';
import { cn } from '@/lib/utils/cn';
import { SourcesField } from './sources-field';

/**
 * File: describe-step.tsx
 *
 * The "Describe" step of the class designer: objective, duration, level, language, tone and the sections to prepare, with
 * "Save draft" and "Propose plan".
 */

/** Interface: DescribeStepProps - What the design page hands to the "Describe" step. */
export interface DescribeStepProps {
  sectionId: string;
  draft: DesignDraft;
  /** Course page, where the step goes back to when the teacher leaves the designer. */
  courseHref: string;
  /** Called once the teacher asks for a plan and the brief is saved. */
  onProposed: () => void;
  /** Told whenever the form starts or stops having changes the server does not have. */
  onDirtyChange?: (dirty: boolean) => void;
}

/** Type: FormErrors - Inline errors of the form, as `validateForPlan` names them. */
type FormErrors = ReturnType<typeof validateForPlan>;

/** Constant: TINT - Soft background of a selected section, matching its `BLOCK_META` color (theme tokens, never literals). */
const TINT: Record<ItemBlock, string> = {
  RESOURCES: 'bg-accent-soft',
  ACTIVITIES: 'bg-status-warning-soft',
  ASSESSMENT: 'bg-status-info-soft',
  PROJECT: 'bg-status-success-soft',
  LIVE: 'bg-status-danger-soft',
};

/** Constant: RING - Border of a selected section, in the same color family as <TINT>. */
const RING: Record<ItemBlock, string> = {
  RESOURCES: 'ring-accent',
  ACTIVITIES: 'ring-status-warning',
  ASSESSMENT: 'ring-status-info',
  PROJECT: 'ring-status-success',
  LIVE: 'ring-status-danger',
};

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/**
 * Function: DescribeStep
 *
 * The form starts from the draft and is never re-synced from the cache (adding a source must not overwrite what the teacher
 * typed); only a successful save adopts the brief the server answered, so the form is clean afterwards. "Save draft" only
 * needs at least one section (the server refuses none); "Propose plan" runs the full validation, saves and calls
 * `onProposed`. A failed save shows the server message and keeps the typed data.
 */
export function DescribeStep({ sectionId, draft, onProposed, onDirtyChange }: DescribeStepProps) {
  const t = useTranslations('designer.describe');
  const tu = useTranslations('units');
  const tm = useTranslations('material');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const save = useSaveDesign(sectionId);
  const uid = useId();
  const ids = { objective: `${uid}-objective`, duration: `${uid}-duration`, level: `${uid}-level`, levels: `${uid}-levels`, language: `${uid}-language`, tone: `${uid}-tone`, blocks: `${uid}-blocks` };
  const objectiveRef = useRef<HTMLTextAreaElement>(null);
  const firstBlockRef = useRef<HTMLButtonElement>(null);

  const [form, setForm] = useState<DesignBrief>(() => draft.brief);
  const [errors, setErrors] = useState<FormErrors>({});
  const [serverError, setServerError] = useState<string | null>(null);
  const [pending, setPending] = useState<'save' | 'propose' | null>(null);

  // Compared with the cached draft (not the prop): after a save the cache holds the saved brief and the form is clean.
  const cached = useDesign(sectionId, draft);
  const dirty = isBriefDirty(form, cached.brief);
  const onDirtyRef = useRef(onDirtyChange);
  useEffect(() => { onDirtyRef.current = onDirtyChange; });
  useEffect(() => { onDirtyRef.current?.(dirty); }, [dirty]);

  /** Applies a change; an error already shown stays only while its field still fails. */
  const update = (patch: Partial<DesignBrief>) => {
    const next = { ...form, ...patch };
    setForm(next);
    setErrors((prev) => {
      const now = validateForPlan(next);
      return { objective: prev.objective && now.objective, blocks: prev.blocks && now.blocks };
    });
  };

  const toggleBlock = (block: ItemBlock) => update({
    blocks: form.blocks.includes(block) ? form.blocks.filter((b) => b !== block) : BLOCKS.filter((b) => b === block || form.blocks.includes(b)),
  });

  const submit = async (propose: boolean) => {
    const found = validateForPlan(form);
    const shown: FormErrors = propose ? found : { blocks: found.blocks };
    setErrors(shown);
    if (shown.objective) { objectiveRef.current?.focus(); return; }
    if (shown.blocks) { firstBlockRef.current?.focus(); return; }
    setServerError(null);
    setPending(propose ? 'propose' : 'save');
    const sent = form;
    try {
      const saved = await save.mutateAsync(sent);
      // What the teacher typed while saving is kept; otherwise the server's brief becomes the clean starting point.
      setForm((current) => (current === sent ? saved.brief : current));
      if (propose) onProposed();
      else toast({ title: t('savedToast'), tone: 'success' });
    } catch (e) {
      setServerError(materialErrorMessage(e, tm, te('generic')));
    } finally {
      setPending(null);
    }
  };

  const errorText = (key: 'objective' | 'blocks') => {
    const error = errors[key];
    if (key === 'objective' && error) return t(error === 'tooShort' ? 'objectiveTooShort' : 'objectiveRequired');
    if (key === 'blocks' && error) return t('blocksRequired');
    return undefined;
  };
  const blocksError = errorText('blocks');

  return (
    <div className="grid gap-8">
      {draft.ai !== 'READY' ? <Alert tone="warning">{t(`ai.${draft.ai}`)} {t('ai.saveHint')}</Alert> : null}

      <div className="grid gap-5 rounded-xl bg-bg-surface p-6 shadow-xs ring-1 ring-inset ring-border-subtle">
        <Field htmlFor={ids.objective} label={t('objective')} help={t('objectiveCount', { count: form.objective.length, max: OBJECTIVE_MAX })} error={errorText('objective')}>
          <Textarea ref={objectiveRef} id={ids.objective} rows={5} maxLength={OBJECTIVE_MAX} placeholder={t('objectivePlaceholder')}
            value={form.objective} onChange={(e) => update({ objective: e.target.value })} />
        </Field>
        <SourcesField sectionId={sectionId} draft={draft} />
      </div>

      <div className="grid grid-cols-1 gap-6 sm:grid-cols-2 lg:grid-cols-4">
        <Field htmlFor={ids.duration} label={t('duration')}>
          <Select id={ids.duration} value={String(form.durationWeeks)} onValueChange={(v) => update({ durationWeeks: Number(v) })}
            options={DURATION_WEEKS.map((n) => ({ value: String(n), label: t('weeks', { n }) }))} />
        </Field>
        <Field htmlFor={ids.level} label={t('level')}>
          <Input id={ids.level} list={ids.levels} maxLength={LEVEL_MAX} placeholder={t('levelPlaceholder')} autoComplete="off"
            value={form.level} onChange={(e) => update({ level: e.target.value })} />
        </Field>
        <Field htmlFor={ids.language} label={t('language')}>
          <Select id={ids.language} value={form.language} onValueChange={(v) => update({ language: v as DesignBrief['language'] })}
            options={LANGUAGES.map((l) => ({ value: l, label: t(`languages.${l}`) }))} />
        </Field>
        <Field htmlFor={ids.tone} label={t('tone')}>
          <Select id={ids.tone} value={form.tone} onValueChange={(v) => update({ tone: v as DesignBrief['tone'] })}
            options={TONES.map((tone) => ({ value: tone, label: t(`tones.${tone}`) }))} />
        </Field>
        <datalist id={ids.levels}>
          {draft.levelSuggestions.map((level) => <option key={level} value={level} />)}
        </datalist>
      </div>

      <fieldset className="grid gap-4" aria-describedby={blocksError ? `${ids.blocks}-error` : undefined}>
        <legend className="mb-4 text-sm font-medium text-fg-default">{t('blocks')}</legend>
        <div className="flex flex-wrap gap-4">
          {BLOCKS.map((block, i) => {
            const on = form.blocks.includes(block);
            const { icon: Icon, labelKey } = BLOCK_META[block];
            return (
              <button key={block} ref={i === 0 ? firstBlockRef : undefined} type="button" aria-pressed={on} onClick={() => toggleBlock(block)}
                className={cn('inline-flex min-h-control-sm items-center gap-3 rounded-full px-5 text-sm font-medium transition-colors duration-150 focus-visible:focus-ring',
                  on ? cn('text-fg-primary ring-2 ring-inset', TINT[block], RING[block]) : 'bg-bg-surface text-fg-muted ring-1 ring-inset ring-border-subtle hover:bg-fill-subtle')}>
                {on ? <Check className="size-icon-sm" {...ICON} /> : <Icon className="size-icon-sm" {...ICON} />}
                {tu(labelKey)}
              </button>
            );
          })}
        </div>
        {blocksError ? <p id={`${ids.blocks}-error`} role="alert" className="text-xs leading-snug text-status-danger-fg">{blocksError}</p> : null}
      </fieldset>

      {serverError ? <Alert tone="danger">{serverError}</Alert> : null}

      <div className="flex flex-wrap items-center justify-between gap-4">
        <Button variant="secondary" loading={pending === 'save'} disabled={pending !== null} onClick={() => void submit(false)}>{t('saveDraft')}</Button>
        <Button variant="ai" size="lg" loading={pending === 'propose'} disabled={pending !== null} onClick={() => void submit(true)}
          leading={<Sparkles className="size-icon" {...ICON} />} trailing={<ArrowRight className="size-icon" {...ICON} />}>
          {t('proposePlan')}
        </Button>
      </div>
    </div>
  );
}
