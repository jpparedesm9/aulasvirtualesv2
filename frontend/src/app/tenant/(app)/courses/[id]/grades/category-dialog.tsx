'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, RadioGroup, Skeleton, useToast } from '@/components/ui';
import { inputClassName } from '@/components/ui/input';
import { structureApi } from '@/lib/gradebook/api';
import { fieldProblems, isConflict, problemsByField, STALE } from '@/lib/gradebook/errors';
import { useGradebookStructure, useStructureWrite } from '@/lib/gradebook/hooks';
import { findCategory, percentChildren } from '@/lib/gradebook/tree';
import type { Method, StructureCategory } from '@/lib/gradebook/types';
import { cn } from '@/lib/utils/cn';
import { useProblemText, useWeightDraft, WeightsFields } from './weights-editor';

export const MAX_NAME = 120;
const FIELDS = ['name', 'kind', 'method', 'startsOn', 'endsOn', 'weights'] as const;
type FieldName = (typeof FIELDS)[number];

/**
 * Crear (`create`: el padre) o editar (`edit`: la categoría) un bloque o una categoría: nombre, método y, en los bloques, fechas. Bajo la
 * raíz se elige si es un bloque de evaluación (con fechas: las tareas caen solas en el bloque de su fecha de entrega) o una categoría.
 * Editar manda siempre la versión vigente (Ruling 14): si otra persona la cambió (409) se vuelve a leer y el siguiente intento va sobre la
 * nueva, sin perder lo escrito. Pasar a «Porcentajes» una categoría con ítems pide su reparto en la misma petición.
 */
export function CategoryDialog({ courseId, mode, open, onOpenChange, onDone }: {
  courseId: string; mode: { create: string } | { edit: string }; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void;
}) {
  const t = useTranslations('gradebook.structure');
  const tc = useTranslations('common');
  const structure = useGradebookStructure(courseId);
  const root = structure.data?.root;
  const placed = root ? findCategory(root, 'create' in mode ? mode.create : mode.edit) : null;
  const title = !placed ? tc('loading') : 'create' in mode ? t('newCategory', { name: placed.node.name }) : t('editNamed', { name: placed.node.name });
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={title} closeLabel={tc('close')} size="lg">
        {placed ? (
          <CategoryForm courseId={courseId} node={placed.node} creating={'create' in mode} onRefetch={() => void structure.refetch()} onClose={() => onOpenChange(false)} onDone={onDone} />
        ) : <Skeleton className="h-40" aria-hidden />}
      </DialogContent>
    </Dialog>
  );
}

function CategoryForm({ courseId, node, creating, onRefetch, onClose, onDone }: {
  courseId: string; node: StructureCategory; creating: boolean; onRefetch: () => void; onClose: () => void; onDone: () => void;
}) {
  const t = useTranslations('gradebook.structure');
  const tg = useTranslations('gradebook');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const write = useStructureWrite(courseId);
  const problemText = useProblemText();
  const uid = useId();
  const [name, setName] = useState(creating ? '' : node.name);
  const [kind, setKind] = useState<'BLOCK' | 'CATEGORY'>('CATEGORY');
  const [method, setMethod] = useState<Method>(creating ? 'SUM' : node.method);
  const [startsOn, setStartsOn] = useState(creating ? '' : node.startsOn ?? '');
  const [endsOn, setEndsOn] = useState(creating ? '' : node.endsOn ?? '');
  const [errors, setErrors] = useState<Partial<Record<FieldName, string>>>({});
  const [error, setError] = useState<string | null>(null);

  const isBlock = creating ? kind === 'BLOCK' : node.kind === 'BLOCK';
  const children = percentChildren(node);
  const draft = useWeightDraft(children);
  // Pasar a «Porcentajes» con hijos que no son tareas exige el reparto en la misma petición (las tareas se quedan al 0 %, Ruling 11).
  const needsWeights = !creating && node.method === 'SUM' && method === 'PERCENT'
    && (node.categories.length > 0 || node.items.some((i) => i.source === 'MANUAL'));
  const clear = (f: FieldName) => setErrors((old) => ({ ...old, [f]: undefined }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    const text = name.trim();
    const local: Partial<Record<FieldName, string>> = {};
    if (text.length === 0 || [...text].length > MAX_NAME) local.name = t('nameRule', { max: MAX_NAME });
    if (isBlock && startsOn && endsOn && endsOn < startsOn) local.endsOn = t('fieldErrors.before_start');
    setErrors(local);
    if (Object.keys(local).length > 0 || (needsWeights && !draft.valid)) return;
    const dates = isBlock ? { startsOn: startsOn || null, endsOn: endsOn || null } : { startsOn: null, endsOn: null };
    try {
      await write.mutateAsync(() => (creating
        ? structureApi.createCategory(courseId, { parentId: node.id, kind: node.kind === 'ROOT' ? kind : 'CATEGORY', name: text, method, ...dates })
        : structureApi.updateCategory(courseId, node.id, { name: text, method, ...dates, version: node.version, ...(needsWeights ? { weights: draft.payload() } : {}) })));
      toast({ title: t('saved'), tone: 'success' });
      onDone();
      onClose();
    } catch (err) {
      if (isConflict(err)) { setError(tg('blockConflict', { name: node.name })); onRefetch(); return; }
      const byField = problemsByField(err);
      // el árbol cambió por debajo (otro reparto, otro hijo): se vuelve a leer, como promete el mensaje
      if (fieldProblems(err).some((p) => STALE.has(p.reason))) onRefetch();
      const mine: Partial<Record<FieldName, string>> = {};
      for (const f of FIELDS) {
        const p = byField[f];
        if (p) mine[f] = f === 'name' && p.reason === 'invalid' ? t('nameRule', { max: MAX_NAME }) : problemText.ofField(p);
      }
      if (Object.keys(mine).length > 0) setErrors(mine);
      else setError(problemText.ofError(err));
    }
  };

  const id = (f: string) => `${uid}-${f}`;
  const methodHelp = [t(`methodHelp.${method}`), !creating && node.method === 'PERCENT' && method === 'SUM' ? t('toSumLosesWeights') : null].filter(Boolean).join(' ');
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {error ? <Alert tone="danger">{error}</Alert> : null}
      {creating && node.method === 'PERCENT' ? <p className="text-sm text-fg-muted">{t('entersUnweighted')}</p> : null}
      <Field htmlFor={id('name')} label={t('name')} error={errors.name}>
        <Input id={id('name')} value={name} maxLength={MAX_NAME} autoComplete="off" invalid={!!errors.name} onChange={(e) => { setName(e.target.value); clear('name'); }} />
      </Field>
      {creating && node.kind === 'ROOT' ? (
        <div className="grid gap-4">
          <span id={id('kind')} className="text-sm font-medium text-fg-default">{t('kindLabel')}</span>
          <RadioGroup aria-labelledby={id('kind')} value={kind} onValueChange={(v) => { setKind(v as 'BLOCK' | 'CATEGORY'); clear('kind'); }} orientation="horizontal"
            options={[
              { value: 'CATEGORY', label: t('kind.CATEGORY'), description: t('categoryOptionHelp') },
              { value: 'BLOCK', label: t('kind.BLOCK'), description: t('blockOptionHelp') },
            ]} />
          {errors.kind ? <p role="alert" className="text-xs text-status-danger-fg">{errors.kind}</p> : null}
        </div>
      ) : null}
      <Field htmlFor={id('method')} label={t('methodLabel')} help={methodHelp} error={errors.method}>
        <select id={id('method')} value={method} className={cn(inputClassName, 'pr-5')} onChange={(e) => { setMethod(e.target.value as Method); clear('method'); clear('weights'); }}>
          <option value="SUM">{t('method.SUM')}</option>
          <option value="PERCENT">{t('method.PERCENT')}</option>
        </select>
      </Field>
      {isBlock ? (
        <div className="grid gap-6 sm:grid-cols-2">
          <Field htmlFor={id('startsOn')} label={t('startsOn')} help={t('datesHelp')} error={errors.startsOn}>
            <Input id={id('startsOn')} type="date" value={startsOn} invalid={!!errors.startsOn} onChange={(e) => { setStartsOn(e.target.value); clear('startsOn'); }} />
          </Field>
          <Field htmlFor={id('endsOn')} label={t('endsOn')} error={errors.endsOn}>
            <Input id={id('endsOn')} type="date" value={endsOn} invalid={!!errors.endsOn} onChange={(e) => { setEndsOn(e.target.value); clear('endsOn'); }} />
          </Field>
        </div>
      ) : null}
      {needsWeights ? (
        <section className="grid gap-5" aria-labelledby={id('weights')}>
          <h3 id={id('weights')} className="text-sm font-semibold text-fg-primary">{t('switchWeights')}</h3>
          {errors.weights ? <p role="alert" className="text-sm text-status-danger-fg">{errors.weights}</p> : null}
          <WeightsFields items={children} draft={draft} idPrefix={id('w')} />
        </section>
      ) : null}
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={write.isPending} disabled={needsWeights && !draft.valid}>{creating ? t('create') : t('save')}</Button>
      </DialogFooter>
    </form>
  );
}
