import { createRef } from 'react';
import { CopyField, NativeVideo, UploadRow, VideoFrame } from '@/components/ui';
import type { NativeVideoControl } from '@/components/ui/native-video';
import { expectNoA11yViolations } from '@/test/a11y';
import { cleanup, fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const labels = { state: 'Subiendo', progress: 'Progreso de la subida de «clase.mp4»', pause: 'Pausar la subida de «clase.mp4»',
  resume: 'Reanudar la subida de «clase.mp4»', retry: 'Reintentar la subida de «clase.mp4»', cancel: 'Cancelar la subida de «clase.mp4»' };

describe('VideoFrame', () => {
  it('embeds a titled, lazy, non-autoplaying player with only the allowed features', async () => {
    const { container } = render(<VideoFrame src="https://player.mediadelivery.net/embed/1/g?token=t&expires=1" title="Vídeo: Clase 1" />);
    const frame = screen.getByTitle('Vídeo: Clase 1');
    expect(frame).toHaveAttribute('loading', 'lazy');
    expect(frame).toHaveAttribute('allowfullscreen');
    expect(frame.getAttribute('allow')).toContain('encrypted-media');
    expect(frame.getAttribute('allow')).toContain('fullscreen');
    expect(frame.getAttribute('allow')).not.toContain('autoplay');
    expect(frame).toHaveAttribute('referrerpolicy', 'strict-origin-when-cross-origin');
    expect(frame).not.toHaveAttribute('sandbox');
    expect(frame.parentElement!.className).toContain('animate-in');
    expect(frame.parentElement!.className).toContain('motion-reduce:animate-none');
    await expectNoA11yViolations(container, { iframes: false }); // axe no puede hablar con marcos de jsdom; el marco se audita por su title
  });
});

describe('VideoFrame — scheme', () => {
  it.each(['javascript:alert(1)', 'data:text/html,x', 'http://player.mediadelivery.net/embed/1/g', '/relative', 'not a url'])('does not render an iframe for %s', (src) => {
    render(<VideoFrame src={src} title="Vídeo: X" />);
    expect(screen.queryByTitle('Vídeo: X')).toBeNull();
  });
});

describe('CopyField', () => {
  it('copies the value and announces it', async () => {
    const writeText = vi.fn(async () => {});
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    const { container } = render(<CopyField label="URL del webhook" value="https://api.example/api/webhooks/bunny-stream" copyLabel="Copiar" copiedLabel="Copiado" />);
    expect(screen.getByRole('group', { name: 'URL del webhook' })).toBeInTheDocument();
    expect(screen.getAllByRole('status')).toHaveLength(1);
    fireEvent.click(screen.getByRole('button', { name: 'Copiar' }));
    await waitFor(() => expect(writeText).toHaveBeenCalledWith('https://api.example/api/webhooks/bunny-stream'));
    expect(await screen.findByRole('status')).toHaveTextContent('Copiado');
    await expectNoA11yViolations(container);
  });

  it('does not announce a copy that failed', async () => {
    const writeText = vi.fn(async () => { throw new Error('denied'); });
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    render(<CopyField label="URL" value="x" copyLabel="Copiar" copiedLabel="Copiado" />);
    fireEvent.click(screen.getByRole('button', { name: 'Copiar' }));
    await waitFor(() => expect(writeText).toHaveBeenCalled());
    expect(screen.getByRole('status')).toBeEmptyDOMElement();
    expect(screen.getByRole('button', { name: 'Copiar' })).toBeInTheDocument();
  });
});

describe('UploadRow', () => {
  it('offers only the actions that fit each state', async () => {
    const onPause = vi.fn();
    const { container, rerender } = render(<UploadRow name="clase.mp4" state="uploading" progress={0.42} labels={labels}
      onPause={onPause} onCancel={vi.fn()} onResume={vi.fn()} onRetry={vi.fn()} />);
    expect(screen.getByRole('progressbar', { name: 'Progreso de la subida de «clase.mp4»' })).toHaveAttribute('aria-valuenow', '42');
    expect(screen.getByRole('status')).toHaveTextContent('Subiendo');
    await userEvent.click(screen.getByRole('button', { name: 'Pausar la subida de «clase.mp4»' }));
    expect(onPause).toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: /Reintentar/ })).toBeNull();
    const row = container.querySelector('[data-state="uploading"]')!;
    expect(row.className).toContain('animate-in');
    expect(row.className).toContain('motion-reduce:animate-none');
    expect(screen.getByRole('progressbar').firstElementChild!.className).toContain('motion-reduce:transition-none');
    await expectNoA11yViolations(container);

    rerender(<UploadRow name="clase.mp4" state="failed" progress={0.42} labels={{ ...labels, state: 'Error en la subida' }}
      error="No se pudo subir." onRetry={vi.fn()} onCancel={vi.fn()} />);
    expect(screen.getByRole('button', { name: 'Reintentar la subida de «clase.mp4»' })).toBeInTheDocument();
    expect(screen.queryByRole('progressbar')).toBeNull();
    expect(screen.queryByRole('button', { name: /Cancelar/ })).toBeNull();
    expect(screen.getByText('No se pudo subir.')).toBeInTheDocument();
  });

  it('queued: cancel but no pause; paused: resume and cancel', async () => {
    const handlers = { onPause: vi.fn(), onResume: vi.fn(), onRetry: vi.fn(), onCancel: vi.fn() };
    const { rerender } = render(<UploadRow name="clase.mp4" state="queued" progress={0} labels={labels} {...handlers} />);
    expect(screen.queryByRole('button', { name: /Pausar/ })).toBeNull();
    expect(screen.getByRole('button', { name: /Cancelar/ })).toBeInTheDocument();
    rerender(<UploadRow name="clase.mp4" state="paused" progress={0.5} labels={labels} {...handlers} />);
    await userEvent.click(screen.getByRole('button', { name: /Reanudar/ }));
    expect(handlers.onResume).toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: /Cancelar/ }));
    expect(handlers.onCancel).toHaveBeenCalled();
  });

  it('processing, done and canceled offer no actions; processing shows its warning and no bar', async () => {
    const handlers = { onPause: vi.fn(), onResume: vi.fn(), onRetry: vi.fn(), onCancel: vi.fn() };
    const { container, rerender } = render(<UploadRow name="clase.mp4" state="processing" progress={1} labels={{ ...labels, state: 'Procesando…' }}
      error="El vídeo sigue procesándose." {...handlers} />);
    expect(screen.queryAllByRole('button')).toHaveLength(0);
    expect(screen.queryByRole('progressbar')).toBeNull();
    expect(screen.getByRole('status')).toHaveTextContent('Procesando…');
    expect(screen.getByText('El vídeo sigue procesándose.')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    for (const state of ['done', 'canceled'] as const) {
      rerender(<UploadRow name="clase.mp4" state={state} progress={1} labels={labels} {...handlers} />);
      expect(screen.queryAllByRole('button')).toHaveLength(0);
      expect(screen.getAllByRole('status')).toHaveLength(1);
    }
  });

  it('pause and resume are one button, so focus survives the switch', async () => {
    const handlers = { onPause: vi.fn(), onResume: vi.fn() };
    const { rerender } = render(<UploadRow name="clase.mp4" state="uploading" progress={0.4} labels={labels} {...handlers} />);
    await userEvent.click(screen.getByRole('button', { name: /Pausar/ }));
    rerender(<UploadRow name="clase.mp4" state="paused" progress={0.4} labels={labels} {...handlers} />);
    expect(screen.getByRole('button', { name: /Reanudar/ })).toHaveFocus();
    await userEvent.click(screen.getByRole('button', { name: /Reanudar/ }));
    rerender(<UploadRow name="clase.mp4" state="uploading" progress={0.4} labels={labels} {...handlers} />);
    expect(screen.getByRole('button', { name: /Pausar/ })).toHaveFocus();
  });

  it('processing offers «Descartar» (never «Cancelar») when it can be dismissed, and the error is announced with the state', async () => {
    const onDismiss = vi.fn();
    const { container, rerender } = render(<UploadRow name="clase.mp4" state="processing" progress={1}
      labels={{ ...labels, state: 'Procesando…', dismiss: 'Descartar «clase.mp4» de las subidas' }}
      error="El vídeo sigue procesándose." onCancel={vi.fn()} onDismiss={onDismiss} />);
    expect(screen.queryByRole('button', { name: /Cancelar/ })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Descartar «clase.mp4» de las subidas' }));
    expect(onDismiss).toHaveBeenCalled();
    expect(screen.getByRole('status')).toHaveTextContent('Procesando…');
    expect(screen.getByRole('status')).toHaveTextContent('El vídeo sigue procesándose.');
    await expectNoA11yViolations(container);
    rerender(<UploadRow name="clase.mp4" state="failed" progress={0.4} labels={{ ...labels, state: 'Error en la subida', dismiss: 'Descartar' }}
      error="No se pudo subir." onRetry={vi.fn()} onDismiss={onDismiss} />);
    expect(screen.queryByRole('button', { name: 'Descartar' })).toBeNull();
    expect(screen.getByRole('status')).toHaveTextContent('No se pudo subir.');
  });
});

describe('NativeVideo', () => {
  const setup = (src = 'https://s3.test/v?1') => {
    const onExpired = vi.fn();
    const view = render(<NativeVideo src={src} title="Vídeo: Clase 1" unsupportedLabel="No se puede reproducir" onExpired={onExpired} />);
    return { onExpired, ...view };
  };
  afterEach(() => vi.useRealTimers());

  it('renders a native player that only loads metadata and plays inline', async () => {
    const { container } = setup();
    const video = screen.getByLabelText('Vídeo: Clase 1');
    expect(video.tagName).toBe('VIDEO');
    expect(video).toHaveAttribute('controls');
    expect(video).toHaveAttribute('preload', 'metadata');
    expect(video).toHaveAttribute('playsinline');
    expect(video).not.toHaveAttribute('autoplay');
    await expectNoA11yViolations(container);
  });

  it('asks for a new URL once and resumes at the same second', () => {
    const { onExpired, rerender } = setup();
    const video = screen.getByLabelText('Vídeo: Clase 1') as HTMLVideoElement;
    Object.defineProperty(video, 'currentTime', { value: 754, writable: true, configurable: true });
    Object.defineProperty(video, 'paused', { value: false, configurable: true });
    const play = vi.spyOn(video, 'play').mockResolvedValue(undefined);
    fireEvent.error(video);
    expect(onExpired).toHaveBeenCalledTimes(1);
    rerender(<NativeVideo src="https://s3.test/v?2" title="Vídeo: Clase 1" unsupportedLabel="No se puede reproducir" onExpired={onExpired} />);
    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(754);
    expect(play).toHaveBeenCalled();
    expect(screen.queryByText('No se puede reproducir')).toBeNull();
  });

  it('controlExposesCurrentTimeAndSeek', () => {
    const control = createRef<NativeVideoControl>();
    render(<NativeVideo src="https://s3.test/v?1" title="Vídeo: Clase 1" unsupportedLabel="x" onExpired={() => {}} controlRef={control} />);
    const video = screen.getByLabelText('Vídeo: Clase 1') as HTMLVideoElement;
    const pause = vi.spyOn(video, 'pause').mockImplementation(() => {});
    const play = vi.spyOn(video, 'play').mockResolvedValue(undefined);
    video.currentTime = 12;
    expect(control.current!.currentTime()).toBe(12);
    control.current!.seek(90);
    expect(video.currentTime).toBe(90);
    expect(play).not.toHaveBeenCalled();
    control.current!.pause();
    expect(pause).toHaveBeenCalled();
  });

  it('seekPlaysWhenAsked', () => {
    const control = createRef<NativeVideoControl>();
    render(<NativeVideo src="https://s3.test/v?1" title="Vídeo: Clase 1" unsupportedLabel="x" onExpired={() => {}} controlRef={control} />);
    const video = screen.getByLabelText('Vídeo: Clase 1') as HTMLVideoElement;
    const play = vi.spyOn(video, 'play').mockRejectedValue(new Error('NotAllowedError'));
    control.current!.seek(30, true);
    expect(video.currentTime).toBe(30);
    expect(play).toHaveBeenCalledTimes(1);   // un rechazo del navegador no revienta
  });

  it('initialTimeAppliesAfterLoadedMetadataWithoutAutoplay', () => {
    render(<NativeVideo src="https://s3.test/v?1" title="Vídeo: Clase 1" unsupportedLabel="x" onExpired={() => {}} initialTime={222} />);
    const video = screen.getByLabelText('Vídeo: Clase 1') as HTMLVideoElement;
    const play = vi.spyOn(video, 'play').mockResolvedValue(undefined);
    expect(video.currentTime).toBe(0);                    // antes de los metadatos no se toca
    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(222);
    expect(play).not.toHaveBeenCalled();
    expect(video).not.toHaveAttribute('autoplay');
  });

  it('resumeAfterExpiredUrlKeepsTheSecond', () => {
    const onExpired = vi.fn();
    const props = { title: 'Vídeo: Clase 1', unsupportedLabel: 'x', onExpired, initialTime: 10 };
    const { rerender } = render(<NativeVideo src="https://s3.test/v?1" {...props} />);
    const video = screen.getByLabelText('Vídeo: Clase 1') as HTMLVideoElement;
    fireEvent.loadedMetadata(video);                      // posición inicial (10)
    expect(video.currentTime).toBe(10);
    Object.defineProperty(video, 'currentTime', { value: 754, writable: true, configurable: true });
    Object.defineProperty(video, 'paused', { value: true, configurable: true });
    const play = vi.spyOn(video, 'play').mockResolvedValue(undefined);
    fireEvent.error(video);
    rerender(<NativeVideo src="https://s3.test/v?2" {...props} />);
    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(754);                  // el segundo real gana a initialTime, que no se reaplica
    expect(play).not.toHaveBeenCalled();                  // estaba en pausa: sigue en pausa
  });

  it('seekAndInitialTimeIgnoreNonFiniteAndClamp', () => {
    const control = createRef<NativeVideoControl>();
    const { unmount } = render(<NativeVideo src="https://s3.test/v?1" title="Vídeo: Clase 1" unsupportedLabel="x" onExpired={() => {}} controlRef={control} />);
    const video = screen.getByLabelText('Vídeo: Clase 1') as HTMLVideoElement;
    video.currentTime = 7;
    control.current!.seek(Number.NaN);
    control.current!.seek(Number.POSITIVE_INFINITY, true);
    expect(video.currentTime).toBe(7);                   // ignorados, sin excepción
    control.current!.seek(-5);
    expect(video.currentTime).toBe(0);                   // negativo -> 0
    control.current!.seek(40);                           // antes de los metadatos (duración desconocida): se asigna
    expect(video.currentTime).toBe(40);
    Object.defineProperty(video, 'duration', { value: 100, configurable: true });
    control.current!.seek(500);
    expect(video.currentTime).toBe(100);                 // sin pasar de la duración conocida
    unmount();
    for (const bad of [Number.NaN, Number.POSITIVE_INFINITY]) {
      render(<NativeVideo src="https://s3.test/v?1" title="Vídeo: Otra" unsupportedLabel="x" onExpired={() => {}} initialTime={bad} />);
      const v = screen.getByLabelText('Vídeo: Otra') as HTMLVideoElement;
      fireEvent.loadedMetadata(v);
      expect(v.currentTime).toBe(0);
      cleanup();
    }
    render(<NativeVideo src="https://s3.test/v?1" title="Vídeo: Neg" unsupportedLabel="x" onExpired={() => {}} initialTime={-3} />);
    const neg = screen.getByLabelText('Vídeo: Neg') as HTMLVideoElement;
    fireEvent.loadedMetadata(neg);
    expect(neg.currentTime).toBe(0);
  });

  it('initialTimeSurvivesAFirstLoadErrorBeforeMetadata', () => {
    const onExpired = vi.fn();
    const props = { title: 'Vídeo: Clase 1', unsupportedLabel: 'x', onExpired, initialTime: 222 };
    const { rerender } = render(<NativeVideo src="https://s3.test/v?1" {...props} />);
    const video = screen.getByLabelText('Vídeo: Clase 1') as HTMLVideoElement;
    fireEvent.error(video);                              // aún sin metadatos: currentTime 0
    rerender(<NativeVideo src="https://s3.test/v?2" {...props} />);
    fireEvent.loadedMetadata(video);
    expect(video.currentTime).toBe(222);
  });

  it('shows the convert-to-MP4 message when it fails again right after a fresh URL', () => {
    const { onExpired } = setup();
    const video = screen.getByLabelText('Vídeo: Clase 1');
    fireEvent.error(video);
    fireEvent.error(video);                                   // < 30 s después: no es caducidad, es el formato
    expect(onExpired).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('alert')).toHaveTextContent('No se puede reproducir');
  });

  it('tells a network failure apart from an unsupported format and offers to try again', () => {
    const onExpired = vi.fn();
    render(<NativeVideo src="https://s3.test/v?1" title="Vídeo: Clase 1" unsupportedLabel="No se puede reproducir" failedLabel="Se interrumpió la carga" onExpired={onExpired} />);
    const video = screen.getByLabelText('Vídeo: Clase 1');
    Object.defineProperty(video, 'error', { value: { code: 2 }, configurable: true });   // MEDIA_ERR_NETWORK
    fireEvent.error(video);
    fireEvent.error(video);
    expect(screen.getByRole('alert')).toHaveTextContent('Se interrumpió la carga');
    expect(screen.queryByText('No se puede reproducir')).toBeNull();
  });

  it('renders subtitle tracks only for http(s) sources, the first one on by default when asked', () => {
    render(<NativeVideo src="https://s3.test/v?1" title="Vídeo: Clase 1" unsupportedLabel="No se puede reproducir" onExpired={() => {}}
      tracks={[{ src: 'https://s3.test/es.vtt', srcLang: 'es', label: 'Español', default: true }, { src: 'javascript:alert(1)', srcLang: 'en', label: 'English' }]} />);
    const tracks = screen.getByLabelText('Vídeo: Clase 1').querySelectorAll('track');
    expect(tracks).toHaveLength(1);
    expect(tracks[0]).toHaveAttribute('kind', 'subtitles');
    expect(tracks[0]).toHaveAttribute('srclang', 'es');
    expect(tracks[0]).toHaveAttribute('label', 'Español');
    expect(tracks[0]).toHaveAttribute('src', 'https://s3.test/es.vtt');
    expect(tracks[0]).toHaveProperty('default', true);
  });

  it('has no tracks unless given', () => {
    setup();
    expect(screen.getByLabelText('Vídeo: Clase 1').querySelectorAll('track')).toHaveLength(0);
  });

  it('gives up after three renewals even if they are far apart', () => {
    vi.useFakeTimers();
    const { onExpired } = setup();
    const video = screen.getByLabelText('Vídeo: Clase 1');
    for (let i = 0; i < 4; i++) { fireEvent.error(video); vi.advanceTimersByTime(31_000); }
    expect(onExpired).toHaveBeenCalledTimes(3);
    expect(screen.getByRole('alert')).toBeInTheDocument();
  });

  it.each(['javascript:alert(1)', 'data:video/mp4;base64,AAAA', '/relative', 'not a url'])('does not render a video for %s', (src) => {
    setup(src);
    expect(screen.queryByLabelText('Vídeo: Clase 1')).toBeNull();
  });
});
