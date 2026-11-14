import type { MatchingPair, OrderingItem, QuestionData, QuestionDto, QuestionImage, QuestionInput, QuestionType } from './types';

/**
 * Modelo del editor de preguntas: el estado del formulario (textos tal cual se escriben), su validación con las mismas reglas que el servidor
 * (`BankService`, `QuestionDataValidator`; los errores usan sus mismas rutas de campo) y el `QuestionInput` que se envía.
 */

/** Puntuaciones de Moodle (100, 90, 83,33333 … 5, 0 y sus negativos), como fracción de −1 a 1 con hasta 7 decimales. */
const POSITIVE = [1, 0.9, 0.8333333, 0.8, 0.75, 0.7, 0.6666667, 0.6, 0.5, 0.4, 0.3333333, 0.3, 0.25, 0.2, 0.1666667, 0.1428571, 0.125, 0.1111111, 0.1, 0.05];
export const FRACTIONS: readonly number[] = [...POSITIVE, 0, ...POSITIVE.slice().reverse().map((f) => -f)];

export const LIMITS = { name: 255, textMd: 20_000, markdown: 5000, text: 1000, rows: 20, distractors: 10, words: 10_000, points: 100 } as const;
/** Tolerancia de la suma de positivas de MULTI_CHOICE (backend `SUM_TOLERANCE`): 1/6 × 6 = 1,0000002. */
const SUM_TOLERANCE = 0.00001;

export interface ChoiceRow { id: string; text: string; fraction: number; feedbackMd: string }
export interface AnswerRow { text: string; fraction: number; feedbackMd: string }
export interface NumericRow { value: string; tolerance: string; fraction: number; feedbackMd: string }

/** Todos los campos de todos los tipos: solo se envían los del tipo de la pregunta (que no cambia al editar). */
export interface QuestionForm {
  type: QuestionType; categoryId: string | null; name: string; textMd: string; images: QuestionImage[]; defaultPoints: string; generalFeedbackMd: string;
  options: ChoiceRow[]; shuffle: boolean;
  correct: boolean | null; feedbackTrueMd: string; feedbackFalseMd: string;
  answers: AnswerRow[]; caseSensitive: boolean; ignoreAccents: boolean;
  numeric: NumericRow[];
  pairs: MatchingPair[]; distractors: string[];
  items: OrderingItem[];
  minWords: string; maxWords: string; graderInfoMd: string;
}

/** Ruta del campo (la misma del 422 del servidor) → motivo. */
export type FormErrors = Record<string, string>;

/** Id corto y estable para una fila nueva, distinto de los de `taken` (la recalificación compara opciones, pares y elementos por id). */
export function newId(taken: Iterable<string> = []): string {
  const used = new Set(taken);
  for (;;) {
    const bytes = crypto.getRandomValues(new Uint8Array(6));
    const id = Array.from(bytes, (b) => (b % 36).toString(36)).join('');
    if (!used.has(id)) return id;
  }
}

export const newChoice = (taken: Iterable<string>, fraction = 0): ChoiceRow => ({ id: newId(taken), text: '', fraction, feedbackMd: '' });
export const newAnswer = (fraction = 0): AnswerRow => ({ text: '', fraction, feedbackMd: '' });
export const newNumeric = (fraction = 0): NumericRow => ({ value: '', tolerance: '', fraction, feedbackMd: '' });

export function emptyForm(type: QuestionType, categoryId: string | null): QuestionForm {
  const first = newChoice([], type === 'MULTI_CHOICE' ? 0.5 : 1);
  const pair = { id: newId(), prompt: '', answer: '' };
  const item = { id: newId(), text: '' };
  return {
    type, categoryId, name: '', textMd: '', images: [], defaultPoints: type === 'DESCRIPTION' ? '0' : '1', generalFeedbackMd: '',
    options: [first, newChoice([first.id], type === 'MULTI_CHOICE' ? 0.5 : 0)], shuffle: true,
    correct: null, feedbackTrueMd: '', feedbackFalseMd: '',
    answers: [newAnswer(1)], caseSensitive: false, ignoreAccents: false,
    numeric: [newNumeric(1)],
    pairs: [pair, { id: newId([pair.id]), prompt: '', answer: '' }], distractors: [],
    items: [item, { id: newId([item.id]), text: '' }],
    minWords: '', maxWords: '', graderInfoMd: '',
  };
}

const str = (n: number | null | undefined) => (n === null || n === undefined ? '' : String(n));

/** El formulario de una pregunta guardada: conserva los ids de sus filas. */
export function formFrom(q: QuestionDto): QuestionForm {
  const f = { ...emptyForm(q.type, q.categoryId), name: q.name, textMd: q.textMd, images: q.images, defaultPoints: str(q.defaultPoints), generalFeedbackMd: q.generalFeedbackMd ?? '' };
  const d = q.data;
  switch (d.type) {
    case 'choice': return { ...f, options: d.options.map((o) => ({ ...o, feedbackMd: o.feedbackMd ?? '' })), shuffle: d.shuffle };
    case 'trueFalse': return { ...f, correct: d.correct, feedbackTrueMd: d.feedbackTrueMd ?? '', feedbackFalseMd: d.feedbackFalseMd ?? '' };
    case 'shortAnswer': return { ...f, answers: d.answers.map((a) => ({ ...a, feedbackMd: a.feedbackMd ?? '' })), caseSensitive: d.caseSensitive, ignoreAccents: d.ignoreAccents };
    case 'numerical': return { ...f, numeric: d.answers.map((a) => ({ value: str(a.value), tolerance: str(a.tolerance), fraction: a.fraction, feedbackMd: a.feedbackMd ?? '' })) };
    case 'matching': return { ...f, pairs: d.pairs, distractors: d.distractors ?? [] };
    case 'ordering': return { ...f, items: d.items };
    case 'essay': return { ...f, minWords: str(d.minWords), maxWords: str(d.maxWords), graderInfoMd: d.graderInfoMd ?? '' };
    case 'description': return f;
  }
}

/** Número escrito con coma o punto decimal; `null` si no es un número. */
export function parseNumber(raw: string): number | null {
  const s = raw.trim().replace(',', '.');
  return /^-?\d+(\.\d+)?$/.test(s) ? Number(s) : null;
}
const parseWhole = (raw: string): number | null => (/^\d+$/.test(raw.trim()) ? Number(raw.trim()) : null);
const parsePoints = (raw: string): number | null => (/^\d+([.,]\d{1,2})?$/.test(raw.trim()) ? parseNumber(raw) : null);

const blank = (s: string) => s.trim().length === 0;
const tooLong = (s: string, max: number) => s.trim().length > max;
const mdOrNull = (s: string) => (blank(s) ? null : s.trim());
const isFull = (f: number) => Math.abs(f - 1) < 1e-9;

/** Mismas reglas que el servidor, con sus rutas de campo. */
export function validateForm(f: QuestionForm): FormErrors {
  const e: FormErrors = {};
  const text = (path: string, value: string, max: number = LIMITS.text) => { if (blank(value) || tooLong(value, max)) e[path] = 'length'; };
  const md = (path: string, value: string) => { if (tooLong(value, LIMITS.markdown)) e[path] = 'length'; };
  text('name', f.name, LIMITS.name);
  text('textMd', f.textMd, LIMITS.textMd);
  md('generalFeedbackMd', f.generalFeedbackMd);
  if (f.type !== 'DESCRIPTION') {
    const points = parsePoints(f.defaultPoints);
    if (points === null || points <= 0 || points > LIMITS.points) e.defaultPoints = 'range';
  }
  switch (f.type) {
    case 'SINGLE_CHOICE':
    case 'MULTI_CHOICE': {
      f.options.forEach((o, i) => { text(`data.options[${i}].text`, o.text); md(`data.options[${i}].feedbackMd`, o.feedbackMd); });
      const positives = f.options.reduce((sum, o) => sum + Math.max(0, o.fraction), 0);
      if (f.type === 'SINGLE_CHOICE' && !f.options.some((o) => isFull(o.fraction))) e['data.options'] = 'needs-full-credit';
      if (f.type === 'MULTI_CHOICE' && Math.abs(positives - 1) > SUM_TOLERANCE) e['data.options'] = 'positive-sum';
      break;
    }
    case 'TRUE_FALSE':
      if (f.correct === null) e['data.correct'] = 'required';
      md('data.feedbackTrueMd', f.feedbackTrueMd);
      md('data.feedbackFalseMd', f.feedbackFalseMd);
      break;
    case 'SHORT_ANSWER':
      f.answers.forEach((a, i) => { text(`data.answers[${i}].text`, a.text); md(`data.answers[${i}].feedbackMd`, a.feedbackMd); });
      if (!f.answers.some((a) => isFull(a.fraction))) e['data.answers'] = 'needs-full-credit';
      break;
    case 'NUMERICAL':
      f.numeric.forEach((a, i) => {
        if (blank(a.value)) e[`data.answers[${i}].value`] = 'required';
        else if (parseNumber(a.value) === null) e[`data.answers[${i}].value`] = 'invalid';
        const tolerance = blank(a.tolerance) ? 0 : parseNumber(a.tolerance);
        if (tolerance === null) e[`data.answers[${i}].tolerance`] = 'invalid';
        else if (tolerance < 0) e[`data.answers[${i}].tolerance`] = 'negative';
        md(`data.answers[${i}].feedbackMd`, a.feedbackMd);
      });
      if (!f.numeric.some((a) => isFull(a.fraction))) e['data.answers'] = 'needs-full-credit';
      break;
    case 'MATCHING':
      f.pairs.forEach((p, i) => { text(`data.pairs[${i}].prompt`, p.prompt); text(`data.pairs[${i}].answer`, p.answer); });
      f.distractors.forEach((d, i) => text(`data.distractors[${i}]`, d));
      break;
    case 'ORDERING':
      f.items.forEach((item, i) => text(`data.items[${i}].text`, item.text));
      break;
    case 'ESSAY': {
      const min = blank(f.minWords) ? null : parseWhole(f.minWords);
      const max = blank(f.maxWords) ? null : parseWhole(f.maxWords);
      if (!blank(f.minWords) && (min === null || min < 1 || min > LIMITS.words)) e['data.minWords'] = 'range';
      if (!blank(f.maxWords) && (max === null || max < 1 || max > LIMITS.words)) e['data.maxWords'] = 'range';
      if (!e['data.minWords'] && !e['data.maxWords'] && min !== null && max !== null && min > max) e['data.minWords'] = 'above-max';
      md('data.graderInfoMd', f.graderInfoMd);
      break;
    }
    case 'DESCRIPTION':
      break;
  }
  return e;
}

/** El `data` del tipo, con TODOS sus booleanos (sin ellos el servidor responde 422 `data/invalid`). Llamar tras `validateForm` sin errores. */
function dataOf(f: QuestionForm): QuestionData {
  switch (f.type) {
    case 'SINGLE_CHOICE':
    case 'MULTI_CHOICE':
      return { type: 'choice', shuffle: f.shuffle, options: f.options.map((o) => ({ id: o.id, text: o.text.trim(), fraction: o.fraction, feedbackMd: mdOrNull(o.feedbackMd) })) };
    case 'TRUE_FALSE':
      return { type: 'trueFalse', correct: f.correct!, feedbackTrueMd: mdOrNull(f.feedbackTrueMd), feedbackFalseMd: mdOrNull(f.feedbackFalseMd) };
    case 'SHORT_ANSWER':
      return { type: 'shortAnswer', answers: f.answers.map((a) => ({ text: a.text.trim(), fraction: a.fraction, feedbackMd: mdOrNull(a.feedbackMd) })), caseSensitive: f.caseSensitive, ignoreAccents: f.ignoreAccents };
    case 'NUMERICAL':
      return { type: 'numerical', answers: f.numeric.map((a) => ({ value: parseNumber(a.value)!, tolerance: blank(a.tolerance) ? null : parseNumber(a.tolerance), fraction: a.fraction, feedbackMd: mdOrNull(a.feedbackMd) })) };
    case 'MATCHING':
      return { type: 'matching', pairs: f.pairs.map((p) => ({ id: p.id, prompt: p.prompt.trim(), answer: p.answer.trim() })), distractors: f.distractors.map((d) => d.trim()) };
    case 'ORDERING':
      return { type: 'ordering', items: f.items.map((i) => ({ id: i.id, text: i.text.trim() })) };
    case 'ESSAY':
      return { type: 'essay', minWords: blank(f.minWords) ? null : parseWhole(f.minWords), maxWords: blank(f.maxWords) ? null : parseWhole(f.maxWords), graderInfoMd: mdOrNull(f.graderInfoMd) };
    case 'DESCRIPTION':
      return { type: 'description' };
  }
}

export function toInput(f: QuestionForm): QuestionInput {
  return {
    type: f.type, categoryId: f.categoryId, name: f.name.trim(), textMd: f.textMd.trim(), images: f.images.map((i) => i.assetId),
    defaultPoints: f.type === 'DESCRIPTION' ? 0 : parsePoints(f.defaultPoints), generalFeedbackMd: mdOrNull(f.generalFeedbackMd), data: dataOf(f),
  };
}
