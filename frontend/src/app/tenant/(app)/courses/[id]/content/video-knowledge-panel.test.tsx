import type { NativeVideoControl } from '@/components/ui/native-video';
import type { VideoKnowledgeDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import es from '../../../../../../../messages/es.json';
import en from '../../../../../../../messages/en.json';
import { VideoKnowledgePanel } from './video-knowledge-panel';

let calls: string[];
let knowledge: VideoKnowledgeDto | 'notfound';
const problem = (status: number) => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code: 'NOT_FOUND' }), { status, headers: { 'content-type': 'application/problem+json' } });

const doc = (over: Partial<VideoKnowledgeDto> = {}): VideoKnowledgeDto => ({
  videoId: 'm1', arev: 1, language: 'es', outputLanguage: 'es', durationSec: 900,
  summary: { oneLine: 'Derivadas en una frase.', paragraph: 'Un párrafo sobre derivadas.', detailed: 'Detalle largo de la clase.' },
  chapters: [
    { index: 0, title: 'Introducción', startSec: 0, endSec: 65, summary: 'Arranque', keyPoints: ['Motivación'], frameRefs: [] },
    { index: 1, title: 'Límites', startSec: 65, endSec: 412, summary: 'Límites', keyPoints: [], frameRefs: [] },
  ],
  concepts: [{ term: 'Derivada', definition: 'Tasa de cambio instantánea.', firstSeenSec: 125, chapter: 1 }],
  highlights: [{ sec: 300, title: 'El truco', why: 'Clave para el examen' }],
  questions: [{ sec: 412, text: '¿Qué es un límite?' }],
  transcript: { segments: [
    { start: 3, end: 8, text: 'Hola a todos' },
    { start: 70, end: 75, text: 'Hablemos de límites' },
    { start: 130, end: 140, text: 'La derivada de x al cuadrado' },
  ] },
  hasMarkdown: true,
  ...over,
});

const control = () => ({ currentTime: vi.fn(() => 80), seek: vi.fn(), pause: vi.fn() }) satisfies NativeVideoControl;
const renderPanel = (props: { canEdit?: boolean } = {}) => {
  const c = control();
  return { c, ...render(<VideoKnowledgePanel itemId="i1" title="Clase" control={c} canEdit={props.canEdit ?? false} />) };
};

beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; knowledge = doc();
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input); calls.push(url);
    if (url.endsWith('/tenant/items/i1/knowledge')) return knowledge === 'notfound' ? problem(404) : Response.json(knowledge);
    if (url.endsWith('/tenant/items/i1/knowledge/markdown')) return new Response('# Clase', { headers: { 'content-type': 'text/markdown' } });
    return Response.json({});
  });
});

describe('VideoKnowledgePanel', () => {
  it('rendersOneLineParagraphAndConceptsInTheSummaryTab', async () => {
    renderPanel();
    expect(await screen.findByText('Derivadas en una frase.')).toBeInTheDocument();
    expect(screen.getByText('Un párrafo sobre derivadas.')).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Resumen', selected: true })).toBeInTheDocument();
    expect(screen.getByText('Derivada')).toBeInTheDocument();
    expect(screen.queryByText('Detalle largo de la clase.')).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Ver más' }));
    expect(screen.getByText('Detalle largo de la clase.')).toBeInTheDocument();
  });

  it('chaptersShowMmSsAndClickSeeksAndPlays', async () => {
    const { c } = renderPanel();
    await userEvent.click(await screen.findByRole('tab', { name: 'Capítulos' }));
    const list = screen.getByRole('list', { name: 'Capítulos' });
    expect(within(list).getByText('0:00')).toBeInTheDocument();
    expect(within(list).getByText('1:05')).toBeInTheDocument();
    await userEvent.click(within(list).getByRole('button', { name: /Límites/ }));
    expect(c.seek).toHaveBeenCalledWith(65, true);
  });

  it('transcriptFiltersByTextAndClickSeeks', async () => {
    const { c } = renderPanel();
    await userEvent.click(await screen.findByRole('tab', { name: 'Transcripción' }));
    expect(screen.getByText('Hola a todos')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Buscar en la transcripción'), 'DERIVADA');
    expect(screen.queryByText('Hola a todos')).not.toBeInTheDocument();
    expect(screen.queryByText('Hablemos de límites')).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /La derivada de x al cuadrado/ }));
    expect(c.seek).toHaveBeenCalledWith(130, true);
    await userEvent.clear(screen.getByLabelText('Buscar en la transcripción'));
    await userEvent.type(screen.getByLabelText('Buscar en la transcripción'), 'zzz');
    expect(screen.getByText('Nada coincide con «zzz».')).toBeInTheDocument();
  });

  it('questionsAndHighlightsSeek', async () => {
    const { c } = renderPanel();
    await userEvent.click(await screen.findByRole('tab', { name: 'Preguntas' }));
    await userEvent.click(screen.getByRole('button', { name: /¿Qué es un límite\?/ }));
    expect(c.seek).toHaveBeenCalledWith(412, true);
    await userEvent.click(screen.getByRole('tab', { name: 'Destacados' }));
    await userEvent.click(screen.getByRole('button', { name: /El truco/ }));
    expect(c.seek).toHaveBeenCalledWith(300, true);
  });

  it('noKnowledgeRendersNothing', async () => {
    knowledge = 'notfound';
    const { container } = renderPanel();
    await waitFor(() => expect(calls.some((u) => u.endsWith('/knowledge'))).toBe(true));
    await new Promise((r) => setTimeout(r, 20));
    expect(container).toBeEmptyDOMElement();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('markdownButtonOnlyForEditorsWithMarkdown', async () => {
    const student = renderPanel();
    await screen.findByText('Derivadas en una frase.');
    expect(screen.queryByRole('button', { name: 'Descargar Markdown' })).not.toBeInTheDocument();
    student.unmount();
    knowledge = doc({ hasMarkdown: false });
    const noMd = renderPanel({ canEdit: true });
    await screen.findByText('Derivadas en una frase.');
    expect(screen.queryByRole('button', { name: 'Descargar Markdown' })).not.toBeInTheDocument();
    noMd.unmount();
    knowledge = doc();
    renderPanel({ canEdit: true });
    expect(await screen.findByRole('button', { name: 'Descargar Markdown' })).toBeInTheDocument();
  });

  it('rendersModelTextAsPlainText', async () => {
    knowledge = doc({ summary: { oneLine: '<img src=x onerror=alert(1)>', paragraph: '<b>p</b>', detailed: '' } });
    const { container } = renderPanel();
    expect(await screen.findByText('<img src=x onerror=alert(1)>')).toBeInTheDocument();
    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('b')).toBeNull();
  });

  it('hasNoA11yViolations', async () => {
    const { container } = renderPanel({ canEdit: true });
    await screen.findByText('Derivadas en una frase.');
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('tab', { name: 'Transcripción' }));
    await expectNoA11yViolations(container);
  });

  it('messagesExistInBothLocales', () => {
    expect(Object.keys(en.videoKnowledge).sort()).toEqual(Object.keys(es.videoKnowledge).sort());
  });
});
