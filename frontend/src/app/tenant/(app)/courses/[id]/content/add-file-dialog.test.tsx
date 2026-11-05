import { useState } from 'react';
import type { ItemBlock } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { prepareVideoUpload, readDuration } from '@/lib/material/mp4';
import { AddFileDialog } from './add-file-dialog';

vi.mock('@/lib/material/mp4', () => ({ prepareVideoUpload: vi.fn(), readDuration: vi.fn() }));

function Host({ actions, mode, block }: { actions: MaterialActions; mode?: 'file' | 'video'; block?: ItemBlock }) {
  const [open, setOpen] = useState(true);
  return <><span data-testid="state">{open ? 'abierto' : 'cerrado'}</span><AddFileDialog open={open} onOpenChange={setOpen} courseId="c1" sectionId="s1" actions={actions} mode={mode} block={block} /></>;
}

describe('AddFileDialog — subida en curso', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ fileBytesUsed: 0, fileBytesLimit: 1_000_000_000, maxFileBytes: 100_000_000 }));
  });

  const startUpload = async () => {
    let signal: AbortSignal | undefined;
    const uploadFile = vi.fn((_s: string, _f: File, o: { signal?: AbortSignal; onProgress?: (n: number) => void }) => {
      signal = o.signal;
      o.onProgress?.(37);
      return new Promise<void>(() => {});
    });
    render(<Host actions={{ uploadFile } as unknown as MaterialActions} />);
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.upload(input, new File(['x'], 'guia.pdf', { type: 'application/pdf' }));
    await userEvent.click(screen.getByRole('button', { name: 'Subir' }));
    const bar = await screen.findByRole('progressbar');
    return { bar, signal: () => signal };
  };

  it('no cierra ni cancela la subida con Escape o un clic fuera, y el nombre de la barra no lleva el porcentaje', async () => {
    const { bar, signal } = await startUpload();
    expect(bar).toHaveAttribute('aria-label', 'Subiendo archivo');
    expect(bar).toHaveAttribute('aria-valuenow', '37');
    await userEvent.keyboard('{Escape}');
    fireEvent.pointerDown(document.body);
    fireEvent.click(document.body);
    expect(screen.getByTestId('state')).toHaveTextContent('abierto');
    expect(signal()?.aborted).toBe(false);
  });

  it('sube al apartado del menú «Agregar» que abrió el diálogo', async () => {
    const uploadFile = vi.fn(() => new Promise<void>(() => {}));
    const uploadVideo = vi.fn(() => ({ state: 'queued', subscribe: () => () => {}, cancel: vi.fn() }));
    render(<Host actions={{ uploadFile, uploadVideo } as unknown as MaterialActions} block="PROJECT" />);
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.upload(input, new File(['x'], 'guia.pdf', { type: 'application/pdf' }));
    await userEvent.click(screen.getByRole('button', { name: 'Subir' }));
    await waitFor(() => expect(uploadFile).toHaveBeenCalledWith('s1', expect.any(File), expect.objectContaining({ block: 'PROJECT' })));
  });

  it('un vídeo también va al apartado del menú', async () => {
    const uploadVideo = vi.fn(() => ({ state: 'queued', subscribe: () => () => {}, cancel: vi.fn() }));
    render(<Host actions={{ uploadVideo } as unknown as MaterialActions} block="LIVE" />);
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.upload(input, new File(['x'], 'clase.mp4', { type: 'video/mp4' }));
    await userEvent.click(screen.getByRole('button', { name: 'Subir' }));
    await waitFor(() => expect(uploadVideo).toHaveBeenCalledWith('s1', expect.any(File), 'clase', { block: 'LIVE' }));
  });

  it('cancelar explícitamente sí aborta la subida', async () => {
    const { signal } = await startUpload();
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.getByTestId('state')).toHaveTextContent('cerrado'));
    expect(signal()?.aborted).toBe(true);
  });

  it('un vídeo bloquea el cierre accidental mientras se pide permiso, y Cancelar entonces no deja nada subiendo', async () => {
    const listeners = new Set<(t: unknown) => void>();
    const task = { state: 'queued', error: undefined, cancel: vi.fn(),
      subscribe: (l: (t: unknown) => void) => { listeners.add(l); return () => { listeners.delete(l); }; } };
    const uploadVideo = vi.fn(() => task);
    render(<Host actions={{ uploadVideo } as unknown as MaterialActions} />);
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.upload(input, new File(['x'], 'clase.mp4', { type: 'video/mp4' }));
    await userEvent.click(screen.getByRole('button', { name: 'Subir' }));
    expect(uploadVideo).toHaveBeenCalledWith('s1', expect.any(File), 'clase', { block: undefined });
    await userEvent.keyboard('{Escape}');
    expect(screen.getByTestId('state')).toHaveTextContent('abierto');
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.getByTestId('state')).toHaveTextContent('cerrado'));
    task.state = 'uploading';
    for (const l of [...listeners]) l(task);
    await waitFor(() => expect(task.cancel).toHaveBeenCalled());
  });

  it('sin subida en curso Escape sí cierra', async () => {
    render(<Host actions={{} as MaterialActions} />);
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.getByTestId('state')).toHaveTextContent('cerrado'));
  });
});

describe('AddFileDialog — modo vídeo', () => {
  const quota = { fileBytesUsed: 0, fileBytesLimit: 1_000_000_000, maxFileBytes: 100_000_000, videoBytesUsed: 0, videoBytesLimit: 21_474_836_480, maxVideoBytes: 1_073_741_824 };
  const mockQuota = (videoProvider: 'S3' | 'BUNNY') => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ...quota, videoProvider }));
  };

  it('con S3 anuncia desde el principio los formatos y el máximo, y el selector solo ofrece MP4 y WebM', async () => {
    mockQuota('S3');
    render(<Host actions={{} as MaterialActions} mode="video" />);
    const dialog = await screen.findByRole('dialog', { name: 'Subir vídeo' });
    await waitFor(() => expect(dialog).toHaveTextContent(/MP4 \(H\.264 y AAC\) o WebM, hasta 1\.00 GB por vídeo/));
    const input = screen.getByLabelText(/^Vídeo/) as HTMLInputElement;
    await waitFor(() => expect(input.accept).toBe('video/mp4,video/webm,.mp4,.webm'));
  });

  it('con Bunny el selector admite cualquier vídeo', async () => {
    mockQuota('BUNNY');
    render(<Host actions={{} as MaterialActions} mode="video" />);
    const input = await screen.findByLabelText(/^Vídeo/) as HTMLInputElement;
    await waitFor(() => expect(input.accept).toBe('video/*'));
    expect(screen.getByRole('dialog')).toHaveTextContent(/biblioteca de vídeo/);
  });

  it('rechaza un archivo que no es vídeo sin subir nada', async () => {
    mockQuota('S3');
    const uploadFile = vi.fn();
    render(<Host actions={{ uploadFile } as unknown as MaterialActions} mode="video" />);
    const input = await screen.findByLabelText(/^Vídeo/);
    await userEvent.upload(input, new File(['x'], 'guia.pdf', { type: 'application/pdf' }), { applyAccept: false });
    expect(await screen.findByText('Elige un archivo de vídeo.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Subir' }));
    expect(uploadFile).not.toHaveBeenCalled();
  });

  it('en modo archivo el texto avisa de que también se puede subir un vídeo', async () => {
    mockQuota('S3');
    render(<Host actions={{} as MaterialActions} />);
    expect(await screen.findByRole('dialog', { name: 'Subir archivo' })).toHaveTextContent(/También puedes subir un vídeo/);
  });
});

describe('AddFileDialog — preparación del vídeo S3', () => {
  const prepare = vi.mocked(prepareVideoUpload);
  const quota = (videoProvider: 'S3' | 'BUNNY' | 'VIDEO_SERVICE') => ({ fileBytesUsed: 0, fileBytesLimit: 1_000_000_000, maxFileBytes: 100_000_000, videoBytesUsed: 0, videoBytesLimit: 20_000_000_000, maxVideoBytes: 1_000_000_000, videoProvider });
  const queuedTask = () => ({ state: 'uploading', error: undefined, cancel: vi.fn(), subscribe: () => () => {} });

  beforeEach(() => {
    vi.restoreAllMocks();
    prepare.mockReset();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(quota('S3')));
  });

  async function pickAndSubmit(uploadVideo: ReturnType<typeof vi.fn>, provider: 'S3' | 'BUNNY' | 'VIDEO_SERVICE' = 'S3', file = new File(['x'], 'clase.mp4', { type: 'video/mp4' })) {
    vi.mocked(fetch).mockImplementation(async () => Response.json(quota(provider)));
    render(<Host actions={{ uploadVideo } as unknown as MaterialActions} mode="video" />);
    await waitFor(() => expect(fetch).toHaveBeenCalled());
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.upload(input, file, { applyAccept: false });   // un .mkv sin tipo del navegador no lo filtra el selector real
    await userEvent.click(screen.getByRole('button', { name: 'Subir' }));
  }

  it('preparesS3VideosAndPassesTheDuration', async () => {
    const prepared = new File(['y'], 'clase.mp4', { type: 'video/mp4' });
    prepare.mockResolvedValue({ file: prepared, durationSeconds: 754, warnings: [], remuxed: true });
    const uploadVideo = vi.fn(() => queuedTask());
    await pickAndSubmit(uploadVideo);
    await waitFor(() => expect(uploadVideo).toHaveBeenCalledWith('s1', prepared, 'clase', { durationSeconds: 754 }));
    expect(await screen.findByText(/Vídeo preparado/)).toBeInTheDocument();
  });

  it('showsPreparingWhileInspecting', async () => {
    prepare.mockReturnValue(new Promise(() => {}));
    const uploadVideo = vi.fn(() => queuedTask());
    await pickAndSubmit(uploadVideo);
    expect(await screen.findByRole('status')).toHaveTextContent('Preparando el vídeo');
    expect(uploadVideo).not.toHaveBeenCalled();
  });

  it('blocksUnsupportedCodec', async () => {
    prepare.mockResolvedValue({ file: new File(['x'], 'clase.mp4', { type: 'video/mp4' }), warnings: [], remuxed: false, blocker: 'codec' });
    const uploadVideo = vi.fn(() => queuedTask());
    await pickAndSubmit(uploadVideo);
    expect(await screen.findByText(/HEVC/)).toBeInTheDocument();
    expect(uploadVideo).not.toHaveBeenCalled();
    expect(screen.getByTestId('state')).toHaveTextContent('abierto');
  });

  it('warnsWithoutBlocking', async () => {
    const f = new File([new Uint8Array(120_000_000)], 'clase.mp4', { type: 'video/mp4' });
    prepare.mockResolvedValue({ file: f, durationSeconds: 60, warnings: ['highBitrate'], remuxed: false });
    const uploadVideo = vi.fn(() => queuedTask());
    await pickAndSubmit(uploadVideo);
    await waitFor(() => expect(uploadVideo).toHaveBeenCalled());
    expect(await screen.findByText(/por minuto/)).toBeInTheDocument();
  });

  it('uploadsTheOriginalWhenPreparationFails', async () => {
    prepare.mockRejectedValue(new Error('inesperado'));
    const uploadVideo = vi.fn(() => queuedTask());
    await pickAndSubmit(uploadVideo);
    await waitFor(() => expect(uploadVideo).toHaveBeenCalledWith('s1', expect.any(File), 'clase', { durationSeconds: undefined }));
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('noMp4PrepForVideoService', async () => {
    vi.mocked(readDuration).mockResolvedValue(754);
    const uploadVideo = vi.fn(() => queuedTask());
    await pickAndSubmit(uploadVideo, 'VIDEO_SERVICE', new File(['x'], 'clase.mkv', { type: '' }));
    await waitFor(() => expect(uploadVideo).toHaveBeenCalledWith('s1', expect.any(File), 'clase', { durationSeconds: 754 }));
    expect(prepare).not.toHaveBeenCalled();
    expect(screen.queryByText(/HEVC/)).not.toBeInTheDocument();
  });

  it('videoServiceUploadsWithoutDurationWhenItCannotBeRead', async () => {
    vi.mocked(readDuration).mockRejectedValue(new Error('sin <video>'));
    const uploadVideo = vi.fn(() => queuedTask());
    await pickAndSubmit(uploadVideo, 'VIDEO_SERVICE');
    await waitFor(() => expect(uploadVideo).toHaveBeenCalledWith('s1', expect.any(File), 'clase', { durationSeconds: undefined }));
    expect(prepare).not.toHaveBeenCalled();
  });

  it('videoServiceAcceptsAnyVideo', async () => {
    vi.mocked(fetch).mockImplementation(async () => Response.json(quota('VIDEO_SERVICE')));
    render(<Host actions={{} as MaterialActions} mode="video" />);
    const input = await screen.findByLabelText(/^Vídeo/) as HTMLInputElement;
    await waitFor(() => expect(input.accept).toBe('video/*'));
  });

  it('skipsPreparationOnBunny', async () => {
    const uploadVideo = vi.fn(() => queuedTask());
    await pickAndSubmit(uploadVideo, 'BUNNY');
    await waitFor(() => expect(uploadVideo).toHaveBeenCalled());
    expect(prepare).not.toHaveBeenCalled();
  });
});
