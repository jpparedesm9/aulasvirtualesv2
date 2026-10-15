'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, Select, Textarea, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import type { AiModel, AiModelKind, AiModelUpsert, AiProvider } from '@/lib/api/types';

/** Cota del backend (`ModelUpsert`): precios ≥ 0, cupo 1–10000, dimensiones 64–8192, orden 0–100000. */
const inRange = (v: string, min: number, max: number, int: boolean) => {
  const n = Number(v);
  return v !== '' && Number.isFinite(n) && n >= min && n <= max && (!int || Number.isInteger(n));
};
const price = () => z.string().check(z.trim(), z.refine((v) => v === '' || inRange(v, 0, Number.MAX_SAFE_INTEGER, false), 'numberInvalid'));
const int = (min: number, max: number) => z.string().check(z.trim(), z.refine((v) => inRange(v, min, max, true), 'numberInvalid'));

function parseExtra(s: string): Record<string, unknown> | null | undefined {
  if (!s) return null;
  try { const v: unknown = JSON.parse(s); return v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : undefined; } catch { return undefined; }
}

const schema = z.object({
  provider: z.enum(['BEDROCK', 'DEEPINFRA', 'ANTHROPIC']), kind: z.enum(['CHAT', 'EMBEDDING']),
  modelId: z.string().check(z.trim(), z.minLength(1, 'required'), z.maxLength(160)), label: z.string().check(z.trim(), z.minLength(1, 'required'), z.maxLength(80)),
  priceIn: price(), priceOut: price(), priceCached: price(), maxConcurrency: int(1, 10000), supportsJson: z.boolean(), dimensions: z.string().check(z.trim()),
  extraParams: z.string().check(z.trim(), z.maxLength(2000), z.refine((s) => parseExtra(s) !== undefined, 'extraParamsInvalid')),
  active: z.boolean(), sortOrder: int(0, 100000), notes: z.string().check(z.trim(), z.maxLength(500)),
}).check(z.refine((v) => v.kind !== 'EMBEDDING' || v.dimensions === '' || inRange(v.dimensions, 64, 8192, true), { path: ['dimensions'], error: 'numberInvalid' }));
type Values = z.output<typeof schema>;

const toNum = (s: string): number | null => (s === '' ? null : Number(s));
/** Siempre envía `supportsJson` y `active` (el backend los exige); las dimensiones solo aplican a Embeddings y el modo JSON solo a Chat. */
function toBody(v: Values): AiModelUpsert {
  const embedding = v.kind === 'EMBEDDING';
  return {
    provider: v.provider as AiProvider, kind: v.kind as AiModelKind, modelId: v.modelId, label: v.label, priceIn: toNum(v.priceIn), priceOut: toNum(v.priceOut),
    priceCached: toNum(v.priceCached), maxConcurrency: Number(v.maxConcurrency), supportsJson: !embedding && v.supportsJson, dimensions: embedding ? toNum(v.dimensions) : null,
    extraParams: parseExtra(v.extraParams) ?? null, active: v.active, sortOrder: Number(v.sortOrder), notes: v.notes || null,
  };
}
const defaults = (m: AiModel | null): Values => ({
  provider: m?.provider ?? 'DEEPINFRA', kind: m?.kind ?? 'CHAT', modelId: m?.modelId ?? '', label: m?.label ?? '',
  priceIn: m?.priceIn?.toString() ?? '', priceOut: m?.priceOut?.toString() ?? '', priceCached: m?.priceCached?.toString() ?? '',
  maxConcurrency: String(m?.maxConcurrency ?? 100), supportsJson: m?.supportsJson ?? false, dimensions: m?.dimensions?.toString() ?? '',
  extraParams: m?.extraParams ? JSON.stringify(m.extraParams) : '', active: m?.active ?? false, sortOrder: String(m?.sortOrder ?? 100), notes: m?.notes ?? '',
});

export function AiModelDialog({ open, model, onClose }: { open: boolean; model: AiModel | null; onClose: () => void }) {
  const t = useTranslations('platformAi');
  const tc = useTranslations('common');
  const ta = useTranslations('auth');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'), defaultValues: defaults(model),
    mutate: (v) => (model ? api.put<AiModel>(`platform/ai/models/${model.id}`, toBody(v)) : api.post<AiModel>('platform/ai/models', toBody(v))),
    onSuccess: () => { toast({ title: t('modelSaved'), tone: 'success' }); onClose(); router.refresh(); },
  });
  const { register, formState: { errors }, watch, setValue, reset } = form;
  useEffect(() => { if (open) reset(defaults(model)); }, [open, model, reset]);
  const kind = watch('kind');
  const provider = watch('provider');

  // Un modelo asignado no cambia de tipo y, si es de Embeddings, tampoco de proveedor, id ni dimensiones (409 del backend).
  const assigned = model?.assigned === true;
  const lockEmbedding = assigned && model?.kind === 'EMBEDDING';
  const inUse = assigned ? t('inUse') : undefined;
  const msg = (m?: string) => (m === 'required' ? ta('fieldRequired') : m === 'numberInvalid' ? t('numberInvalid') : m === 'extraParamsInvalid' ? t('extraParamsInvalid') : m);

  return (
    <Dialog open={open} onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t(model ? 'editModel' : 'newModel')} size="lg">
        <form onSubmit={onSubmit} noValidate className="grid gap-6 sm:grid-cols-2">
          {formError ? <div className="sm:col-span-2"><Alert tone="danger">{formError}</Alert></div> : null}
          <Field htmlFor="provider" label={t('provider')} help={lockEmbedding ? inUse : undefined}>
            <Select id="provider" value={provider} disabled={lockEmbedding}
              onValueChange={(v) => { setValue('provider', v as AiProvider, { shouldDirty: true }); if (v === 'ANTHROPIC') setValue('kind', 'CHAT', { shouldDirty: true }); }}
              options={[{ value: 'DEEPINFRA', label: t('deepinfra') }, { value: 'BEDROCK', label: t('bedrock') }, { value: 'ANTHROPIC', label: t('anthropic') }]} />
          </Field>
          <Field htmlFor="kind" label={t('kind')} help={provider === 'ANTHROPIC' ? t('anthropicNoEmbeddings') : inUse}>
            <Select id="kind" value={kind} disabled={assigned} onValueChange={(v) => setValue('kind', v as AiModelKind, { shouldDirty: true })}
              options={[{ value: 'CHAT', label: t('kindChat') }, { value: 'EMBEDDING', label: t('kindEmbedding'), disabled: provider === 'ANTHROPIC' }]} />
          </Field>
          <Field htmlFor="modelId" label={t('modelId')} help={lockEmbedding ? inUse : t('modelIdHelp')} error={msg(errors.modelId?.message)} required requiredLabel={tc('required')} className="sm:col-span-2">
            <Input id="modelId" autoComplete="off" disabled={lockEmbedding} {...register('modelId')} />
          </Field>
          <Field htmlFor="label" label={t('label')} error={msg(errors.label?.message)} required requiredLabel={tc('required')}><Input id="label" autoComplete="off" {...register('label')} /></Field>
          <Field htmlFor="maxConcurrency" label={t('maxConcurrency')} help={t('maxConcurrencyHelp')} error={msg(errors.maxConcurrency?.message)} required requiredLabel={tc('required')}>
            <Input id="maxConcurrency" inputMode="numeric" {...register('maxConcurrency')} />
          </Field>
          <Field htmlFor="priceIn" label={t('priceIn')} error={msg(errors.priceIn?.message)}><Input id="priceIn" inputMode="decimal" {...register('priceIn')} /></Field>
          <Field htmlFor="priceOut" label={t('priceOut')} error={msg(errors.priceOut?.message)}><Input id="priceOut" inputMode="decimal" {...register('priceOut')} /></Field>
          <Field htmlFor="priceCached" label={t('priceCached')} error={msg(errors.priceCached?.message)}><Input id="priceCached" inputMode="decimal" {...register('priceCached')} /></Field>
          {kind === 'EMBEDDING'
            ? <Field htmlFor="dimensions" label={t('dimensions')} help={lockEmbedding ? inUse : undefined} error={msg(errors.dimensions?.message)}><Input id="dimensions" inputMode="numeric" disabled={lockEmbedding} {...register('dimensions')} /></Field>
            : <div className="self-end"><Checkbox id="supportsJson" label={t('supportsJson')} checked={watch('supportsJson')} onCheckedChange={(c) => setValue('supportsJson', c, { shouldDirty: true })} /></div>}
          <Field htmlFor="extraParams" label={t('extraParams')} help={t('extraParamsHelp')} error={msg(errors.extraParams?.message)} className="sm:col-span-2"><Textarea id="extraParams" rows={2} spellCheck={false} {...register('extraParams')} /></Field>
          <Field htmlFor="sortOrder" label={t('sortOrder')} error={msg(errors.sortOrder?.message)}><Input id="sortOrder" inputMode="numeric" {...register('sortOrder')} /></Field>
          <div className="self-end"><Checkbox id="active" label={t('active')} checked={watch('active')} onCheckedChange={(c) => setValue('active', c, { shouldDirty: true })} /></div>
          <Field htmlFor="notes" label={t('notes')} error={msg(errors.notes?.message)} className="sm:col-span-2"><Textarea id="notes" rows={2} {...register('notes')} /></Field>
          <DialogFooter className="sm:col-span-2">
            <Button variant="secondary" onClick={onClose}>{t('cancel')}</Button>
            <Button type="submit" loading={pending}>{t(model ? 'save' : 'create')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
