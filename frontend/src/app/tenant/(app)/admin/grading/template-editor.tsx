'use client';
import { Trash2 } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Alert, Button, Field, IconButton, Input, Switch, useToast } from '@/components/ui';
import { inputClassName } from '@/components/ui/input';
import { errorKey, fieldProblems, structureErrorKey, type FieldProblem } from '@/lib/gradebook/errors';
import { formatDecimal, formatPercent, parseDecimal } from '@/lib/gradebook/format';
import { useSaveGradingTemplate } from '@/lib/gradebook/hooks';
import type { GradingTemplate, Method, TemplateNode } from '@/lib/gradebook/types';
import { cn } from '@/lib/utils/cn';

const HUNDRED = 10_000;          // 100,00 % en centésimas
const MAX_NAME = 100;
/** Hermanos por nivel, como `TemplateValidator.MAX_CHILDREN`. */
export const MAX_SIBLINGS = 20;
const WEIGHT = { min: 0, max: 100 };

/**
 * Un nodo en edición: lo escrito en cada campo. `id`: el de la plantilla guardada (estable: el cierre por periodo empareja los bloques por
 * él) o nulo en uno nuevo; `key`: estable mientras se edita. Fechas `YYYY-MM-DD` o vacías.
 */
export interface NodeDraft {
  key: number; id: string | null; kind: 'BLOCK' | 'CATEGORY'; name: string; method: Method; weight: string; startsOn: string; endsOn: string; children: NodeDraft[];
}

/** Un problema de un campo con la ruta del servidor (`nodes[0].children[1].weight`); `sum` en los repartos que no suman 100. */
type Problems = Record<string, Pick<FieldProblem, 'reason' | 'sum'>>;

const centsOf = (n: NodeDraft) => { const p = parseDecimal(n.weight, WEIGHT); return p.kind === 'value' ? p.cents : null; };
const levelSum = (nodes: NodeDraft[]) => nodes.reduce((s, n) => s + (centsOf(n) ?? 0), 0);

/** Claves de edición de los nodos: solo distinguen hermanos mientras se edita (no se guardan). */
let lastKey = 0;
const nextKey = () => ++lastKey;

/**
 * Reglas de la plantilla, como `TemplateValidator` y con sus mismas rutas: nombre de 1 a 100, porcentaje de 0 a 100 con 2 decimales, fin no
 * anterior al inicio, una suma de puntos sin categorías, unos porcentajes con al menos una (si no, sus tareas quedarían al 0 % sin aviso),
 * los porcentajes de cada nivel suman exactamente 100,00, como mucho {@link MAX_SIBLINGS} por nivel (`too_many`, en la ruta del nivel) y
 * los bloques hermanos con las dos fechas no se cruzan (el error va al inicio del segundo).
 */
export function validateTemplate(nodes: NodeDraft[]): Problems {
  const out: Problems = {};
  const level = (list: NodeDraft[], path: string, depth: number) => {
    if (list.length > MAX_SIBLINGS) out[path] = { reason: 'too_many' };
    list.forEach((n, i) => {
      const at = `${path}[${i}]`;
      const name = n.name.trim();
      if (name.length === 0 || [...name].length > MAX_NAME) out[`${at}.name`] = { reason: 'invalid' };
      const w = parseDecimal(n.weight, WEIGHT);
      if (w.kind === 'empty') out[`${at}.weight`] = { reason: 'required' };
      else if (w.kind === 'error') out[`${at}.weight`] = { reason: w.reason };
      if (n.kind === 'BLOCK' && n.startsOn && n.endsOn && n.endsOn < n.startsOn) out[`${at}.endsOn`] = { reason: 'before_start' };
      if (n.children.length > 0) {
        if (depth >= 2) out[`${at}.children`] = { reason: 'too_deep' };
        else if (n.method === 'SUM') out[`${at}.children`] = { reason: 'sum_has_categories' };
        else level(n.children, `${at}.children`, depth + 1);
      } else if (n.method === 'PERCENT') {
        out[`${at}.children`] = { reason: 'percent_without_children' };
      }
    });
    if (list.length > 0 && list.every((n) => centsOf(n) !== null) && levelSum(list) !== HUNDRED && !(path in out)) {
      out[path] = { reason: 'weights_must_sum_100', sum: levelSum(list) / 100 };
    }
  };
  level(nodes, 'nodes', 1);
  const dated = nodes.map((n, i) => ({ n, i })).filter(({ n }) => n.kind === 'BLOCK' && n.startsOn && n.endsOn);
  for (let a = 0; a < dated.length; a++) {
    for (let b = a + 1; b < dated.length; b++) {
      const x = dated[a]!.n;
      const y = dated[b]!.n;
      if (x.startsOn <= y.endsOn && y.startsOn <= x.endsOn) out[`nodes[${dated[b]!.i}].startsOn`] = { reason: 'overlaps_block' };
    }
  }
  return out;
}

function toPayload(n: NodeDraft): TemplateNode {
  const block = n.kind === 'BLOCK';
  return {
    id: n.id, kind: n.kind, name: n.name.trim(), method: n.method, weight: (centsOf(n) ?? 0) / 100,
    startsOn: block && n.startsOn ? n.startsOn : null, endsOn: block && n.endsOn ? n.endsOn : null, children: n.children.map(toPayload),
  };
}

/**
 * «Plantilla de estructura» de la institución: los hijos de la raíz (bloques con fechas o categorías, con su porcentaje y método) y, en los
 * que reparten porcentajes, sus categorías; si los docentes pueden cambiarla (editable) o solo añadir ítems (fija). Cada nivel muestra su
 * suma en vivo, que debe ser exactamente 100,00. El identificador de cada nodo se ve siempre y se conserva al guardar: el cierre de un
 * bloque en todos los cursos de un periodo lo usa. El servidor sigue decidiendo: su 422 va al campo de su ruta.
 */
export function TemplateEditor({ initial }: { initial: GradingTemplate }) {
  const t = useTranslations('gradebook.template');
  const tg = useTranslations('gradebook');
  const locale = useLocale();
  const { toast } = useToast();
  const uid = useId();
  const save = useSaveGradingTemplate();
  const draft = (n: TemplateNode): NodeDraft => ({
    key: nextKey(), id: n.id, kind: n.kind, name: n.name, method: n.method, weight: formatDecimal(n.weight, locale),
    startsOn: n.startsOn ?? '', endsOn: n.endsOn ?? '', children: n.children.map(draft),
  });
  const [editable, setEditable] = useState(initial.editable);
  const [nodes, setNodes] = useState<NodeDraft[]>(() => initial.nodes.map(draft));
  const [attempted, setAttempted] = useState(false);
  const [server, setServer] = useState<Problems>({});
  const [error, setError] = useState<string | null>(null);

  const local = validateTemplate(nodes);
  const problems: Problems = { ...(attempted ? local : {}), ...server };

  const edited = () => { setServer({}); setError(null); };
  /** Cambia el nodo `key` (en cualquier nivel). */
  const update = (key: number, change: (n: NodeDraft) => NodeDraft | null) => {
    edited();
    const walk = (list: NodeDraft[]): NodeDraft[] => list.flatMap((n) => {
      if (n.key === key) { const next = change(n); return next ? [next] : []; }
      return [{ ...n, children: walk(n.children) }];
    });
    setNodes(walk);
  };
  const blank = (kind: 'BLOCK' | 'CATEGORY'): NodeDraft => ({ key: nextKey(), id: null, kind, name: '', method: 'SUM', weight: '0', startsOn: '', endsOn: '', children: [] });

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setAttempted(true);
    setServer({});
    setError(null);
    if (Object.keys(local).length > 0) { setError(t('fixErrors')); return; }
    try {
      const saved = await save.mutateAsync({ editable, nodes: nodes.map(toPayload) });
      setNodes(saved.nodes.map(draft));       // con los identificadores que dio el servidor a los nodos nuevos
      setEditable(saved.editable);
      setAttempted(false);
      toast({ title: t('saved'), tone: 'success' });
    } catch (err) {
      const found: Problems = {};
      for (const p of fieldProblems(err)) found[String(p.field)] = { reason: p.reason, sum: p.sum };
      setServer(found);
      setError(Object.keys(found).length > 0 ? t('fixErrors') : tg(errorKey(err) as 'errors.generic'));
    }
  };

  /** El texto de un problema: el nombre y el porcentaje con su regla; el resto, con los textos de la estructura del curso. */
  const message = (path: string): string | null => {
    const p = problems[path];
    if (!p) return null;
    if (path.endsWith('.name')) return tg('structure.nameRule', { max: MAX_NAME });
    if (path.endsWith('.weight')) {
      if (p.reason === 'required') return tg('structure.weightRequired');
      const reason = ['not_a_number', 'too_many_decimals', 'out_of_range'].includes(p.reason) ? p.reason : 'out_of_range';
      return tg(`structure.decimalErrors.${reason}` as 'structure.decimalErrors.out_of_range', { max: formatDecimal(100, locale) });
    }
    return tg(structureErrorKey(p.reason) as 'errors.generic', { sum: formatPercent(p.sum ?? 0, locale) });
  };

  /** La suma en vivo de un nivel y lo que impide guardarlo (`path`: `nodes` o `nodes[i].children`). */
  const sumLine = (list: NodeDraft[], path: string) => {
    if (list.length === 0) return null;
    const sum = levelSum(list);
    const text = formatPercent(sum / 100, locale);
    const other = problems[path] && problems[path].reason !== 'weights_must_sum_100' ? message(path) : null;
    return (
      <>
        <p role="status" className={sum === HUNDRED ? 'text-sm text-fg-muted' : 'text-sm font-medium text-status-danger-fg'}>
          {sum === HUNDRED ? tg('structure.sumOk', { sum: text }) : tg('structure.sumBad', { sum: text })}
        </p>
        {other ? <p className="text-sm font-medium text-status-danger-fg">{other}</p> : null}
      </>
    );
  };

  /** Aviso bajo los botones de añadir de un nivel lleno (los botones quedan deshabilitados). */
  const full = (list: NodeDraft[]) => (list.length >= MAX_SIBLINGS ? <p className="text-sm text-fg-muted">{t('full', { max: MAX_SIBLINGS })}</p> : null);

  /** `position`: «2» en el primer nivel, «2.1» dentro: un nodo sin nombre se nombra por ella, así ningún nombre accesible se repite. */
  const renderNode = (n: NodeDraft, path: string, depth: 1 | 2, position: string) => {
    const f = (name: string) => `${uid}-${n.key}-${name}`;
    const label = n.name.trim() || t('untitledAt', { position });
    const err = (name: string) => message(`${path}.${name}`);
    const childPath = `${path}.children`;
    const childrenProblem = problems[childPath] && problems[childPath].reason !== 'weights_must_sum_100' ? message(childPath) : null;
    return (
      <li key={n.key}>
        <fieldset className={cn('grid gap-5 rounded-lg border border-border-subtle p-6', depth === 2 && 'bg-bg-sunken')}>
          <legend className="px-2 text-sm font-semibold text-fg-primary">{`${t(`kinds.${n.kind}`)}: ${label}`}</legend>
          <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
            {depth === 1 ? (
              <Field htmlFor={f('kind')} label={t('kind')} error={err('kind')}>
                <select id={f('kind')} value={n.kind} className={cn(inputClassName, 'pr-5')} onChange={(e) => update(n.key, (x) => ({ ...x, kind: e.target.value as NodeDraft['kind'] }))}>
                  <option value="BLOCK">{t('kinds.BLOCK')}</option>
                  <option value="CATEGORY">{t('kinds.CATEGORY')}</option>
                </select>
              </Field>
            ) : null}
            <Field htmlFor={f('name')} label={t('name')} error={err('name')}>
              <Input id={f('name')} autoComplete="off" maxLength={MAX_NAME} value={n.name} invalid={!!err('name')} onChange={(e) => update(n.key, (x) => ({ ...x, name: e.target.value }))} />
            </Field>
            <Field htmlFor={f('method')} label={t('method')} error={err('method')}>
              <select id={f('method')} value={n.method} className={cn(inputClassName, 'pr-5')} onChange={(e) => update(n.key, (x) => ({ ...x, method: e.target.value as Method }))}>
                <option value="SUM">{t('methods.SUM')}</option>
                <option value="PERCENT">{t('methods.PERCENT')}</option>
              </select>
            </Field>
            <Field htmlFor={f('weight')} label={t('weight')} error={err('weight')}>
              <Input id={f('weight')} inputMode="decimal" autoComplete="off" value={n.weight} invalid={!!err('weight')}
                trailing={<span aria-hidden className="text-sm text-fg-muted">%</span>} onChange={(e) => update(n.key, (x) => ({ ...x, weight: e.target.value }))} />
            </Field>
            {n.kind === 'BLOCK' ? (
              <>
                <Field htmlFor={f('startsOn')} label={t('startsOn')} error={err('startsOn')}>
                  <Input id={f('startsOn')} type="date" value={n.startsOn} invalid={!!err('startsOn')} onChange={(e) => update(n.key, (x) => ({ ...x, startsOn: e.target.value }))} />
                </Field>
                <Field htmlFor={f('endsOn')} label={t('endsOn')} error={err('endsOn')}>
                  <Input id={f('endsOn')} type="date" value={n.endsOn} invalid={!!err('endsOn')} onChange={(e) => update(n.key, (x) => ({ ...x, endsOn: e.target.value }))} />
                </Field>
              </>
            ) : null}
          </div>
          <div className="flex flex-wrap items-center justify-between gap-4">
            <p className="font-mono text-xs text-fg-muted">{n.id ? t('id', { id: n.id }) : t('newId')}</p>
            <IconButton label={t('remove', { name: label })} variant="ghost" onClick={() => update(n.key, () => null)}><Trash2 aria-hidden /></IconButton>
          </div>
          {n.children.length > 0 ? (
            <div className="grid gap-4">
              <ol aria-label={t('childrenOf', { name: label })} className="grid gap-4">{n.children.map((c, j) => renderNode(c, `${childPath}[${j}]`, 2, `${position}.${j + 1}`))}</ol>
              {sumLine(n.children, childPath)}
            </div>
          ) : null}
          {childrenProblem && n.children.length === 0 ? <p className="text-sm font-medium text-status-danger-fg">{childrenProblem}</p> : null}
          {depth === 1 && n.method === 'PERCENT' ? (
            // El nombre del bloque solo va en el nombre accesible: en el texto visible, uno largo no cabría en 320 px (el botón no parte líneas).
            <div className="grid gap-2">
              <div><Button size="sm" variant="secondary" aria-label={t('addChild', { name: label })} disabled={n.children.length >= MAX_SIBLINGS}
                onClick={() => update(n.key, (x) => ({ ...x, children: [...x.children, blank('CATEGORY')] }))}>{t('addCategory')}</Button></div>
              {full(n.children)}
            </div>
          ) : null}
        </fieldset>
      </li>
    );
  };

  const id = (s: string) => `${uid}-${s}`;
  return (
    <section aria-labelledby={id('title')} className="grid gap-6 rounded-lg border border-border-subtle bg-bg-surface p-7">
      <div className="grid gap-2">
        <h2 id={id('title')} className="text-lg font-semibold text-fg-primary">{t('title')}</h2>
        <p className="text-sm text-fg-muted">{t('intro')}</p>
      </div>
      <form onSubmit={submit} noValidate className="grid gap-7">
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <div className="grid gap-2">
          <Switch id={id('editable')} checked={editable} onCheckedChange={(v) => { edited(); setEditable(v); }} label={t('editable')} aria-describedby={id('editable-help')} />
          <p id={id('editable-help')} className="text-sm text-fg-muted">{t('editableHelp')}</p>
        </div>
        {nodes.length === 0 ? <p className="text-sm text-fg-muted">{t('empty')}</p> : (
          <div className="grid gap-4">
            <ol aria-label={t('nodes')} className="grid gap-5">{nodes.map((n, i) => renderNode(n, `nodes[${i}]`, 1, String(i + 1)))}</ol>
            {sumLine(nodes, 'nodes')}
          </div>
        )}
        <div className="grid gap-2">
          <div className="flex flex-wrap gap-4">
            <Button variant="secondary" disabled={nodes.length >= MAX_SIBLINGS} onClick={() => { edited(); setNodes((old) => [...old, blank('BLOCK')]); }}>{t('addBlock')}</Button>
            <Button variant="secondary" disabled={nodes.length >= MAX_SIBLINGS} onClick={() => { edited(); setNodes((old) => [...old, blank('CATEGORY')]); }}>{t('addCategory')}</Button>
          </div>
          {full(nodes)}
        </div>
        <div><Button type="submit" loading={save.isPending}>{t('save')}</Button></div>
      </form>
    </section>
  );
}
