import type { MockInstance } from 'vitest';
import type { MaterialItemDto, VideoAnalysisStatus } from '@/lib/api/types';
import { act, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { NextIntlClientProvider } from 'next-intl';
import en from '../../../../../../../messages/en.json';
import { TranscribedBadge, TranscribeButton, VideoSubtitles } from './item-meta';

const item = (hasKnowledge: boolean | undefined, analysisStatus?: VideoAnalysisStatus | null, over: Partial<NonNullable<MaterialItemDto['video']>> = {}): MaterialItemDto => ({ id: 'i1', sectionId: 's1', kind: 'VIDEO', block: 'RESOURCES', title: 'Clase', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null,
  video: { videoId: 'm1', provider: 'VIDEO_SERVICE', externalId: 'x', status: 'READY', durationSeconds: 60, thumbnailUrl: null, embedUrl: null, hasKnowledge, analysisStatus, ...over } });

describe('TranscribedBadge', () => {
  it('showsTranscritoOnlyWhenTheVideoHasKnowledge', () => {
    const { unmount } = render(<TranscribedBadge item={item(true)} />);
    expect(screen.getByText('Transcrito')).toBeInTheDocument();
    unmount();
    const { container } = render(<TranscribedBadge item={item(false)} />);
    expect(container).toBeEmptyDOMElement();
  });
});

const problem = (status: number, code: string, detail: string) => new Response(JSON.stringify({ type: 'about:blank', title: code, status, code, detail }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('TranscribeButton', () => {
  let fetchMock: MockInstance<typeof fetch>;
  const posts = () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST');
  beforeEach(() => {
    vi.restoreAllMocks();
    fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ arev: 1, status: 'queued' }, { status: 202 }));
  });

  it.each([['none' as const], ['failed' as const], [null], [undefined]])('offersTranscribeWhenAnalysisIs_%s', (status) => {
    render(<TranscribeButton courseId="c1" item={item(false, status)} />);
    expect(screen.getByRole('button', { name: 'Transcribir' })).toBeInTheDocument();
  });

  it('warnsAboutAPreviousFailure', () => {
    render(<TranscribeButton courseId="c1" item={item(false, 'failed')} />);
    expect(screen.getByRole('button', { name: 'Transcribir' })).toHaveAccessibleDescription('La transcripción anterior falló');
  });

  it.each([['queued' as const], ['running' as const], ['ready' as const]])('showsTranscribingBadgeWithoutButtonWhenAnalysisIs_%s', (status) => {
    render(<TranscribeButton courseId="c1" item={item(false, status)} />);
    expect(screen.getByText('Transcribiendo…')).toBeInTheDocument();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('stopsSayingTranscribingForeverWhenTheIngestNeverLands', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      render(<TranscribeButton courseId="c1" item={item(false, 'ready')} />);
      expect(screen.getByText('Transcribiendo…')).toBeInTheDocument();
      await act(async () => { await vi.advanceTimersByTimeAsync(10 * 60_000 + 1_000); });
      expect(screen.queryByText('Transcribiendo…')).toBeNull();
      expect(screen.getByRole('button', { name: 'Volver a transcribir' })).toBeInTheDocument();
    } finally { vi.useRealTimers(); }
  });

  it('keepsSayingTranscribingWhileQueuedOrRunningNoMatterHowLong', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      render(<TranscribeButton courseId="c1" item={item(false, 'running')} />);
      await act(async () => { await vi.advanceTimersByTimeAsync(30 * 60_000); });
      expect(screen.getByText('Transcribiendo…')).toBeInTheDocument();
    } finally { vi.useRealTimers(); }
  });

  it('rendersNothingOncePublishedKnowledgeExistsOrTheVideoIsNotEligible', () => {
    for (const it of [item(true, 'ready'), item(false, 'none', { status: 'PROCESSING' }), item(false, 'none', { provider: 'S3' }), item(false, 'none', { provider: 'YOUTUBE' })]) {
      const { container, unmount } = render(<TranscribeButton courseId="c1" item={it} />);
      expect(container).toBeEmptyDOMElement();
      unmount();
    }
  });

  it('postsWithoutReanalyzeAndShowsTranscribingRightAway', async () => {
    const user = userEvent.setup();
    render(<TranscribeButton courseId="c1" item={item(false, 'none')} />);
    await user.click(screen.getByRole('button', { name: 'Transcribir' }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    const [url, init] = posts()[0]!;
    expect(String(url)).toBe('/bff/tenant/items/i1/knowledge/request');
    expect(init?.body).toBeUndefined();
    expect(await screen.findByText('Transcripción pedida: estará lista en unos minutos')).toBeInTheDocument();
  });

  it.each([
    ['VIDEO_ANALYSIS_NOT_ENABLED', 409, 'El análisis de vídeo está apagado en el servicio de vídeo.'],
    ['VIDEO_ANALYSIS_BUDGET_EXCEEDED', 409, 'Se agotó el presupuesto de análisis de este mes.'],
  ])('showsTheProblemTextAndDoesNotRetryOn_%s', async (code, status, detail) => {
    fetchMock.mockImplementation(async () => problem(status, code, detail));
    const user = userEvent.setup();
    render(<TranscribeButton courseId="c1" item={item(false, 'none')} />);
    await user.click(screen.getByRole('button', { name: 'Transcribir' }));
    expect(await screen.findByText(detail)).toBeInTheDocument();
    expect(posts()).toHaveLength(1);
    expect(screen.getByRole('button', { name: 'Transcribir' })).toBeEnabled();
  });

  it('offersRetranscribeWithConfirmationWhenTheServiceSaysAnalysisExists', async () => {
    fetchMock.mockImplementationOnce(async () => problem(409, 'VIDEO_ANALYSIS_EXISTS', 'Este vídeo ya tiene transcripción. Puedes pedir una nueva.'));
    const user = userEvent.setup();
    render(<TranscribeButton courseId="c1" item={item(false, 'none')} />);
    await user.click(screen.getByRole('button', { name: 'Transcribir' }));
    await user.click(await screen.findByRole('button', { name: 'Volver a transcribir' }));
    expect(await screen.findByText('Se generará una transcripción nueva y tiene costo. ¿Continuar?')).toBeInTheDocument();
    expect(posts()).toHaveLength(1);                                    // sin confirmar no se envía nada
    await user.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Volver a transcribir' }));
    await waitFor(() => expect(posts()).toHaveLength(2));
    expect(JSON.parse(posts()[1]![1]!.body as string)).toEqual({ reanalyze: true });
  });

  it('showsTranscribeAgainWhenTheCacheGoesFromQueuedToFailedAfterASuccessfulRequest', async () => {
    const user = userEvent.setup();
    const { rerender } = render(<TranscribeButton courseId="c1" item={item(false, 'none')} />);
    await user.click(screen.getByRole('button', { name: 'Transcribir' }));
    await waitFor(() => expect(posts()).toHaveLength(1));
    rerender(<TranscribeButton courseId="c1" item={item(false, 'queued')} />);
    expect(await screen.findByText('Transcribiendo…')).toBeInTheDocument();
    rerender(<TranscribeButton courseId="c1" item={item(false, 'failed')} />);
    expect(await screen.findByRole('button', { name: 'Transcribir' })).toBeInTheDocument();
    expect(screen.queryByText('Transcribiendo…')).toBeNull();
  });
});

describe('VideoSubtitles', () => {
  const withLangs = (subtitleLanguages?: string[], over: Partial<NonNullable<MaterialItemDto['video']>> = {}) => item(false, 'none', { subtitleLanguages, ...over });

  it('showsTheLanguagesInTheActiveLocale', () => {
    render(<VideoSubtitles item={withLangs(['es', 'en'])} />);
    expect(screen.getByText('Subtítulos: español, inglés')).toBeInTheDocument();
  });

  it('showsEnglishCopyInTheEnglishLocale', () => {
    render(<NextIntlClientProvider locale="en" messages={en}><VideoSubtitles item={withLangs(['es', 'en'])} /></NextIntlClientProvider>);
    expect(screen.getByText('Subtitles: Spanish, English')).toBeInTheDocument();
  });

  it('rendersNothingWithoutLanguagesOrOutsideTheVideoService', () => {
    for (const it of [withLangs([]), withLangs(undefined), withLangs(['es'], { provider: 'S3' }), withLangs(['es'], { provider: 'YOUTUBE' })]) {
      const { container, unmount } = render(<VideoSubtitles item={it} />);
      expect(container).toBeEmptyDOMElement();
      unmount();
    }
  });
});
