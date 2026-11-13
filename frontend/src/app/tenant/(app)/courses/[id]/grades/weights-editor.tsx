'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, Skeleton, useToast } from '@/components/ui';
import { structureApi } from '@/lib/gradebook/api';
import { errorKey, fieldProblems, isConflict, STALE, structureErrorKey, type FieldProblem } from '@/lib/gradebook/errors';
import { formatDecimal, formatPercent, parseDecimal, type ParsedDecimal } from '@/lib/gradebook/format';
import { useGradebookStructure, useStructureWrite } from '@/lib/gradebook/hooks';
import { childKey, childName, childWeight, findCategory, omittableTask, percentChildren, weightsPayload, type WeightedChild } from '@/lib/gradebook/tree';
import type { WeightInput } from '@/lib/gradebook/types';

const HUNDRED = 10_000;           // 100,00 % en centésimas
const RANGE = { min: 0, max: 100 };

/**
 * Textos de los errores de una escritura de la estructura: `ofField`, el de un 422 por campo (con su suma, si la trae); `ofError`, el del
 * primer 422 o, si no lo hay, el del código del dominio.
 */
export function useProblemText() {
  const t = useTranslations('gradebook');
  const locale = useLocale();
  const ofField = (p: FieldProblem) => t(structureErrorKey(p.reason) as 'errors.generic', { sum: formatPercent(p.sum ?? 0, locale) });
  const ofError = (e: unknown): string => {
    const p = fieldProblems(e)[0];
    return p ? ofField(p) : t(errorKey(e) as 'errors.generic');
  };
  return { ofField, ofError };
}

/** Un reparto en edición: lo escrito en cada campo (o, si no se tocó, el porcentaje actual), su valor en centésimas y la suma en vivo. */
export interface WeightDraft {
  text: (key: string) => string; set: (key: string, value: string) => void; parsed: (key: string) => ParsedDecimal;
  cents: Record<string, number>; sum: number; valid: boolean; payload: () => WeightInput[];
}

/**
 * Lo escrito se guarda aparte del árbol: si la estructura se vuelve a leer (otra persona la cambió) lo tecleado no se pierde y los hijos
 * nuevos aparecen con su porcentaje actual. Solo se puede guardar con todos los campos válidos y una suma de exactamente 100,00.
 */
export function useWeightDraft(children: WeightedChild[]): WeightDraft {
  const locale = useLocale();
  const [typed, setTyped] = useState<Record<string, string>>({});
  const text = (key: string) => typed[key] ?? formatDecimal(childWeight(children.find((c) => childKey(c) === key)!), locale);
  const parsed = (key: string) => parseDecimal(text(key), RANGE);
  const cents: Record<string, number> = {};
  let sum = 0;
  let allValid = true;
  for (const c of children) {
    const p = parsed(childKey(c));
    if (p.kind === 'value') { cents[childKey(c)] = p.cents; sum += p.cents; } else allValid = false;
  }
  return {
    text, parsed, cents, sum, valid: allValid && sum === HUNDRED,
    set: (key, value) => setTyped((old) => ({ ...old, [key]: value })),
    payload: () => weightsPayload(children, cents),
  };
}

/**
 * Un campo por hijo (porcentaje con el separador decimal del idioma) y la suma en vivo («Los porcentajes suman 90 %»), anunciada con
 * educación. Las tareas al 0 % se marcan «sin porcentaje»; las categorías de una plantilla fija no se pueden cambiar.
 */
export function WeightsFields({ items, draft, idPrefix }: { items: WeightedChild[]; draft: WeightDraft; idPrefix: string }) {
  const t = useTranslations('gradebook.structure');
  const locale = useLocale();
  const sumText = formatPercent(draft.sum / 100, locale);
  return (
    <div className="grid gap-6">
      <ul className="grid gap-5 sm:grid-cols-2">
        {items.map((c) => {
          const key = childKey(c);
          const id = `${idPrefix}-${key}`;
          const p = draft.parsed(key);
          const task = c.kind === 'item' && c.node.source === 'ACTIVITY';
          const locked = c.kind === 'category' && c.node.locked;
          // «sin porcentaje» solo para la tarea que puede quedarse fuera del reparto; una con fila y porcentaje que pasa a 0 se manda con 0
          const help = locked ? t('lockedWeight') : task ? (draft.cents[key] === 0 && omittableTask(c) ? t('taskUnweighted') : t('task')) : undefined;
          const error = p.kind === 'error' ? t(`decimalErrors.${p.reason}`, { max: formatDecimal(100, locale) }) : p.kind === 'empty' ? t('weightRequired') : null;
          return (
            <li key={key}>
              <Field htmlFor={id} label={childName(c)} help={help} error={error}>
                <Input id={id} inputMode="decimal" autoComplete="off" value={draft.text(key)} disabled={locked} invalid={!!error}
                  trailing={<span aria-hidden className="text-sm text-fg-muted">%</span>} onChange={(e) => draft.set(key, e.target.value)} />
              </Field>
            </li>
          );
        })}
      </ul>
      <p role="status" className={draft.valid ? 'text-sm text-fg-muted' : 'text-sm font-medium text-status-danger-fg'}>
        {draft.sum === HUNDRED ? t('sumOk', { sum: sumText }) : t('sumBad', { sum: sumText })}
      </p>
    </div>
  );
}

/** «Porcentajes» de un padre PERCENT: reparte el 100 % entre sus categorías e ítems con nota (los cualitativos no cuentan). */
export function WeightsEditor({ courseId, parentId, open, onOpenChange, onDone }: {
  courseId: string; parentId: string; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void;
}) {
  const t = useTranslations('gradebook.structure');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const structure = useGradebookStructure(courseId);
  const parent = structure.data ? findCategory(structure.data.root, parentId)?.node ?? null : null;
  const items = parent ? percentChildren(parent) : [];
  const draft = useWeightDraft(items);
  const write = useStructureWrite(courseId);
  const problemText = useProblemText();
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!parent || !draft.valid) return;
    setError(null);
    try {
      await write.mutateAsync(() => structureApi.weights(courseId, parent.id, draft.payload()));
      toast({ title: t('saved'), tone: 'success' });
      onDone();
      onOpenChange(false);
    } catch (err) {
      setError(problemText.ofError(err));
      if (isConflict(err) || fieldProblems(err).some((p) => STALE.has(p.reason))) void structure.refetch();
    }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={parent ? t('weightsTitle', { name: parent.name }) : tc('loading')} description={t('weightsBody')} closeLabel={tc('close')} size="lg">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {!parent ? <Skeleton className="h-24" aria-hidden /> : <WeightsFields items={items} draft={draft} idPrefix="gb-weight" />}
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={write.isPending} disabled={!draft.valid || !parent}>{t('saveWeights')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
