import { canEditSubmission, isHttpsUrl, nextBoundary, normalizePoints, validateSubmission, windowState, wordCount, MAX_LINK_LENGTH } from './rules';
import type { AssignmentDto, SubmissionDto } from './types';

const T = Date.parse('2026-10-13T12:00:00Z');
const iso = (ms: number) => new Date(ms).toISOString();

const sub = (over: Partial<SubmissionDto> = {}): SubmissionDto => ({ id: 's1', userId: 'u1', text: 'hola', linkUrl: null, files: [], submittedAt: iso(T), updatedAt: iso(T),
  late: false, points: null, feedback: null, gradedAt: null, ...over });
const dto = (over: Partial<AssignmentDto> = {}): AssignmentDto => ({ itemId: 'i1', sectionId: 'sec', title: 'T', instructions: 'x', acceptFiles: true, acceptText: true, acceptLink: true,
  maxFiles: 2, maxFileBytes: 1000, maxWords: 5, openAt: null, dueAt: iso(T), cutoffAt: iso(T + 60_000), maxPoints: 10, window: 'OPEN', canEdit: false, canGrade: false,
  submission: null, pendingToGrade: null, readOnly: false, ...over });

describe('windowState (mismas fronteras que el backend)', () => {
  const a = dto({ openAt: iso(T - 60_000) });
  it('antes de openAt no está abierta; openAt exacto sí', () => {
    expect(windowState(T - 60_001, a)).toBe('NOT_OPEN');
    expect(windowState(T - 60_000, a)).toBe('OPEN');
  });
  it('due exacto = open, +1 ms = late', () => {
    expect(windowState(T, a)).toBe('OPEN');
    expect(windowState(T + 1, a)).toBe('LATE');
  });
  it('cutoff exacto = late, +1 ms = closed', () => {
    expect(windowState(T + 60_000, a)).toBe('LATE');
    expect(windowState(T + 60_001, a)).toBe('CLOSED');
  });
  it('sin fechas siempre está abierta; acepta Date', () => {
    expect(windowState(new Date(T), dto({ openAt: null, dueAt: null, cutoffAt: null }))).toBe('OPEN');
  });
});

describe('canEditSubmission (manda la ventana del servidor)', () => {
  it('permite editar con la ventana abierta o tardía y sin calificar', () => {
    expect(canEditSubmission(dto())).toBe(true);
    expect(canEditSubmission(dto({ window: 'LATE' }))).toBe(true);
  });
  it('falso si está calificada, cerrada, aún no abierta o quien mira edita el curso', () => {
    expect(canEditSubmission(dto({ submission: sub({ gradedAt: iso(T), points: 8 }) }))).toBe(false);
    expect(canEditSubmission(dto({ window: 'CLOSED' }))).toBe(false);
    expect(canEditSubmission(dto({ openAt: iso(T + 5), window: 'NOT_OPEN' }))).toBe(false);
    expect(canEditSubmission(dto({ canGrade: true }))).toBe(false);
    expect(canEditSubmission(dto({ canEdit: true }))).toBe(false);
  });
  it('falso en un curso de solo lectura aunque la ventana esté abierta', () => {
    expect(canEditSubmission(dto({ readOnly: true }))).toBe(false);
    expect(canEditSubmission(dto({ readOnly: true, window: 'LATE', submission: sub({}) }))).toBe(false);
  });
  it('no depende del reloj local: fechas ya pasadas con ventana OPEN siguen siendo editables', () => {
    expect(canEditSubmission(dto({ window: 'OPEN', dueAt: iso(T - 10), cutoffAt: iso(T - 5) }))).toBe(true);
  });
});

describe('nextBoundary', () => {
  it('devuelve la primera frontera posterior o null', () => {
    const d = dto({ openAt: iso(T - 100), dueAt: iso(T), cutoffAt: iso(T + 60_000) });
    expect(nextBoundary(d, T - 200)).toBe(T - 100);
    expect(nextBoundary(d, T - 100)).toBe(T);
    expect(nextBoundary(d, T)).toBe(T + 60_000);
    expect(nextBoundary(d, T + 60_000)).toBeNull();
    expect(nextBoundary(dto({ openAt: null, dueAt: null, cutoffAt: null }), 0)).toBeNull();
  });
});

describe('normalizePoints', () => {
  it('acepta coma o punto y hasta dos decimales', () => {
    expect(normalizePoints('7,5')).toBe(7.5);
    expect(normalizePoints(' 8.25 ')).toBe(8.25);
    expect(normalizePoints('0')).toBe(0);
    expect(normalizePoints(9)).toBe(9);
    expect(normalizePoints(9.5)).toBe(9.5);
  });
  it('rechaza vacío, negativos, más de dos decimales, no finitos y texto', () => {
    for (const v of ['', ' ', '-1', '1.234', '1,2,3', 'abc', '1e3', NaN, Infinity, -2, 1.234]) expect(normalizePoints(v)).toBeNull();
  });
});

describe('wordCount', () => {
  it('cuenta palabras separadas por espacio en blanco', () => { expect(wordCount('  uno dos\ttres\ncuatro ')).toBe(4); });
  it('vacío o solo separadores es 0', () => { expect(wordCount('')).toBe(0); expect(wordCount(' \n\t ')).toBe(0); expect(wordCount(null)).toBe(0); });
  it('separadores Unicode (NBSP, U+2003, U+3000) como en el backend', () => { expect(wordCount('a b c　d')).toBe(4); });
});

describe('validateSubmission', () => {
  const ok = { text: 'una dos', linkUrl: '', files: [] as { contentType: string; sizeBytes?: number }[] };
  it('válida devuelve null', () => { expect(validateSubmission(dto(), ok)).toBeNull(); });
  it('empty: sin texto, enlace ni archivos', () => {
    expect(validateSubmission(dto(), { text: '  ', linkUrl: ' ', files: [] })).toBe('empty');
  });
  it('tooManyWords sobre el tope; sin tope no limita', () => {
    expect(validateSubmission(dto(), { ...ok, text: 'a b c d e f' })).toBe('tooManyWords');
    expect(validateSubmission(dto({ maxWords: null }), { ...ok, text: 'a b c d e f' })).toBeNull();
  });
  it('tooManyFiles sobre maxFiles', () => {
    const f = { contentType: 'application/pdf' };
    expect(validateSubmission(dto(), { ...ok, files: [f, f, f] })).toBe('tooManyFiles');
  });
  it('typeNotAllowed para SVG y vídeo', () => {
    expect(validateSubmission(dto(), { ...ok, files: [{ contentType: 'image/svg+xml' }] })).toBe('typeNotAllowed');
    expect(validateSubmission(dto(), { ...ok, files: [{ contentType: 'video/mp4' }] })).toBe('typeNotAllowed');
    expect(validateSubmission(dto(), { ...ok, files: [{ contentType: 'application/pdf' }] })).toBeNull();
  });
  it('linkNotHttps para http, otros esquemas, sin host, credenciales o demasiado largo', () => {
    for (const l of ['http://a.com', 'javascript:alert(1)', 'ftp://a.com', 'https://', 'https://u:p@a.com', 'no es url', `https://a.com/${'x'.repeat(MAX_LINK_LENGTH)}`]) {
      expect(validateSubmission(dto(), { ...ok, linkUrl: l })).toBe('linkNotHttps');
    }
    expect(validateSubmission(dto(), { ...ok, linkUrl: ' https://a.com/x ' })).toBeNull();
  });
  it('fileTooLarge sobre maxFileBytes', () => {
    expect(validateSubmission(dto(), { ...ok, files: [{ contentType: 'application/pdf', sizeBytes: 1001 }] })).toBe('fileTooLarge');
  });
  it('ignora lo que la tarea no acepta al decidir si está vacía', () => {
    expect(validateSubmission(dto({ acceptText: false, acceptLink: false }), { text: 'hola', linkUrl: '', files: [] })).toBe('empty');
  });
});

describe('isHttpsUrl', () => {
  it('solo https navegable', () => {
    expect(isHttpsUrl('https://a.com/x')).toBe(true);
    for (const u of ['http://a.com', 'javascript:alert(1)', 'data:text/html,hi', 'no es url', '', null, undefined]) expect(isHttpsUrl(u)).toBe(false);
  });
});
