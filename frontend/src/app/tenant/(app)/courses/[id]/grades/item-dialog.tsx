'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, RadioGroup, Skeleton, Textarea, useToast } from '@/components/ui';
import { structureApi } from '@/lib/gradebook/api';
import { problemsByField } from '@/lib/gradebook/errors';
import { formatDecimal, parseDecimal } from '@/lib/gradebook/format';
import { useGradebookStructure, useStructureWrite } from '@/lib/gradebook/hooks';
import { findCategory, findItem, itemParent } from '@/lib/gradebook/tree';
import type { StructureCategory, StructureItem } from '@/lib/gradebook/types';
import { MAX_NAME } from './category-dialog';
import { useProblemText } from './weights-editor';

const MAX_POINTS = 1000;
const MAX_LABEL = 40;
const LABELS = { min: 2, max: 10 };
const FIELDS = ['name', 'maxPoints', 'labels', 'source'] as const;
type FieldName = (typeof FIELDS)[number];
type Source = 'MANUAL' | 'QUALITATIVE';

/** Las etiquetas escritas una por línea, sin vacías; `null` si no cumplen la regla (2–10, ≤ 40 caracteres, sin repetir). */
function parseLabels(text: string): string[] | null {
  const labels = text.split('\n').map((l) => l.trim()).filter((l) => l.length > 0);
  if (labels.length < LABELS.min || labels.length > LABELS.max) return null;
  if (labels.some((l) => [...l].length > MAX_LABEL)) return null;
  if (new Set(labels.map((l) => l.toLocaleLowerCase())).size !== labels.length) return null;
  return labels;
}

/**
 * Crear (`create`: la categoría) o editar (`edit`: la fila del ítem) un ítem manual (puntos sobre un máximo) o cualitativo (una etiqueta
 * de una lista; no entra en totales). Nace oculto y, bajo «Porcentajes», con 0 % («sin porcentaje»). Las tareas no se editan aquí.
 */
export function ItemDialog({ courseId, mode, open, onOpenChange, onDone }: {
  courseId: string; mode: { create: string } | { edit: string }; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void;
}) {
  const t = useTranslations('gradebook.structure');
  const tc = useTranslations('common');
  const structure = useGradebookStructure(courseId);
  const root = structure.data?.root;
  const parent = !root ? null : 'create' in mode ? findCategory(root, mode.create)?.node ?? null : itemParent(root, mode.edit);
  const item = root && 'edit' in mode ? findItem(root, mode.edit) : null;
  const ready = !!parent && ('create' in mode || !!item);
  const title = !ready ? tc('loading') : item ? t('editNamed', { name: item.name }) : t('newItem', { name: parent!.name });
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={title} closeLabel={tc('close')}>
        {ready ? <ItemForm courseId={courseId} parent={parent!} item={item} onClose={() => onOpenChange(false)} onDone={onDone} /> : <Skeleton className="h-40" aria-hidden />}
      </DialogContent>
    </Dialog>
  );
}

function ItemForm({ courseId, parent, item, onClose, onDone }: { courseId: string; parent: StructureCategory; item: StructureItem | null; onClose: () => void; onDone: () => void }) {
  const t = useTranslations('gradebook.structure');
  const tc = useTranslations('common');
  const locale = useLocale();
  const { toast } = useToast();
  const write = useStructureWrite(courseId);
  const problemText = useProblemText();
  const uid = useId();
  const [source, setSource] = useState<Source>(item?.source === 'QUALITATIVE' ? 'QUALITATIVE' : 'MANUAL');
  const [name, setName] = useState(item?.name ?? '');
  const [max, setMax] = useState(item?.maxPoints != null ? formatDecimal(item.maxPoints, locale) : '');
  const [labels, setLabels] = useState((item?.labels ?? []).join('\n'));
  const [errors, setErrors] = useState<Partial<Record<FieldName, string>>>({});
  const [error, setError] = useState<string | null>(null);
  const clear = (f: FieldName) => setErrors((old) => ({ ...old, [f]: undefined }));
  const maxRule = t('maxPointsRule', { min: formatDecimal(0.01, locale), max: MAX_POINTS });
  const labelsRule = t('labelsRule', { min: LABELS.min, max: LABELS.max, length: MAX_LABEL });

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    const text = name.trim();
    const local: Partial<Record<FieldName, string>> = {};
    if (text.length === 0 || [...text].length > MAX_NAME) local.name = t('nameRule', { max: MAX_NAME });
    const points = parseDecimal(max, { min: 0, max: MAX_POINTS, minExclusive: true });
    const list = parseLabels(labels);
    if (source === 'MANUAL' && points.kind !== 'value') local.maxPoints = maxRule;
    if (source === 'QUALITATIVE' && !list) local.labels = labelsRule;
    setErrors(local);
    if (Object.keys(local).length > 0) return;
    const value = source === 'MANUAL' ? { maxPoints: (points as { cents: number }).cents / 100 } : { labels: list! };
    try {
      await write.mutateAsync(() => (item
        ? structureApi.updateItem(courseId, item.id!, { name: text, ...value })
        : structureApi.createItem(courseId, { categoryId: parent.id, source, name: text, ...value })));
      toast({ title: t('saved'), tone: 'success' });
      onDone();
      onClose();
    } catch (err) {
      const byField = problemsByField(err);
      const mine: Partial<Record<FieldName, string>> = {};
      for (const f of FIELDS) {
        const p = byField[f];
        if (!p) continue;
        mine[f] = f === 'name' && p.reason === 'invalid' ? t('nameRule', { max: MAX_NAME })
          : f === 'maxPoints' && (p.reason === 'invalid' || p.reason === 'required') ? maxRule
            : f === 'labels' && p.reason === 'invalid' ? labelsRule : problemText.ofField(p);
      }
      if (Object.keys(mine).length > 0 && !mine.source) setErrors(mine);
      else setError(problemText.ofError(err));
    }
  };

  const id = (f: string) => `${uid}-${f}`;
  const notes = [
    !item && parent.method === 'PERCENT' && source === 'MANUAL' ? t('entersUnweighted') : null,
    !item && source === 'QUALITATIVE' ? t('qualitativeNote') : null,
    !item ? t('bornHidden') : null,
  ].filter(Boolean);
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {error ? <Alert tone="danger">{error}</Alert> : null}
      {notes.length > 0 ? <div className="grid gap-2 text-sm text-fg-muted">{notes.map((n) => <p key={n}>{n}</p>)}</div> : null}
      {!item ? (
        <div className="grid gap-4">
          <span id={id('source')} className="text-sm font-medium text-fg-default">{t('itemType')}</span>
          <RadioGroup aria-labelledby={id('source')} value={source} orientation="horizontal" onValueChange={(v) => { setSource(v as Source); setErrors({}); }}
            options={[
              { value: 'MANUAL', label: t('source.MANUAL'), description: t('manualOptionHelp') },
              { value: 'QUALITATIVE', label: t('source.QUALITATIVE'), description: t('qualitativeOptionHelp') },
            ]} />
        </div>
      ) : null}
      <Field htmlFor={id('name')} label={t('name')} error={errors.name}>
        <Input id={id('name')} value={name} maxLength={MAX_NAME} autoComplete="off" invalid={!!errors.name} onChange={(e) => { setName(e.target.value); clear('name'); }} />
      </Field>
      {source === 'MANUAL' ? (
        <Field htmlFor={id('max')} label={t('maxPoints')} help={t('maxPointsHelp')} error={errors.maxPoints}>
          <Input id={id('max')} inputMode="decimal" autoComplete="off" value={max} invalid={!!errors.maxPoints} onChange={(e) => { setMax(e.target.value); clear('maxPoints'); }} />
        </Field>
      ) : (
        <Field htmlFor={id('labels')} label={t('labels')} help={t('labelsHelp')} error={errors.labels}>
          <Textarea id={id('labels')} rows={5} value={labels} invalid={!!errors.labels} onChange={(e) => { setLabels(e.target.value); clear('labels'); }} />
        </Field>
      )}
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={write.isPending}>{item ? t('save') : t('create')}</Button>
      </DialogFooter>
    </form>
  );
}
