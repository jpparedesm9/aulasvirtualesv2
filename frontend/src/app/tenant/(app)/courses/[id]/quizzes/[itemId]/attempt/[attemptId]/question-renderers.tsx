'use client';
import { ArrowDown, ArrowUp } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { Button, Input, Textarea } from '@/components/ui';
import { inputClassName } from '@/components/ui/input';
import type { AttemptDto, AttemptOption, AttemptQuestion, QuestionImage, QuizResponse } from '@/lib/quiz/types';
import { cn } from '@/lib/utils/cn';

/**
 * Cómo se responde cada tipo de pregunta (spec frente E entrega 2 §10, «Pantalla del intento»). Todo con controles nativos: radios y
 * casillas en un `fieldset` con leyenda, un `select` por enunciado al emparejar y «Subir»/«Bajar» al ordenar (sin arrastrar), así que se
 * usa solo con teclado y con lector de pantalla. Cada cambio produce la `Response` del backend con las claves del intento.
 */

export interface QuestionInputProps {
  question: AttemptQuestion;
  /** «Pregunta 3»: se antepone (oculto) a la leyenda para que el grupo diga a qué pregunta responde. */
  label: string;
  response: QuizResponse | null;
  onChange: (response: QuizResponse | null) => void;
  disabled?: boolean;
}

/** El número que ve el estudiante de cada pregunta (por posición), en el orden de las páginas; las descripciones no se numeran. */
export function questionNumbers({ pages, questions }: Pick<AttemptDto, 'pages' | 'questions'>): Map<number, number> {
  const type = new Map(questions.map((q) => [q.position, q.type]));
  const out = new Map<number, number>();
  for (const position of pages.flat()) if (type.get(position) !== 'DESCRIPTION') out.set(position, out.size + 1);
  return out;
}

/** Las imágenes de la pregunta, tras el enunciado (URL firmada de 10 minutos: `next/image` no aporta nada). */
export function QuestionImages({ images }: { images: QuestionImage[] }) {
  const t = useTranslations('quiz.attempt');
  const ready = images.filter((i) => i.url);
  if (ready.length === 0) return null;
  return (
    <div className="flex flex-wrap gap-4">
      {ready.map((img, i) => <img key={img.assetId} src={img.url!} alt={t('imageAlt', { n: i + 1 })} loading="lazy" className="h-auto max-h-96 max-w-full rounded-md border border-border-subtle object-contain" />)}
    </div>
  );
}

/** ¿Cuenta como respondida? Emparejar, solo con todos los enunciados elegidos. */
export function isAnswered(question: AttemptQuestion, response: QuizResponse | null | undefined): boolean {
  if (!response) return false;
  switch (response.type) {
    case 'chosen': return response.optionIds.length > 0;
    case 'text': return response.value.trim() !== '';
    case 'matched': return (question.options ?? []).every((p) => response.pairIdToAnswer[p.id]);
    default: return true;
  }
}

export function QuestionInput(props: QuestionInputProps) {
  switch (props.question.type) {
    case 'SINGLE_CHOICE': return <SingleChoice {...props} />;
    case 'MULTI_CHOICE': return <MultiChoice {...props} />;
    case 'TRUE_FALSE': return <TrueFalse {...props} />;
    case 'SHORT_ANSWER': return <TextAnswer {...props} />;
    case 'NUMERICAL': return <TextAnswer {...props} numeric />;
    case 'MATCHING': return <Matching {...props} />;
    case 'ORDERING': return <Ordering {...props} />;
    case 'ESSAY': return <Essay {...props} />;
    default: return null;
  }
}

const OPTION_ROW = 'flex cursor-pointer items-start gap-4 rounded-lg border border-border-subtle bg-bg-surface px-5 py-4 text-sm text-fg-primary transition-colors duration-150 hover:border-border-default has-[:checked]:border-accent has-[:checked]:bg-accent-soft has-[:disabled]:cursor-not-allowed has-[:disabled]:opacity-70';
const NATIVE = 'mt-0.5 size-5 shrink-0 accent-accent focus-visible:focus-ring disabled:cursor-not-allowed';

function Group({ label, legend, children, footer }: { label: string; legend: string; children: ReactNode; footer?: ReactNode }) {
  return (
    <fieldset className="grid gap-3">
      <legend className="mb-3 text-sm font-medium text-fg-muted"><span className="sr-only">{label}. </span>{legend}</legend>
      {children}
      {footer}
    </fieldset>
  );
}

function OptionRow({ type, name, checked, disabled, onChange, children }: { type: 'radio' | 'checkbox'; name: string; checked: boolean; disabled?: boolean; onChange: () => void; children: ReactNode }) {
  return (
    <label className={OPTION_ROW}>
      <input type={type} name={name} checked={checked} disabled={disabled} onChange={onChange} className={NATIVE} />
      <span className="min-w-0 break-words">{children}</span>
    </label>
  );
}

function ClearChoice({ visible, disabled, onClear }: { visible: boolean; disabled?: boolean; onClear: () => void }) {
  const t = useTranslations('quiz.attempt.input');
  return visible && !disabled ? <div><Button variant="ghost" size="sm" onClick={onClear}>{t('clear')}</Button></div> : null;
}

function SingleChoice({ question, label, response, onChange, disabled }: QuestionInputProps) {
  const t = useTranslations('quiz.attempt.input');
  const name = useId();
  const chosen = response?.type === 'chosen' ? response.optionIds[0] : undefined;
  return (
    <Group label={label} legend={t('chooseOne')} footer={<ClearChoice visible={chosen !== undefined} disabled={disabled} onClear={() => onChange(null)} />}>
      {(question.options ?? []).map((o) => (
        <OptionRow key={o.id} type="radio" name={name} checked={chosen === o.id} disabled={disabled} onChange={() => onChange({ type: 'chosen', optionIds: [o.id] })}>{o.text}</OptionRow>
      ))}
    </Group>
  );
}

function MultiChoice({ question, label, response, onChange, disabled }: QuestionInputProps) {
  const t = useTranslations('quiz.attempt.input');
  const name = useId();
  const options = question.options ?? [];
  const chosen = new Set(response?.type === 'chosen' ? response.optionIds : []);
  const toggle = (id: string) => {
    const next = new Set(chosen);
    if (next.has(id)) next.delete(id); else next.add(id);
    // En el orden en que se ven, para que la misma elección produzca siempre la misma respuesta.
    const ids = options.map((o) => o.id).filter((x) => next.has(x));
    onChange(ids.length ? { type: 'chosen', optionIds: ids } : null);
  };
  return (
    <Group label={label} legend={t('chooseMany')}>
      {options.map((o) => (
        <OptionRow key={o.id} type="checkbox" name={name} checked={chosen.has(o.id)} disabled={disabled} onChange={() => toggle(o.id)}>{o.text}</OptionRow>
      ))}
    </Group>
  );
}

function TrueFalse({ label, response, onChange, disabled }: QuestionInputProps) {
  const t = useTranslations('quiz.attempt.input');
  const name = useId();
  const value = response?.type === 'bool' ? response.value : undefined;
  return (
    <Group label={label} legend={t('chooseOne')} footer={<ClearChoice visible={value !== undefined} disabled={disabled} onClear={() => onChange(null)} />}>
      {[true, false].map((v) => (
        <OptionRow key={String(v)} type="radio" name={name} checked={value === v} disabled={disabled} onChange={() => onChange({ type: 'bool', value: v })}>{t(v ? 'true' : 'false')}</OptionRow>
      ))}
    </Group>
  );
}

const textOf = (r: QuizResponse | null) => (r?.type === 'text' ? r.value : '');
const asText = (value: string): QuizResponse | null => (value.trim() === '' ? null : { type: 'text', value });

/** Respuesta corta y numérica. La numérica abre el teclado decimal y avisa que la coma es el separador decimal (el servidor lee «1,000» como 1). */
/**
 * «Tu respuesta» se repite en cada pregunta: el nombre accesible lleva delante la pregunta («Pregunta 3 Tu respuesta») para que cada campo
 * se distinga en la lista de controles del lector de pantalla.
 */
function AnswerLabel({ id, label }: { id: string; label: string }) {
  const t = useTranslations('quiz.attempt.input');
  return (
    <>
      <span id={`${id}-q`} className="sr-only">{label}</span>
      <label id={`${id}-l`} htmlFor={id} className="text-sm font-medium text-fg-primary">{t('answer')}</label>
    </>
  );
}

function TextAnswer({ label, response, onChange, disabled, numeric = false }: QuestionInputProps & { numeric?: boolean }) {
  const t = useTranslations('quiz.attempt.input');
  const id = useId();
  return (
    <div className="grid gap-2 sm:max-w-md">
      <AnswerLabel id={id} label={label} />
      <Input id={id} aria-labelledby={`${id}-q ${id}-l`} value={textOf(response)} disabled={disabled} autoComplete="off" spellCheck={!numeric} maxLength={1000}
        inputMode={numeric ? 'decimal' : undefined} aria-describedby={numeric ? `${id}-hint` : undefined}
        onChange={(e) => onChange(asText(e.target.value))} />
      {numeric ? <p id={`${id}-hint`} className="text-xs text-fg-muted">{t('decimalHint')}</p> : null}
    </div>
  );
}

function Matching({ question, label, response, onChange, disabled }: QuestionInputProps) {
  const t = useTranslations('quiz.attempt.input');
  const id = useId();
  const chosen = response?.type === 'matched' ? response.pairIdToAnswer : {};
  const pick = (promptId: string, answerId: string) => {
    const next = { ...chosen };
    if (answerId) next[promptId] = answerId; else delete next[promptId];
    onChange(Object.keys(next).length ? { type: 'matched', pairIdToAnswer: next } : null);
  };
  return (
    <Group label={label} legend={t('matchLegend')}>
      {(question.options ?? []).map((p, i) => (
        <div key={p.id} className="grid gap-2 sm:grid-cols-[minmax(0,1fr)_minmax(0,1fr)] sm:items-center sm:gap-5">
          <label htmlFor={`${id}-${i}`} className="break-words text-sm text-fg-primary">{p.text}</label>
          <select id={`${id}-${i}`} value={chosen[p.id] ?? ''} disabled={disabled} className={cn(inputClassName, 'pr-5')} onChange={(e) => pick(p.id, e.target.value)}>
            <option value="">{t('matchChoose')}</option>
            {(question.answers ?? []).map((a) => <option key={a.id} value={a.id}>{a.text}</option>)}
          </select>
        </div>
      ))}
    </Group>
  );
}

/** El orden que se ve: el guardado o, sin respuesta, el barajado del intento. */
function currentOrder(items: AttemptOption[], response: QuizResponse | null): AttemptOption[] {
  if (response?.type !== 'ordered') return items;
  const byId = new Map(items.map((i) => [i.id, i]));
  const ordered = response.itemIds.map((id) => byId.get(id)).filter((i): i is AttemptOption => Boolean(i));
  return [...ordered, ...items.filter((i) => !response.itemIds.includes(i.id))];
}

function Ordering({ question, label, response, onChange, disabled }: QuestionInputProps) {
  const t = useTranslations('quiz.attempt.input');
  const id = useId();
  const items = currentOrder(question.options ?? [], response);
  const [announcement, setAnnouncement] = useState('');
  const buttons = useRef(new Map<string, HTMLButtonElement>());
  const focusAfterMove = useRef<string | null>(null);
  // Al mover, React reubica los nodos y el botón pulsado puede perder el foco (o quedar desactivado en un extremo): se devuelve aquí.
  useEffect(() => {
    if (!focusAfterMove.current) return;
    buttons.current.get(focusAfterMove.current)?.focus();
    focusAfterMove.current = null;
  });
  const move = (from: number, dir: -1 | 1) => {
    const to = from + dir;
    const next = [...items];
    const [item] = next.splice(from, 1);
    next.splice(to, 0, item!);
    // El foco sigue al elemento, en el mismo botón salvo que haya llegado al extremo (entonces, en el otro).
    const edge = dir === -1 ? to === 0 : to === next.length - 1;
    focusAfterMove.current = `${item!.id}:${(dir === -1) !== edge ? 'up' : 'down'}`;
    setAnnouncement(t('moved', { item: item!.text, position: to + 1, total: next.length }));
    onChange({ type: 'ordered', itemIds: next.map((i) => i.id) });
  };
  const ref = (key: string) => (el: HTMLButtonElement | null) => { if (el) buttons.current.set(key, el); else buttons.current.delete(key); };
  const icon = 'size-icon-sm';
  return (
    <div className="grid gap-3">
      <p id={`${id}-label`} className="text-sm font-medium text-fg-muted"><span className="sr-only">{label}. </span>{t('orderLegend')}</p>
      <p id={`${id}-help`} className="text-xs text-fg-muted">{t('orderHelp')}</p>
      <ol aria-labelledby={`${id}-label`} aria-describedby={`${id}-help`} className="grid gap-3">
        {items.map((item, i) => (
          <li key={item.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-lg border border-border-subtle bg-bg-surface px-5 py-3 text-sm text-fg-primary">
            <span aria-hidden className="w-6 shrink-0 font-semibold tabular-nums text-fg-muted">{i + 1}.</span>
            <span className="min-w-0 flex-1 break-words">{item.text}</span>
            <span className="ml-auto flex gap-2">
              {/* El nombre accesible contiene el texto visible («Subir» ⊂ «Subir «Uno»»): WCAG 2.5.3. */}
              <Button ref={ref(`${item.id}:up`)} variant="secondary" size="sm" disabled={disabled || i === 0} aria-label={t('moveUp', { item: item.text })}
                leading={<ArrowUp className={icon} strokeWidth={1.75} aria-hidden />} onClick={() => move(i, -1)}>{t('up')}</Button>
              <Button ref={ref(`${item.id}:down`)} variant="secondary" size="sm" disabled={disabled || i === items.length - 1} aria-label={t('moveDown', { item: item.text })}
                leading={<ArrowDown className={icon} strokeWidth={1.75} aria-hidden />} onClick={() => move(i, 1)}>{t('down')}</Button>
            </span>
          </li>
        ))}
      </ol>
      <p role="status" className="sr-only">{announcement}</p>
    </div>
  );
}

const countWords = (s: string) => (s.trim() ? s.trim().split(/\s+/u).length : 0);

function Essay({ question, label, response, onChange, disabled }: QuestionInputProps) {
  const t = useTranslations('quiz.attempt.input');
  const id = useId();
  const value = textOf(response);
  const { minWords: min, maxWords: max } = question;
  const limits = min != null && max != null ? t('wordsBetween', { min, max }) : min != null ? t('wordsMin', { min }) : max != null ? t('wordsMax', { max }) : null;
  const words = countWords(value);
  const outside = (min != null && words > 0 && words < min) || (max != null && words > max);
  return (
    <div className="grid gap-2">
      <AnswerLabel id={id} label={label} />
      {limits ? <p id={`${id}-limits`} className="text-xs text-fg-muted">{limits}</p> : null}
      <Textarea id={id} aria-labelledby={`${id}-q ${id}-l`} rows={8} value={value} disabled={disabled} maxLength={100_000} aria-describedby={limits ? `${id}-limits` : undefined} onChange={(e) => onChange(asText(e.target.value))} />
      <p className={cn('text-xs tabular-nums', outside ? 'font-medium text-status-warning-fg' : 'text-fg-muted')}>{t('words', { count: words })}</p>
    </div>
  );
}
