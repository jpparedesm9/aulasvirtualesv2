import type { BankCategory, QuestionDto, QuestionSummary } from '@/lib/quiz/types';

/** Datos y un `fetch` simulado para las pruebas del banco (solo pruebas). */

export const problem = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify({ status, ...body }), { status, headers: { 'content-type': 'application/problem+json' } });

export const category = (over: Partial<BankCategory> = {}): BankCategory => ({ id: 'k1', name: 'General', position: 0, questionCount: 2, ...over });

export const summary = (over: Partial<QuestionSummary> = {}): QuestionSummary => ({
  id: 'q1', categoryId: 'k1', type: 'SINGLE_CHOICE', name: 'Capital de Ecuador', defaultPoints: 1, version: 1, origin: 'MANUAL', updatedAt: '2026-11-10T10:00:00Z', ...over,
});

export const question = (over: Partial<QuestionDto> = {}): QuestionDto => ({
  id: 'q1', categoryId: 'k1', type: 'SINGLE_CHOICE', name: 'Capital de Ecuador', textMd: '¿Cuál es la **capital**?', images: [], defaultPoints: 1, generalFeedbackMd: null,
  data: { type: 'choice', shuffle: false, options: [
    { id: 'a1', text: 'Quito', fraction: 1, feedbackMd: null },
    { id: 'a2', text: 'Guayaquil', fraction: 0, feedbackMd: null },
  ] },
  version: 3, origin: 'MANUAL', archivedAt: null, createdAt: '2026-11-01T10:00:00Z', updatedAt: '2026-11-10T10:00:00Z', usedInQuizzesWithAttempts: [], ...over,
});

export interface Call { method: string; url: string; body: unknown }
type Handler = (method: string, url: string, body: unknown) => Response | undefined;

/** Espía `fetch`: registra cada petición (cuerpo JSON ya leído; un `FormData` tal cual) y responde con `handler` (o `{}`). */
export function mockFetch(handler: Handler): Call[] {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = String(init?.method ?? 'GET');
    const url = String(input);
    const raw = init?.body;
    const body = typeof raw === 'string' ? JSON.parse(raw) : raw;
    calls.push({ method, url, body });
    return handler(method, url, body) ?? Response.json({});
  });
  return calls;
}
