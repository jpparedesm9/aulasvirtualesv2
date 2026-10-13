import { canEditSubmission, validateSubmission, windowState, wordCount, MAX_LINK_LENGTH } from './rules';
import type { AssignmentDto, SubmissionDto } from './types';

const T = Date.parse('2026-10-13T12:00:00Z');
const iso = (ms: number) => new Date(ms).toISOString();

const sub = (over: Partial<SubmissionDto> = {}): SubmissionDto => ({ id: 's1', userId: 'u1', text: 'hola', linkUrl: null, files: [], submittedAt: iso(T), updatedAt: iso(T),
  late: false, points: null, feedback: null, gradedAt: null, ...over });
const dto = (over: Partial<AssignmentDto> = {}): AssignmentDto => ({ itemId: 'i1', sectionId: 'sec', title: 'T', instructions: 'x', acceptFiles: true, acceptText: true, acceptLink: true,
  maxFiles: 2, maxFileBytes: 1000, maxWords: 5, openAt: null, dueAt: iso(T), cutoffAt: iso(T + 60_000), maxPoints: 10, window: 'OPEN', canGrade: false,
  submission: null, pendingToGrade: null, ...over });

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

describe('canEditSubmission', () => {
  it('permite editar con la ventana abierta o tardía y sin calificar', () => {
    expect(canEditSubmission(dto(), T)).toBe(true);
    expect(canEditSubmission(dto(), T + 1)).toBe(true);
  });
  it('falso si está calificada, cerrada, aún no abierta o quien mira edita el curso', () => {
    expect(canEditSubmission(dto({ submission: sub({ gradedAt: iso(T), points: 8 }) }), T)).toBe(false);
    expect(canEditSubmission(dto(), T + 60_001)).toBe(false);
    expect(canEditSubmission(dto({ openAt: iso(T + 5) }), T)).toBe(false);
    expect(canEditSubmission(dto({ canGrade: true }), T)).toBe(false);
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
