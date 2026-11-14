'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, LoadMore, Select, Skeleton, useToast } from '@/components/ui';
import { quizErrorMessage } from '@/lib/quiz/errors';
import { useBankCategories, useCopyQuestions, useCopySources, useQuestions } from '@/lib/quiz/hooks';
import type { BankCategory } from '@/lib/quiz/types';

/**
 * Copiar preguntas desde otro curso donde la persona también tiene `course:update` (spec §10): categorías enteras y/o preguntas sueltas,
 * a una categoría de este curso (por defecto, la que se está mirando). Una pregunta suelta de una categoría elegida entera no cuenta dos veces.
 */
export function CopyDialog({ courseId, open, onOpenChange, onDone, targetCategoryId }: {
  courseId: string; open: boolean; onOpenChange: (open: boolean) => void; onDone?: () => void; targetCategoryId: string | null;
}) {
  const t = useTranslations('quiz.bank.copyDialog');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const sources = useCopySources(courseId);
  const targets = useBankCategories(courseId);
  const copy = useCopyQuestions(courseId);
  const [source, setSource] = useState<string | null>(null);
  const sourceCategories = useBankCategories(source);
  const [whole, setWhole] = useState<Set<string>>(new Set());
  /** Pregunta suelta → su categoría (para no contarla si la categoría se copia entera). */
  const [picked, setPicked] = useState<Map<string, string>>(new Map());
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const [chosenTarget, setChosenTarget] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const target = chosenTarget ?? targetCategoryId ?? targets.data?.[0]?.id ?? null;

  const cats = sourceCategories.data ?? [];
  const questionIds = [...picked].filter(([, cat]) => !whole.has(cat)).map(([id]) => id);
  const count = cats.filter((c) => whole.has(c.id)).reduce((sum, c) => sum + c.questionCount, 0) + questionIds.length;

  const chooseSource = (id: string) => { setSource(id); setWhole(new Set()); setPicked(new Map()); setExpanded(new Set()); setError(null); };
  const toggle = <T,>(set: Set<T>, value: T) => { const next = new Set(set); if (next.has(value)) next.delete(value); else next.add(value); return next; };
  const togglePick = (id: string, category: string) => setPicked((old) => { const next = new Map(old); if (next.has(id)) next.delete(id); else next.set(id, category); return next; });

  const submit = async () => {
    if (!source || count === 0) return;
    setError(null);
    try {
      const done = await copy.mutateAsync({ fromCourseId: source, questionIds, categoryIds: [...whole], targetCategoryId: target });
      toast({ title: t('done', { count: done.copied }), tone: 'success' });
      onDone?.();
      onOpenChange(false);
    } catch (e) {
      setError(quizErrorMessage(e, te));
    }
  };

  const options = (sources.data ?? []).map((c) => ({ value: c.id, label: `${c.shortName} · ${c.fullName}` }));
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('title')} description={t('body')} closeLabel={tc('close')} size="lg">
        <div className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {sources.isPending ? <Skeleton className="h-control" aria-hidden />
            : sources.isError ? <Alert tone="danger">{quizErrorMessage(sources.error, te)}</Alert>
              : options.length === 0 ? <Alert tone="info">{t('noSources')}</Alert> : (
                <Field htmlFor={`${uid}-source`} label={t('source')}>
                  <Select id={`${uid}-source`} value={source ?? ''} placeholder={t('sourcePlaceholder')} options={options} onValueChange={chooseSource} />
                </Field>
              )}
          {source ? (
            sourceCategories.isPending ? <Skeleton className="h-40" aria-hidden /> : (
              <fieldset className="grid min-w-0 gap-5">
                <legend className="mb-4 text-sm font-semibold text-fg-primary">{t('sourceCategories')}</legend>
                <ul className="grid gap-5">
                  {cats.map((c) => (
                    <SourceCategory key={c.id} sourceId={source} category={c} whole={whole.has(c.id)} expanded={expanded.has(c.id)} picked={picked}
                      onWhole={() => setWhole((s) => toggle(s, c.id))} onExpand={() => setExpanded((s) => toggle(s, c.id))} onPick={(id) => togglePick(id, c.id)} />
                  ))}
                </ul>
              </fieldset>
            )
          ) : null}
          <Field htmlFor={`${uid}-target`} label={t('target')} className="sm:max-w-sm">
            <Select id={`${uid}-target`} value={target ?? ''} options={(targets.data ?? []).map((c) => ({ value: c.id, label: c.name }))} onValueChange={setChosenTarget} />
          </Field>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button loading={copy.isPending} disabled={count === 0} onClick={submit}>{t('confirm', { count })}</Button>
          </DialogFooter>
        </div>
      </DialogContent>
    </Dialog>
  );
}

/** Una categoría del curso de origen: copiarla entera o desplegar sus preguntas para elegir sueltas. */
function SourceCategory({ sourceId, category, whole, expanded, picked, onWhole, onExpand, onPick }: {
  sourceId: string; category: BankCategory; whole: boolean; expanded: boolean; picked: Map<string, string>; onWhole: () => void; onExpand: () => void; onPick: (id: string) => void;
}) {
  const t = useTranslations('quiz.bank.copyDialog');
  const uid = useId();
  return (
    <li className="grid gap-3">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <Checkbox id={`${uid}-whole`} checked={whole} onCheckedChange={onWhole} label={t('wholeCategory', { name: category.name, count: category.questionCount })} />
        {category.questionCount > 0 ? (
          <Button variant="ghost" size="sm" aria-expanded={expanded} aria-controls={`${uid}-questions`} onClick={onExpand}>{t('pick', { name: category.name })}</Button>
        ) : null}
      </div>
      {expanded ? <div id={`${uid}-questions`} className="ps-9"><SourceQuestions sourceId={sourceId} category={category} whole={whole} picked={picked} onPick={onPick} /></div> : null}
    </li>
  );
}

function SourceQuestions({ sourceId, category, whole, picked, onPick }: { sourceId: string; category: BankCategory; whole: boolean; picked: Map<string, string>; onPick: (id: string) => void }) {
  const t = useTranslations('quiz.bank.copyDialog');
  const tb = useTranslations('quiz.bank');
  const te = useTranslations('quiz.errors');
  const uid = useId();
  const query = useQuestions(sourceId, { category: category.id });
  const items = query.data?.pages.flatMap((p) => p.items) ?? [];
  if (query.isPending) return <Skeleton className="h-20" aria-hidden />;
  if (query.isError) return <Alert tone="danger">{quizErrorMessage(query.error, te)}</Alert>;
  if (items.length === 0) return <p className="text-sm text-fg-muted">{t('noQuestions')}</p>;
  return (
    <div className="grid gap-4">
      <ul aria-label={t('questionsOf', { name: category.name })} className="grid gap-3">
        {items.map((q) => (
          <li key={q.id}>
            <Checkbox id={`${uid}-${q.id}`} checked={whole || picked.has(q.id)} disabled={whole} onCheckedChange={() => onPick(q.id)} label={q.name} description={tb(`types.${q.type}`)} />
          </li>
        ))}
      </ul>
      <LoadMore hasNextPage={!!query.hasNextPage} isFetching={query.isFetchingNextPage} paused={query.isFetchNextPageError} onLoadMore={() => void query.fetchNextPage()} label={tb('loadMore')} />
    </div>
  );
}
