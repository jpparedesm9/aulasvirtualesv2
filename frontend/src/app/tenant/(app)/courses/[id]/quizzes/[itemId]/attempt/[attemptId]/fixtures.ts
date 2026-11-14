import type { AttemptDto, AttemptQuestion } from '@/lib/quiz/types';

/** Datos de un intento para las pruebas (solo pruebas). Las claves (`o1`, `p1`, `a1`…) imitan las claves opacas del intento. */

export const SERVER_NOW = '2030-05-10T15:00:00.000Z';

export const q = (over: Partial<AttemptQuestion> = {}): AttemptQuestion => ({
  position: 1, page: 0, type: 'SINGLE_CHOICE', textMd: '¿Cuál es la **capital** de Ecuador?', images: [], pointsMax: 2, seq: 0, flagged: false,
  options: [{ id: 'o1', text: 'Quito' }, { id: 'o2', text: 'Guayaquil' }, { id: 'o3', text: 'Cuenca' }], ...over,
});

export const multi = (over: Partial<AttemptQuestion> = {}) => q({ type: 'MULTI_CHOICE', textMd: 'Elige los números primos.', options: [{ id: 'o1', text: 'Dos' }, { id: 'o2', text: 'Tres' }, { id: 'o3', text: 'Cuatro' }], ...over });
export const trueFalse = (over: Partial<AttemptQuestion> = {}) => q({ type: 'TRUE_FALSE', textMd: 'El agua hierve a 100 °C al nivel del mar.', options: undefined, ...over });
export const shortAnswer = (over: Partial<AttemptQuestion> = {}) => q({ type: 'SHORT_ANSWER', textMd: 'Escribe la capital de Perú.', options: undefined, ...over });
export const numerical = (over: Partial<AttemptQuestion> = {}) => q({ type: 'NUMERICAL', textMd: '¿Cuánto es 7 / 2?', options: undefined, ...over });
export const matching = (over: Partial<AttemptQuestion> = {}) => q({
  type: 'MATCHING', textMd: 'Empareja cada fruta con su color.',
  options: [{ id: 'p1', text: 'Plátano' }, { id: 'p2', text: 'Fresa' }],
  answers: [{ id: 'a1', text: 'Amarillo' }, { id: 'a2', text: 'Rojo' }, { id: 'a3', text: 'Azul' }], ...over,
});
export const ordering = (over: Partial<AttemptQuestion> = {}) => q({
  type: 'ORDERING', textMd: 'Ordena de menor a mayor.', options: [{ id: 'i1', text: 'Uno' }, { id: 'i2', text: 'Dos' }, { id: 'i3', text: 'Tres' }], ...over,
});
export const essay = (over: Partial<AttemptQuestion> = {}) => q({ type: 'ESSAY', textMd: 'Explica la fotosíntesis.', options: undefined, minWords: 2, maxWords: 10, ...over });
export const description = (over: Partial<AttemptQuestion> = {}) => q({ type: 'DESCRIPTION', textMd: 'Lee el texto antes de responder.', options: undefined, pointsMax: 0, ...over });

export const attempt = (over: Partial<AttemptDto> = {}): AttemptDto => ({
  id: 'at1', number: 1, state: 'IN_PROGRESS', preview: false, startedAt: '2030-05-10T14:30:00.000Z', deadlineAt: null, submittedAt: null, serverNow: SERVER_NOW,
  pages: [[1]], questions: [q()], ...over,
});
