import type { NativeVideoControl } from '@/components/ui/native-video';
import type { VideoKnowledgeDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { Profiler } from 'react';
import { act, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import es from '../../../../../../../messages/es.json';
import en from '../../../../../../../messages/en.json';
import { TRANSCRIPT_PAGE, VideoKnowledgePanel } from './video-knowledge-panel';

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
const renderPanel = (props: { canEdit?: boolean; courseId?: string } = {}) => {
  const c = control();
  return { c, ...render(<VideoKnowledgePanel itemId="i1" title="Clase" control={c} canEdit={props.canEdit ?? false} courseId={props.courseId} />) };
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

  it('retranscribeOnlyForEditorsOfTheCourse', async () => {
    const student = renderPanel({ courseId: 'c1' });
    await screen.findByText('Derivadas en una frase.');
    expect(screen.queryByRole('button', { name: 'Volver a transcribir' })).not.toBeInTheDocument();
    student.unmount();
    renderPanel({ canEdit: true, courseId: 'c1' });
    expect(await screen.findByRole('button', { name: 'Volver a transcribir' })).toBeInTheDocument();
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

  describe('rendimiento', () => {
    afterEach(() => { vi.useRealTimers(); });

    /** Panel dentro de un Profiler: cuenta los commits del subárbol con un reproductor cuyo tiempo avanza 1 s por consulta. */
    const renderProfiled = () => {
      let t = 0;
      const c = { currentTime: vi.fn(() => (t += 1)), seek: vi.fn(), pause: vi.fn() } satisfies NativeVideoControl;
      const commits = { n: 0 };
      render(<Profiler id="k" onRender={() => { commits.n += 1; }}><VideoKnowledgePanel itemId="i1" title="Clase" control={c} /></Profiler>);
      return { c, commits };
    };
    const user = () => userEvent.setup({ advanceTimers: vi.advanceTimersByTime });

    it('timeAdvancingDoesNotRerenderTheTranscript', async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      const { c, commits } = renderProfiled();
      await user().click(await screen.findByRole('tab', { name: 'Transcripción' }));
      const before = commits.n;
      const polls = c.currentTime.mock.calls.length;
      await act(async () => { vi.advanceTimersByTime(3_000); });
      expect(commits.n).toBe(before);
      expect(c.currentTime.mock.calls.length).toBe(polls);
    });

    it('chaptersTabPollsAndHighlightsTheCurrentChapter', async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      const { commits } = renderProfiled();
      await user().click(await screen.findByRole('tab', { name: 'Capítulos' }));
      const before = commits.n;
      await act(async () => { vi.advanceTimersByTime(70_000); });
      expect(commits.n).toBeGreaterThan(before);
      expect(screen.getByRole('button', { name: /Límites/ })).toHaveAttribute('aria-current', 'true');
    });
  });

  it('transcriptShowsAPageAtATimeAndFiltersTheFullList', async () => {
    const segments = Array.from({ length: TRANSCRIPT_PAGE * 2 + 50 }, (_, i) => ({ start: i * 5, end: i * 5 + 5, text: i === TRANSCRIPT_PAGE * 2 + 10 ? 'Segmento final único' : `Segmento ${i}` }));
    knowledge = doc({ transcript: { segments } });
    renderPanel();
    await userEvent.click(await screen.findByRole('tab', { name: 'Transcripción' }));
    const rows = () => within(screen.getByRole('list', { name: 'Transcripción' })).getAllByRole('listitem');
    expect(rows()).toHaveLength(TRANSCRIPT_PAGE);
    await userEvent.click(screen.getByRole('button', { name: `Mostrar más (${TRANSCRIPT_PAGE} de ${segments.length})` }));
    expect(rows()).toHaveLength(TRANSCRIPT_PAGE * 2);
    // Cada página anuncia cuántos se ven y lleva el foco a la primera fila nueva.
    expect(screen.getByRole('status')).toHaveTextContent(`Mostrando ${TRANSCRIPT_PAGE * 2} de ${segments.length} fragmentos`);
    expect(document.activeElement).toHaveTextContent(`Segmento ${TRANSCRIPT_PAGE}`);
    await userEvent.click(screen.getByRole('button', { name: /Mostrar más/ }));
    expect(rows()).toHaveLength(segments.length);
    expect(screen.queryByRole('button', { name: /Mostrar más/ })).not.toBeInTheDocument();
    // El botón desapareció en la última página: el foco no cae al <body>.
    expect(document.activeElement).not.toBe(document.body);
    expect(document.activeElement).toHaveTextContent(`Segmento ${TRANSCRIPT_PAGE * 2}`);
    expect(screen.getByRole('status')).toHaveTextContent(`Mostrando ${segments.length} de ${segments.length} fragmentos`);
    // El filtro busca en toda la transcripción (también más allá de la primera página) y cuenta todas las coincidencias.
    await userEvent.type(screen.getByLabelText('Buscar en la transcripción'), 'único');
    expect(rows()).toHaveLength(1);
    expect(screen.getByText('Segmento final único')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('1 fragmento');
    await userEvent.clear(screen.getByLabelText('Buscar en la transcripción'));
    await userEvent.type(screen.getByLabelText('Buscar en la transcripción'), 'segmento');
    expect(rows()).toHaveLength(TRANSCRIPT_PAGE);
    expect(screen.getByRole('status')).toHaveTextContent(`${segments.length} fragmentos`);
  });

  it('transcriptFilterAndPageSurviveSwitchingTabs', async () => {
    const segments = Array.from({ length: TRANSCRIPT_PAGE + 20 }, (_, i) => ({ start: i * 5, end: i * 5 + 5, text: `Segmento ${i}` }));
    knowledge = doc({ transcript: { segments } });
    renderPanel();
    await userEvent.click(await screen.findByRole('tab', { name: 'Transcripción' }));
    await userEvent.click(screen.getByRole('button', { name: /Mostrar más/ }));
    await userEvent.click(screen.getByRole('tab', { name: 'Resumen' }));
    await userEvent.click(screen.getByRole('tab', { name: 'Transcripción' }));
    expect(within(screen.getByRole('list', { name: 'Transcripción' })).getAllByRole('listitem')).toHaveLength(segments.length);
    await userEvent.type(screen.getByLabelText('Buscar en la transcripción'), 'Segmento 1');
    await userEvent.click(screen.getByRole('tab', { name: 'Capítulos' }));
    await userEvent.click(screen.getByRole('tab', { name: 'Transcripción' }));
    expect(screen.getByLabelText('Buscar en la transcripción')).toHaveValue('Segmento 1');
    expect(screen.queryByText('Segmento 2')).not.toBeInTheDocument();
  });
});

