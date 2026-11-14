'use client';
import { ArrowDown, ArrowUp, ChevronDown, Library, Plus, Search, Shuffle, Trash2 } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { lazy, Suspense, useEffect, useId, useMemo, useRef, useState, type FormEvent } from 'react';
import {
  Alert, Badge, Button, Checkbox, Dialog, DialogContent, DialogFooter, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, Field, FormMessage,
  IconButton, Input, LoadMore, Select, Skeleton, useToast,
} from '@/components/ui';
import { normalizePoints } from '@/lib/assignment/rules';
import { isApiError } from '@/lib/api/problem';
import { fieldProblems, quizErrorMessage } from '@/lib/quiz/errors';
import { useBankCategories, useQuestions, useSaveStructure, useStructure } from '@/lib/quiz/hooks';
import {
  draftFrom, fixedSlot, invalidSlots, isDescription, MAX_SLOT_POINTS, MAX_SLOTS, moveSlot, pagesOf, randomSlots, removeSlot, toSlotInputs, totalPoints, type DraftSlot,
} from '@/lib/quiz/structure';
import { QUESTION_TYPES, type BankCategory, type QuestionSummary, type QuestionType, type QuizDto } from '@/lib/quiz/types';
import { useDebounced } from '../use-debounced';

// El editor de preguntas del banco solo se descarga al elegir «Crear pregunta».
const QuestionEditorDialog = lazy(() => import('../questions/question-editor').then((m) => ({ default: m.QuestionEditorDialog })));

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const ALL = 'ALL';

/**
 * Pestaña «Preguntas» (spec §6, §10): casillas fijas del banco y al azar de una categoría, puntos, saltos de página y orden; la suma de
 * puntos y el aviso de categorías con pocas preguntas. Se edita una copia local y «Guardar preguntas» reemplaza la lista entera. Con el
 * primer intento real la estructura se bloquea: se explica y se enlaza a «Recalificar» (pestaña «Resultados»).
 */
export function QuizStructureEditor({ courseId, quiz, onGoToResults }: { courseId: string; quiz: QuizDto; onGoToResults: () => void }) {
  const t = useTranslations('quiz.structure');
  const te = useTranslations('quiz.errors');
  const tb = useTranslations('quiz.bank');
  const tc = useTranslations('common');
  const f = useFormatter();
  const { toast } = useToast();
  const uid = useId();
  const query = useStructure(courseId, quiz.itemId);
  const save = useSaveStructure(courseId, quiz.itemId);
  const locked = quiz.structureLocked || query.data?.structureLocked === true;
  const editable = quiz.canEdit && !quiz.readOnly && !locked;
  const [draft, setDraft] = useState<DraftSlot[] | null>(null);
  const [invalid, setInvalid] = useState<Set<string>>(new Set());
  /** Casillas cuya pregunta fija el servidor ya no acepta (422 `slots[i].questionId`): hay que quitarlas. */
  const [unavailable, setUnavailable] = useState<Set<string>>(new Set());
  const [formError, setFormError] = useState<string | null>(null);
  const [dialog, setDialog] = useState<'bank' | 'random' | null>(null);
  const [creating, setCreating] = useState<QuestionType | null>(null);
  const focusId = useRef<string | null>(null);
  const [focusTick, setFocusTick] = useState(0);
  const focusLater = (id: string) => { focusId.current = id; setFocusTick((n) => n + 1); };
  const server = useMemo(() => draftFrom(query.data?.slots ?? []), [query.data]);
  const slots = editable && draft ? draft : server;
  const pages = pagesOf(slots);
  const lastPage = pages[pages.length - 1] ?? 1;
  const present = new Set(slots.flatMap((s) => (s.questionId ? [s.questionId] : [])));

  // El primer campo de puntos marcado recibe el foco al terminar el envío.
  useEffect(() => {
    if (!focusId.current || save.isPending) return;
    document.getElementById(focusId.current)?.focus();
    focusId.current = null;
  }, [focusTick, save.isPending, uid]);

  if (query.isPending) return <div className="grid gap-4" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (!query.data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void query.refetch()}>{tc('retry')}</Button>}>{quizErrorMessage(query.error, te, 'quiz')}</Alert>;

  const change = (next: DraftSlot[]) => { setDraft(next); setFormError(null); };
  const edit = (key: string, patch: Partial<DraftSlot>) => {
    change(slots.map((s) => (s.key === key ? { ...s, ...patch } : s)));
    if ('points' in patch) setInvalid((old) => { const n = new Set(old); n.delete(key); return n; });
  };
  const add = (more: DraftSlot[]) => {
    if (slots.length + more.length > MAX_SLOTS) { setFormError(t('tooMany', { max: MAX_SLOTS })); return; }
    change([...slots, ...more]);
  };

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (save.isPending) return;
    const bad = invalidSlots(slots).map((i) => slots[i]!.key);
    setInvalid(new Set(bad));
    if (bad.length) { setFormError(t('fixErrors')); focusLater(`${uid}-points-${bad[0]!}`); return; }
    setFormError(null);
    try {
      await save.mutateAsync(toSlotInputs(slots));
      setDraft(null);
      toast({ title: t('saved'), tone: 'success' });
    } catch (e) {
      // Un 422 de una casilla se marca en ella (sus puntos, o su pregunta si ya no está disponible); lo demás va al aviso.
      const keysOf = (field: 'points' | 'questionId') => fieldProblems(e).flatMap((p) => {
        const m = new RegExp(`^slots\\[(\\d+)\\]\\.${field}$`).exec(p.field);
        return m && slots[Number(m[1])] ? [slots[Number(m[1])]!.key] : [];
      });
      const points = keysOf('points');
      const questions = keysOf('questionId');
      if (isApiError(e) && e.code === 'VALIDATION' && (points.length || questions.length)) {
        setInvalid(new Set(points));
        setUnavailable(new Set(questions));
        setFormError(t(questions.length ? 'fixQuestions' : 'fixErrors'));
        // Al primero en orden visual: los puntos de esa casilla o su «Quitar».
        const first = slots.find((x) => points.includes(x.key) || questions.includes(x.key))!;
        focusLater(points.includes(first.key) ? `${uid}-points-${first.key}` : `${uid}-remove-${first.key}`);
      } else setFormError(quizErrorMessage(e, te, 'quiz'));
    }
  };

  const label = (s: DraftSlot) => (s.randomCategoryId ? t('random', { category: s.categoryName ?? '' }) : s.questionName ?? '');
  const groups = Array.from({ length: lastPage }, (_, p) => slots.map((s, i) => ({ s, i })).filter(({ i }) => pages[i] === p + 1));

  return (
    <>
      <form onSubmit={submit} noValidate className="grid gap-6">
        {locked ? (
          <Alert tone="warning" action={<Button type="button" variant="secondary" size="sm" onClick={onGoToResults}>{t('goRegrade')}</Button>}>
            {t('locked', { count: quiz.attemptsCount })}
          </Alert>
        ) : null}
        {query.data.shortCategories.length > 0 ? (
          <Alert tone="warning" title={t('shortTitle')}>
            <ul className="grid gap-1">{query.data.shortCategories.map((c) => <li key={c.categoryId}>{t('short', { name: c.name, available: c.available, needed: c.needed })}</li>)}</ul>
          </Alert>
        ) : null}
        {formError ? <Alert tone="danger">{formError}</Alert> : null}

        <div className="flex flex-wrap items-center justify-between gap-4">
          <p className="text-sm font-medium text-fg-primary">{t('summary', { count: slots.length, points: totalPoints(slots) })}</p>
          {editable ? (
            <div className="flex flex-wrap gap-3">
              <Button type="button" variant="secondary" size="sm" leading={<Library {...ICON} />} onClick={() => setDialog('bank')}>{t('addFromBank')}</Button>
              <Button type="button" variant="secondary" size="sm" leading={<Shuffle {...ICON} />} onClick={() => setDialog('random')}>{t('addRandom')}</Button>
              <DropdownMenu>
                <DropdownMenuTrigger asChild>
                  <Button type="button" variant="secondary" size="sm" leading={<Plus {...ICON} />} trailing={<ChevronDown {...ICON} className="size-icon-sm" />}>{t('createQuestion')}</Button>
                </DropdownMenuTrigger>
                <DropdownMenuContent align="end">
                  {QUESTION_TYPES.map((qt) => <DropdownMenuItem key={qt} onSelect={() => setCreating(qt)}>{tb(`types.${qt}`)}</DropdownMenuItem>)}
                </DropdownMenuContent>
              </DropdownMenu>
            </div>
          ) : null}
        </div>

        {slots.length === 0 ? <p className="text-sm text-fg-muted">{t('empty')}</p> : groups.map((group, p) => (
          <section key={p} aria-labelledby={lastPage > 1 ? `${uid}-page-${p + 1}` : undefined} className="grid gap-2">
            {lastPage > 1 ? <h3 id={`${uid}-page-${p + 1}`} className="text-xs font-semibold uppercase tracking-wide text-fg-muted">{t('page', { page: p + 1 })}</h3> : null}
            <ol className="grid gap-2">
              {group.map(({ s, i }) => {
                const n = i + 1;
                const pointsId = `${uid}-points-${s.key}`;
                const bad = invalid.has(s.key);
                const gone = unavailable.has(s.key);
                const goneId = `${uid}-gone-${s.key}`;
                return (
                  <li key={s.key} className="grid gap-3 rounded-lg border border-border-subtle bg-bg-surface p-4 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-center">
                    <div className="grid min-w-0 gap-1">
                      <span className="flex min-w-0 flex-wrap items-center gap-2 text-sm">
                        <span className="tabular-nums text-fg-muted">{t('number', { n })}</span>
                        <span className="min-w-0 break-words font-medium text-fg-primary">{label(s)}</span>
                        {s.questionType ? <Badge size="sm">{tb(`types.${s.questionType}`)}</Badge> : null}
                        {s.archived ? <Badge size="sm" tone="warning">{t('archived')}</Badge> : null}
                      </span>
                      {gone ? <FormMessage id={goneId} tone="error">{t('questionUnavailable')}</FormMessage> : null}
                      {editable && i > 0 ? (
                        <Checkbox id={`${uid}-break-${s.key}`} checked={s.newPage} onCheckedChange={(v) => edit(s.key, { newPage: v })}
                          label={<><span aria-hidden>{t('newPageShort')}</span><span className="sr-only">{t('newPage', { n })}</span></>} />
                      ) : null}
                    </div>
                    <div className="flex flex-wrap items-start gap-2">
                      {isDescription(s) ? <span className="py-2 text-sm text-fg-muted">{t('noPoints')}</span> : editable ? (
                        <div className="grid w-28 gap-1">
                          <label htmlFor={pointsId} className="sr-only">{t('points', { n })}</label>
                          <Input id={pointsId} inputMode="decimal" value={s.points} invalid={bad} onChange={(e) => edit(s.key, { points: e.target.value })}
                            aria-describedby={bad ? `${pointsId}-error` : undefined} />
                          {bad ? <FormMessage id={`${pointsId}-error`} tone="error">{t('pointsError')}</FormMessage> : null}
                        </div>
                      ) : <span className="py-2 text-sm tabular-nums text-fg-default">{f.number(Number(s.points), { maximumFractionDigits: 2 })}</span>}
                      {editable ? (
                        <>
                          <IconButton type="button" variant="ghost" size="sm" label={t('moveUp', { n })} disabled={i === 0} onClick={() => change(moveSlot(slots, i, i - 1))}><ArrowUp {...ICON} className="size-icon" /></IconButton>
                          <IconButton type="button" variant="ghost" size="sm" label={t('moveDown', { n })} disabled={i === slots.length - 1} onClick={() => change(moveSlot(slots, i, i + 1))}><ArrowDown {...ICON} className="size-icon" /></IconButton>
                          <IconButton id={`${uid}-remove-${s.key}`} type="button" variant="ghost" size="sm" label={t('remove', { n })} aria-describedby={gone ? goneId : undefined}
                            onClick={() => change(removeSlot(slots, s.key))}><Trash2 {...ICON} className="size-icon" /></IconButton>
                        </>
                      ) : null}
                    </div>
                  </li>
                );
              })}
            </ol>
          </section>
        ))}
        {lastPage > 1 && quiz.paging !== 'MANUAL' ? <p className="text-xs text-fg-muted">{t('pagingNote')}</p> : null}

        {editable && draft ? (
          <div className="flex flex-wrap items-center justify-end gap-4 border-t border-border-subtle pt-5">
            <span className="mr-auto text-sm text-fg-muted">{t('unsaved')}</span>
            <Button type="button" variant="secondary" disabled={save.isPending} onClick={() => { setDraft(null); setInvalid(new Set()); setUnavailable(new Set()); setFormError(null); }}>{t('discard')}</Button>
            <Button type="submit" loading={save.isPending}>{t('save')}</Button>
          </div>
        ) : null}
      </form>
      {/* Los diálogos fuera del formulario: el editor de preguntas lleva el suyo. */}
      {dialog === 'bank' ? <PickFromBankDialog courseId={courseId} present={present} onClose={() => setDialog(null)} onAdd={(qs) => add(qs.map(fixedSlot))} /> : null}
      {dialog === 'random' ? <RandomDialog courseId={courseId} room={MAX_SLOTS - slots.length} onClose={() => setDialog(null)} onAdd={(c, count, points) => add(randomSlots(c, count, points))} /> : null}
      <Suspense fallback={null}>
        {creating ? <QuestionEditorDialog courseId={courseId} open onOpenChange={(o) => { if (!o) setCreating(null); }} target={{ create: creating, categoryId: null }} onSaved={(q) => add([fixedSlot(q)])} /> : null}
      </Suspense>
    </>
  );
}

/** «Añadir del banco»: filtra por categoría y nombre y marca varias preguntas; las que ya están no se pueden volver a añadir. */
function PickFromBankDialog({ courseId, present, onClose, onAdd }: { courseId: string; present: Set<string>; onClose: () => void; onAdd: (qs: QuestionSummary[]) => void }) {
  const t = useTranslations('quiz.structure.pick');
  const tb = useTranslations('quiz.bank');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const uid = useId();
  const categories = useBankCategories(courseId);
  const [category, setCategory] = useState(ALL);
  const [search, setSearch] = useState('');
  const q = useDebounced(search.trim(), 300);
  const list = useQuestions(courseId, { category: category === ALL ? null : category, q });
  const [chosen, setChosen] = useState<Map<string, QuestionSummary>>(new Map());
  const items = list.data?.pages.flatMap((p) => p.items) ?? [];
  const toggle = (item: QuestionSummary, on: boolean) => setChosen((old) => { const n = new Map(old); if (on) n.set(item.id, item); else n.delete(item.id); return n; });
  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('title')} closeLabel={tc('close')} size="lg">
        <div className="grid gap-5">
          <div className="grid gap-4 sm:grid-cols-[14rem_minmax(0,1fr)]">
            <Field htmlFor={`${uid}-category`} label={t('category')}>
              <Select id={`${uid}-category`} value={category} onValueChange={setCategory}
                options={[{ value: ALL, label: t('all') }, ...(categories.data ?? []).map((c) => ({ value: c.id, label: c.name }))]} />
            </Field>
            <Field htmlFor={`${uid}-search`} label={t('search')}>
              <Input id={`${uid}-search`} type="search" value={search} onChange={(e) => setSearch(e.target.value)} leadingIcon={<Search strokeWidth={1.75} />} />
            </Field>
          </div>
          {list.isError ? <Alert tone="danger">{quizErrorMessage(list.error, te)}</Alert> : list.isPending ? <Skeleton className="h-32" aria-hidden /> : items.length === 0 ? (
            <p className="text-sm text-fg-muted">{t('empty')}</p>
          ) : (
            <ul aria-label={t('list')} className="grid max-h-[50dvh] gap-3 overflow-y-auto">
              {items.map((item) => {
                const already = present.has(item.id);
                return (
                  <li key={item.id}>
                    <Checkbox id={`${uid}-q-${item.id}`} checked={already || chosen.has(item.id)} disabled={already} onCheckedChange={(v) => toggle(item, v)}
                      label={item.name} description={already ? t('already') : tb(`types.${item.type}`)} />
                  </li>
                );
              })}
            </ul>
          )}
          <LoadMore hasNextPage={Boolean(list.hasNextPage)} isFetching={list.isFetchingNextPage} paused={list.isError} onLoadMore={() => void list.fetchNextPage()} label={t('loadMore')} />
        </div>
        <DialogFooter>
          <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
          <Button disabled={chosen.size === 0} onClick={() => { onAdd([...chosen.values()]); onClose(); }}>{t('add', { count: chosen.size })}</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

/** «Añadir al azar»: N casillas de una categoría, con los mismos puntos. */
function RandomDialog({ courseId, room, onClose, onAdd }: {
  courseId: string; room: number; onClose: () => void; onAdd: (category: BankCategory, count: number, points: string) => void;
}) {
  const t = useTranslations('quiz.structure.randomDialog');
  const ts = useTranslations('quiz.structure');
  const tc = useTranslations('common');
  const uid = useId();
  const categories = useBankCategories(courseId);
  const [category, setCategory] = useState('');
  const [count, setCount] = useState('1');
  const [points, setPoints] = useState('1');
  const [errors, setErrors] = useState<{ category?: string; count?: string; points?: string }>({});
  const max = Math.max(1, room);
  const submit = () => {
    const chosen = categories.data?.find((c) => c.id === category);
    const n = /^\d+$/.test(count.trim()) ? Number(count.trim()) : null;
    const p = normalizePoints(points);
    const next = {
      category: chosen ? undefined : t('categoryRequired'),
      count: n === null || n < 1 || n > max ? t('countError', { max }) : undefined,
      points: p === null || p <= 0 || p > MAX_SLOT_POINTS ? ts('pointsError') : undefined,
    };
    setErrors(next);
    const first = (['category', 'count', 'points'] as const).find((k) => next[k]);
    if (first) { document.getElementById(`${uid}-${first}`)?.focus(); return; }
    onAdd(chosen!, n!, String(p));
    onClose();
  };
  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('title')} description={t('body')} closeLabel={tc('close')}>
        <div className="grid gap-6">
          <Field htmlFor={`${uid}-category`} label={t('category')} error={errors.category} required requiredLabel={tc('required')}>
            <Select id={`${uid}-category`} value={category} placeholder={t('category')} onValueChange={(v) => { setCategory(v); setErrors((e) => ({ ...e, category: undefined })); }}
              options={(categories.data ?? []).map((c) => ({ value: c.id, label: t('categoryOption', { name: c.name, count: c.questionCount }) }))} />
          </Field>
          <div className="grid gap-6 sm:grid-cols-2">
            <Field htmlFor={`${uid}-count`} label={t('count')} error={errors.count} required requiredLabel={tc('required')}>
              <Input id={`${uid}-count`} type="number" inputMode="numeric" min={1} max={max} value={count} onChange={(e) => setCount(e.target.value)} />
            </Field>
            <Field htmlFor={`${uid}-points`} label={t('points')} error={errors.points} required requiredLabel={tc('required')}>
              <Input id={`${uid}-points`} inputMode="decimal" value={points} onChange={(e) => setPoints(e.target.value)} />
            </Field>
          </div>
        </div>
        <DialogFooter>
          <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
          <Button onClick={submit}>{t('add')}</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
