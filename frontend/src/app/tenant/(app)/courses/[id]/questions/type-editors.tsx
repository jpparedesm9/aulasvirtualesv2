'use client';
import { ArrowDown, ArrowUp, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { Button, Checkbox, Field, FormMessage, IconButton, Input, RadioGroup } from '@/components/ui';
import { LIMITS, newAnswer, newChoice, newId, newNumeric, type QuestionForm } from '@/lib/quiz/question-form';
import { FeedbackField, FractionSelect, GroupError } from './fields';

/** Lo que cada editor de tipo necesita del formulario: el estado, cambiarlo (limpiando los errores de esas rutas) y el mensaje de una ruta. */
export interface TypeEditorProps {
  form: QuestionForm;
  update: (patch: Partial<QuestionForm>, paths?: string[]) => void;
  message: (path: string) => string | undefined;
  /** Prefijo de los `id` de este formulario (`useId`). */
  uid: string;
}

/** El editor de la parte propia de cada tipo (el `data` de la pregunta). */
export function TypeEditor(props: TypeEditorProps) {
  switch (props.form.type) {
    case 'SINGLE_CHOICE':
    case 'MULTI_CHOICE': return <ChoiceEditor {...props} />;
    case 'TRUE_FALSE': return <TrueFalseEditor {...props} />;
    case 'SHORT_ANSWER': return <ShortAnswerEditor {...props} />;
    case 'NUMERICAL': return <NumericalEditor {...props} />;
    case 'MATCHING': return <MatchingEditor {...props} />;
    case 'ORDERING': return <OrderingEditor {...props} />;
    case 'ESSAY': return <EssayEditor {...props} />;
    case 'DESCRIPTION': return <DescriptionNote />;
  }
}

const replace = <T,>(list: T[], i: number, patch: Partial<T>): T[] => list.map((x, k) => (k === i ? { ...x, ...patch } : x));
const without = <T,>(list: T[], i: number): T[] => list.filter((_, k) => k !== i);

/** Un grupo de filas con su título, su ayuda y su error de grupo. */
function Group({ id, legend, help, error, children }: { id: string; legend: string; help?: string; error?: string; children: ReactNode }) {
  const describedBy = [help ? `${id}-help` : null, error ? `${id}-error` : null].filter(Boolean).join(' ') || undefined;
  return (
    <fieldset className="grid min-w-0 gap-5" aria-describedby={describedBy}>
      <legend className="mb-4 text-sm font-semibold text-fg-primary">{legend}</legend>
      {help ? <FormMessage id={`${id}-help`}>{help}</FormMessage> : null}
      <GroupError id={`${id}-error`} message={error} />
      {children}
    </fieldset>
  );
}

/** Una fila numerada con su botón de quitar (deshabilitado si la lista ya está en su mínimo). */
function Row({ title, removeLabel, canRemove, onRemove, children, actions }: { title: string; removeLabel: string; canRemove: boolean; onRemove: () => void; children: ReactNode; actions?: ReactNode }) {
  return (
    <li className="grid gap-4 rounded-lg border border-border-subtle p-5">
      <div className="flex items-center justify-between gap-4">
        <span className="text-sm font-medium text-fg-default">{title}</span>
        <div className="flex gap-2">
          {actions}
          <IconButton label={removeLabel} variant="ghost" size="sm" disabled={!canRemove} onClick={onRemove}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
        </div>
      </div>
      {children}
    </li>
  );
}

function ChoiceEditor({ form, update, message, uid }: TypeEditorProps) {
  const t = useTranslations('quiz.bank.editor');
  const rows = form.options;
  const set = (i: number, patch: Partial<(typeof rows)[number]>, field: string) => update({ options: replace(rows, i, patch) }, [`data.options[${i}].${field}`, 'data.options']);
  return (
    <Group id={`${uid}-options`} legend={t('options')} help={form.type === 'SINGLE_CHOICE' ? t('singleHelp') : t('multiHelp')} error={message('data.options')}>
      <ol className="grid gap-5">
        {rows.map((o, i) => {
          const n = i + 1;
          const id = `${uid}-option-${o.id}`;
          return (
            <Row key={o.id} title={t('option', { n })} removeLabel={t('removeOption', { n })} canRemove={rows.length > 2} onRemove={() => update({ options: without(rows, i) }, ['data.options'])}>
              <div className="grid gap-4 sm:grid-cols-[minmax(0,1fr)_10rem]">
                <Field htmlFor={`${id}-text`} label={t('textLabel')} error={message(`data.options[${i}].text`)}>
                  <Input id={`${id}-text`} aria-label={t('optionText', { n })} value={o.text} maxLength={LIMITS.text} invalid={!!message(`data.options[${i}].text`)} onChange={(e) => set(i, { text: e.target.value }, 'text')} />
                </Field>
                <FractionSelect id={`${id}-fraction`} label={t('fraction')} ariaLabel={t('optionFraction', { n })} value={o.fraction} onChange={(fraction) => set(i, { fraction }, 'fraction')} />
              </div>
              <FeedbackField id={`${id}-feedback`} label={t('feedback')} ariaLabel={t('optionFeedback', { n })} value={o.feedbackMd} error={message(`data.options[${i}].feedbackMd`)} onChange={(feedbackMd) => set(i, { feedbackMd }, 'feedbackMd')} />
            </Row>
          );
        })}
      </ol>
      <div><Button variant="secondary" disabled={rows.length >= LIMITS.rows} onClick={() => update({ options: [...rows, newChoice(rows.map((o) => o.id))] }, ['data.options'])}>{t('addOption')}</Button></div>
      <Checkbox id={`${uid}-shuffle`} checked={form.shuffle} onCheckedChange={(shuffle) => update({ shuffle })} label={t('shuffle')} />
    </Group>
  );
}

function TrueFalseEditor({ form, update, message, uid }: TypeEditorProps) {
  const t = useTranslations('quiz.bank.editor');
  const error = message('data.correct');
  return (
    <div className="grid gap-7">
      <div className="grid gap-4">
        <span id={`${uid}-correct`} className="text-sm font-semibold text-fg-primary">{t('correct')}</span>
        <GroupError id={`${uid}-correct-error`} message={error} />
        <RadioGroup aria-labelledby={`${uid}-correct`} aria-describedby={error ? `${uid}-correct-error` : undefined} aria-invalid={error ? true : undefined} orientation="horizontal" value={form.correct === null ? '' : String(form.correct)} onValueChange={(v) => update({ correct: v === 'true' }, ['data.correct'])}
          options={[{ value: 'true', label: t('true') }, { value: 'false', label: t('false') }]} />
      </div>
      <FeedbackField id={`${uid}-fb-true`} label={t('feedbackTrue')} ariaLabel={t('feedbackTrue')} value={form.feedbackTrueMd} error={message('data.feedbackTrueMd')} onChange={(feedbackTrueMd) => update({ feedbackTrueMd }, ['data.feedbackTrueMd'])} />
      <FeedbackField id={`${uid}-fb-false`} label={t('feedbackFalse')} ariaLabel={t('feedbackFalse')} value={form.feedbackFalseMd} error={message('data.feedbackFalseMd')} onChange={(feedbackFalseMd) => update({ feedbackFalseMd }, ['data.feedbackFalseMd'])} />
    </div>
  );
}

function ShortAnswerEditor({ form, update, message, uid }: TypeEditorProps) {
  const t = useTranslations('quiz.bank.editor');
  const rows = form.answers;
  const set = (i: number, patch: Partial<(typeof rows)[number]>, field: string) => update({ answers: replace(rows, i, patch) }, [`data.answers[${i}].${field}`, 'data.answers']);
  return (
    <Group id={`${uid}-answers`} legend={t('answers')} help={t('answersHelp')} error={message('data.answers')}>
      <ol className="grid gap-5">
        {rows.map((a, i) => {
          const n = i + 1;
          const id = `${uid}-answer-${i}`;
          return (
            // Las respuestas aceptadas no tienen id propio en el `data`: la posición basta (solo cambia al quitar una fila).
            <Row key={i} title={t('answer', { n })} removeLabel={t('removeAnswer', { n })} canRemove={rows.length > 1} onRemove={() => update({ answers: without(rows, i) }, ['data.answers'])}>
              <div className="grid gap-4 sm:grid-cols-[minmax(0,1fr)_10rem]">
                <Field htmlFor={`${id}-text`} label={t('textLabel')} error={message(`data.answers[${i}].text`)}>
                  <Input id={`${id}-text`} aria-label={t('answerText', { n })} value={a.text} maxLength={LIMITS.text} invalid={!!message(`data.answers[${i}].text`)} onChange={(e) => set(i, { text: e.target.value }, 'text')} />
                </Field>
                <FractionSelect id={`${id}-fraction`} label={t('fraction')} ariaLabel={t('answerFraction', { n })} value={a.fraction} onChange={(fraction) => set(i, { fraction }, 'fraction')} />
              </div>
              <FeedbackField id={`${id}-feedback`} label={t('feedback')} ariaLabel={t('answerFeedback', { n })} value={a.feedbackMd} error={message(`data.answers[${i}].feedbackMd`)} onChange={(feedbackMd) => set(i, { feedbackMd }, 'feedbackMd')} />
            </Row>
          );
        })}
      </ol>
      <div><Button variant="secondary" disabled={rows.length >= LIMITS.rows} onClick={() => update({ answers: [...rows, newAnswer()] }, ['data.answers'])}>{t('addAnswer')}</Button></div>
      <div className="grid gap-4">
        <Checkbox id={`${uid}-case`} checked={form.caseSensitive} onCheckedChange={(caseSensitive) => update({ caseSensitive })} label={t('caseSensitive')} />
        <Checkbox id={`${uid}-accents`} checked={form.ignoreAccents} onCheckedChange={(ignoreAccents) => update({ ignoreAccents })} label={t('ignoreAccents')} />
      </div>
    </Group>
  );
}

function NumericalEditor({ form, update, message, uid }: TypeEditorProps) {
  const t = useTranslations('quiz.bank.editor');
  const rows = form.numeric;
  const set = (i: number, patch: Partial<(typeof rows)[number]>, field: string) => update({ numeric: replace(rows, i, patch) }, [`data.answers[${i}].${field}`, 'data.answers']);
  return (
    <Group id={`${uid}-numeric`} legend={t('answers')} help={t('answersHelp')} error={message('data.answers')}>
      <ol className="grid gap-5">
        {rows.map((a, i) => {
          const n = i + 1;
          const id = `${uid}-num-${i}`;
          const valueError = message(`data.answers[${i}].value`);
          const toleranceError = message(`data.answers[${i}].tolerance`);
          return (
            <Row key={i} title={t('answer', { n })} removeLabel={t('removeAnswer', { n })} canRemove={rows.length > 1} onRemove={() => update({ numeric: without(rows, i) }, ['data.answers'])}>
              <div className="grid gap-4 sm:grid-cols-3">
                <Field htmlFor={`${id}-value`} label={t('value')} error={valueError}>
                  <Input id={`${id}-value`} aria-label={t('answerValue', { n })} inputMode="decimal" autoComplete="off" value={a.value} invalid={!!valueError} onChange={(e) => set(i, { value: e.target.value }, 'value')} />
                </Field>
                <Field htmlFor={`${id}-tolerance`} label={t('tolerance')} error={toleranceError}>
                  <Input id={`${id}-tolerance`} aria-label={t('answerTolerance', { n })} inputMode="decimal" autoComplete="off" value={a.tolerance} invalid={!!toleranceError} onChange={(e) => set(i, { tolerance: e.target.value }, 'tolerance')} />
                </Field>
                <FractionSelect id={`${id}-fraction`} label={t('fraction')} ariaLabel={t('answerFraction', { n })} value={a.fraction} onChange={(fraction) => set(i, { fraction }, 'fraction')} />
              </div>
              <FeedbackField id={`${id}-feedback`} label={t('feedback')} ariaLabel={t('answerFeedback', { n })} value={a.feedbackMd} error={message(`data.answers[${i}].feedbackMd`)} onChange={(feedbackMd) => set(i, { feedbackMd }, 'feedbackMd')} />
            </Row>
          );
        })}
      </ol>
      <div><Button variant="secondary" disabled={rows.length >= LIMITS.rows} onClick={() => update({ numeric: [...rows, newNumeric()] }, ['data.answers'])}>{t('addAnswer')}</Button></div>
    </Group>
  );
}

function MatchingEditor({ form, update, message, uid }: TypeEditorProps) {
  const t = useTranslations('quiz.bank.editor');
  const { pairs, distractors } = form;
  const setPair = (i: number, patch: Partial<(typeof pairs)[number]>, field: string) => update({ pairs: replace(pairs, i, patch) }, [`data.pairs[${i}].${field}`]);
  return (
    <div className="grid gap-7">
      <Group id={`${uid}-pairs`} legend={t('pairs')} error={message('data.pairs')}>
        <ol className="grid gap-5">
          {pairs.map((p, i) => {
            const n = i + 1;
            const id = `${uid}-pair-${p.id}`;
            return (
              <Row key={p.id} title={t('pair', { n })} removeLabel={t('removePair', { n })} canRemove={pairs.length > 2} onRemove={() => update({ pairs: without(pairs, i) }, ['data.pairs'])}>
                <div className="grid gap-4 sm:grid-cols-2">
                  <Field htmlFor={`${id}-prompt`} label={t('prompt')} error={message(`data.pairs[${i}].prompt`)}>
                    <Input id={`${id}-prompt`} aria-label={t('pairPrompt', { n })} value={p.prompt} maxLength={LIMITS.text} invalid={!!message(`data.pairs[${i}].prompt`)} onChange={(e) => setPair(i, { prompt: e.target.value }, 'prompt')} />
                  </Field>
                  <Field htmlFor={`${id}-answer`} label={t('answerLabel')} error={message(`data.pairs[${i}].answer`)}>
                    <Input id={`${id}-answer`} aria-label={t('pairAnswer', { n })} value={p.answer} maxLength={LIMITS.text} invalid={!!message(`data.pairs[${i}].answer`)} onChange={(e) => setPair(i, { answer: e.target.value }, 'answer')} />
                  </Field>
                </div>
              </Row>
            );
          })}
        </ol>
        <div><Button variant="secondary" disabled={pairs.length >= LIMITS.rows} onClick={() => update({ pairs: [...pairs, { id: newId(pairs.map((p) => p.id)), prompt: '', answer: '' }] }, ['data.pairs'])}>{t('addPair')}</Button></div>
      </Group>
      <Group id={`${uid}-distractors`} legend={t('distractors')} help={t('distractorsHelp')} error={message('data.distractors')}>
        {distractors.length > 0 ? (
          <ol className="grid gap-4">
            {distractors.map((d, i) => {
              const n = i + 1;
              const id = `${uid}-distractor-${i}`;
              const error = message(`data.distractors[${i}]`);
              return (
                <li key={i} className="flex items-end gap-3">
                  <Field htmlFor={id} label={t('distractor', { n })} error={error} className="min-w-0 flex-1">
                    <Input id={id} value={d} maxLength={LIMITS.text} invalid={!!error} onChange={(e) => update({ distractors: distractors.map((x, k) => (k === i ? e.target.value : x)) }, [`data.distractors[${i}]`])} />
                  </Field>
                  <IconButton label={t('removeDistractor', { n })} variant="ghost" onClick={() => update({ distractors: without(distractors, i) }, ['data.distractors'])}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                </li>
              );
            })}
          </ol>
        ) : null}
        <div><Button variant="secondary" disabled={distractors.length >= LIMITS.distractors} onClick={() => update({ distractors: [...distractors, ''] })}>{t('addDistractor')}</Button></div>
      </Group>
    </div>
  );
}

function OrderingEditor({ form, update, message, uid }: TypeEditorProps) {
  const t = useTranslations('quiz.bank.editor');
  const items = form.items;
  const move = (i: number, to: number) => {
    const next = items.slice();
    [next[i], next[to]] = [next[to]!, next[i]!];
    update({ items: next }, ['data.items']);
  };
  return (
    <Group id={`${uid}-items`} legend={t('items')} help={t('itemsHelp')} error={message('data.items')}>
      <ol className="grid gap-4">
        {items.map((item, i) => {
          const n = i + 1;
          const id = `${uid}-item-${item.id}`;
          const error = message(`data.items[${i}].text`);
          return (
            <li key={item.id} className="flex items-end gap-2">
              <Field htmlFor={id} label={t('item', { n })} error={error} className="min-w-0 flex-1">
                <Input id={id} value={item.text} maxLength={LIMITS.text} invalid={!!error} onChange={(e) => update({ items: replace(items, i, { text: e.target.value }) }, [`data.items[${i}].text`])} />
              </Field>
              <IconButton label={t('moveUp', { n })} variant="ghost" disabled={i === 0} onClick={() => move(i, i - 1)}><ArrowUp className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
              <IconButton label={t('moveDown', { n })} variant="ghost" disabled={i === items.length - 1} onClick={() => move(i, i + 1)}><ArrowDown className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
              <IconButton label={t('removeItem', { n })} variant="ghost" disabled={items.length <= 2} onClick={() => update({ items: without(items, i) }, ['data.items'])}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
            </li>
          );
        })}
      </ol>
      <div><Button variant="secondary" disabled={items.length >= LIMITS.rows} onClick={() => update({ items: [...items, { id: newId(items.map((x) => x.id)), text: '' }] }, ['data.items'])}>{t('addItem')}</Button></div>
    </Group>
  );
}

function EssayEditor({ form, update, message, uid }: TypeEditorProps) {
  const t = useTranslations('quiz.bank.editor');
  const minError = message('data.minWords');
  const maxError = message('data.maxWords');
  return (
    <div className="grid gap-7">
      <div className="grid gap-5 sm:grid-cols-2">
        <Field htmlFor={`${uid}-min`} label={t('minWords')} help={t('wordsHelp')} error={minError}>
          <Input id={`${uid}-min`} inputMode="numeric" autoComplete="off" value={form.minWords} invalid={!!minError} onChange={(e) => update({ minWords: e.target.value }, ['data.minWords'])} />
        </Field>
        <Field htmlFor={`${uid}-max`} label={t('maxWords')} help={t('wordsHelp')} error={maxError}>
          <Input id={`${uid}-max`} inputMode="numeric" autoComplete="off" value={form.maxWords} invalid={!!maxError} onChange={(e) => update({ maxWords: e.target.value }, ['data.maxWords', 'data.minWords'])} />
        </Field>
      </div>
      <FeedbackField id={`${uid}-grader`} label={t('graderInfo')} ariaLabel={t('graderInfo')} value={form.graderInfoMd} error={message('data.graderInfoMd')} onChange={(graderInfoMd) => update({ graderInfoMd }, ['data.graderInfoMd'])} />
    </div>
  );
}

function DescriptionNote() {
  const t = useTranslations('quiz.bank.editor');
  return <p className="text-sm text-fg-muted">{t('descriptionNote')}</p>;
}
