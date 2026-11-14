import { ApiError } from '@/lib/api/problem';
import { fieldErrorMessage, fieldProblems, quizErrorMessage } from './errors';

const t = (k: string, v?: Record<string, string | number>) => `t:${k}${v ? JSON.stringify(v) : ''}`;
const err = (status: number, code: string, problem: Record<string, unknown> = {}) => new ApiError(status, code, 'raw', {}, problem as never);

describe('quizErrorMessage', () => {
  it('traduce los códigos del cuestionario', () => {
    for (const code of ['QUIZ_NOT_OPEN', 'QUIZ_NO_ATTEMPTS_LEFT', 'QUIZ_PASSWORD', 'QUIZ_ATTEMPT_CLOSED', 'QUIZ_STALE_ANSWER', 'QUIZ_STRUCTURE_LOCKED', 'QUIZ_NOT_ENOUGH_QUESTIONS', 'QUIZ_REGRADE_INCOMPATIBLE']) {
      expect(quizErrorMessage(err(409, code), t)).toBe(`t:${code}`);
    }
  });
  it('y los del banco: solo lectura, archivo, cuota, permisos', () => {
    for (const code of ['COURSE_READ_ONLY', 'ASSET_INVALID', 'QUOTA_EXCEEDED', 'FORBIDDEN', 'NOT_FOUND', 'VALIDATION']) expect(quizErrorMessage(err(409, code), t)).toBe(`t:${code}`);
  });
  it('en el cuestionario, el 403 y el 404 hablan del cuestionario (no del banco)', () => {
    expect(quizErrorMessage(err(403, 'FORBIDDEN'), t, 'quiz')).toBe('t:quiz.FORBIDDEN');
    expect(quizErrorMessage(err(404, 'NOT_FOUND'), t, 'quiz')).toBe('t:quiz.NOT_FOUND');
    expect(quizErrorMessage(err(409, 'QUIZ_NOT_OPEN'), t, 'quiz')).toBe('t:QUIZ_NOT_OPEN');
  });
  it('el archivo de importación ilegible dice el motivo (uno desconocido cae en el genérico)', () => {
    expect(quizErrorMessage(err(422, 'IMPORT_FILE_INVALID', { reason: 'too-complex' }), t)).toBe('t:importFile.too-complex');
    expect(quizErrorMessage(err(422, 'IMPORT_FILE_INVALID', { reason: 'otro' }), t)).toBe('t:importFile.invalid');
  });
  it('la vista previa caducada es un CONFLICT con reason=expired', () => {
    expect(quizErrorMessage(err(409, 'CONFLICT', { reason: 'expired' }), t)).toBe('t:importExpired');
    expect(quizErrorMessage(err(409, 'CONFLICT'), t)).toBe('t:CONFLICT');
  });
  it('el tope de tamaño con y sin dato', () => {
    expect(quizErrorMessage(err(422, 'UPLOAD_TOO_LARGE', { maxBytes: 2_097_152 }), t)).toBe('t:UPLOAD_TOO_LARGE{"max":"2.0 MB"}');
    expect(quizErrorMessage(err(422, 'UPLOAD_TOO_LARGE'), t)).toBe('t:UPLOAD_TOO_LARGE_GENERIC');
  });
  it('demasiados intentos (freno de la clave o techo por IP): con la espera en segundos si llegó', () => {
    expect(quizErrorMessage(err(429, 'RATE_LIMITED', { retryAfterSeconds: 42 }), t, 'quiz')).toBe('t:RATE_LIMITED_WAIT{"seconds":42}');
    expect(quizErrorMessage(err(429, 'RATE_LIMITED'), t, 'quiz')).toBe('t:RATE_LIMITED');
    expect(quizErrorMessage(err(429, 'HTTP_429'), t)).toBe('t:RATE_LIMITED');
  });
  it('nunca muestra el texto crudo del backend', () => {
    expect(quizErrorMessage(err(500, 'WHATEVER'), t)).toBe('t:generic');
    expect(quizErrorMessage(new Error('x'), t)).toBe('t:generic');
  });
});

describe('fieldErrorMessage', () => {
  it('largo según el campo', () => {
    expect(fieldErrorMessage({ field: 'name', reason: 'length' }, t)).toBe('t:fields.lengthBetween{"max":255}');
    expect(fieldErrorMessage({ field: 'textMd', reason: 'length' }, t)).toBe('t:fields.lengthBetween{"max":20000}');
    expect(fieldErrorMessage({ field: 'generalFeedbackMd', reason: 'length' }, t)).toBe('t:fields.lengthMax{"max":5000}');
    expect(fieldErrorMessage({ field: 'data.options[2].feedbackMd', reason: 'length' }, t)).toBe('t:fields.lengthMax{"max":5000}');
    expect(fieldErrorMessage({ field: 'data.options[2].text', reason: 'length' }, t)).toBe('t:fields.lengthBetween{"max":1000}');
    expect(fieldErrorMessage({ field: 'name', reason: 'length' }, t, 'category')).toBe('t:fields.lengthBetween{"max":100}');
  });
  it('motivos en camelCase y kebab-case', () => {
    expect(fieldErrorMessage({ field: 'data.options', reason: 'needs-full-credit' }, t)).toBe('t:fields.needsFullCredit');
    expect(fieldErrorMessage({ field: 'data.answers', reason: 'needs-full-credit' }, t)).toBe('t:fields.needsFullCreditAnswer');
    expect(fieldErrorMessage({ field: 'data.options', reason: 'positive-sum' }, t)).toBe('t:fields.positiveSum');
    expect(fieldErrorMessage({ field: 'name', reason: 'taken' }, t, 'category')).toBe('t:fields.taken');
    expect(fieldErrorMessage({ field: 'category', reason: 'notEmpty' }, t, 'category')).toBe('t:fields.notEmpty');
    expect(fieldErrorMessage({ field: 'data.answers[0].value', reason: 'magnitude' }, t)).toBe('t:fields.magnitude');
    expect(fieldErrorMessage({ field: 'data.minWords', reason: 'above-max' }, t)).toBe('t:fields.aboveMax');
    expect(fieldErrorMessage({ field: 'data.correct', reason: 'required' }, t)).toBe('t:fields.correctRequired');
    expect(fieldErrorMessage({ field: 'data.options', reason: 'size' }, t)).toBe('t:fields.size.options');
    expect(fieldErrorMessage({ field: 'defaultPoints', reason: 'range' }, t)).toBe('t:fields.range.defaultPoints');
    expect(fieldErrorMessage({ field: 'data.options[0].fraction', reason: 'range' }, t)).toBe('t:fields.range.fraction');
    expect(fieldErrorMessage({ field: 'x', reason: 'algo-nuevo' }, t)).toBe('t:fields.invalid');
  });
  it('lee los errores de un 422', () => {
    expect(fieldProblems(err(422, 'VALIDATION', { errors: [{ field: 'name', reason: 'length' }, null] }))).toEqual([{ field: 'name', reason: 'length' }]);
    expect(fieldProblems(new Error('x'))).toEqual([]);
  });
});
