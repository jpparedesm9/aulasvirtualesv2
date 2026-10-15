import { useRouter } from 'next/navigation';
import { forumApi } from '@/lib/community/api';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { space } from './fixtures';
import { NewTopic } from './new-topic';

let created: unknown[];
afterEach(() => vi.unstubAllGlobals());
beforeEach(() => {
  vi.restoreAllMocks();
  created = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    if (init?.method === 'POST' && url.endsWith('/forum/topics')) {
      created.push(JSON.parse(String(init.body)));
      return Response.json({ topic: { id: 'new1' }, posts: [], nextCursor: null }, { status: 201 });
    }
    return Response.json({});
  });
});

const fill = async (title = 'Mi duda', body = 'Hola equipo') => {
  await userEvent.type(screen.getByLabelText(/^Título/), title);
  await userEvent.type(await screen.findByRole('textbox', { name: 'Mensaje' }), body);
};
const input = () => document.querySelector('input[type="file"]') as HTMLInputElement;

describe('NewTopic', () => {
  it('announcementsCategoryHiddenWithoutPermission', async () => {
    render(<NewTopic courseId="c1" space={space({ canAnnounce: false })} onClose={() => {}} onCreated={() => {}} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Categoría' }));
    expect(screen.queryByRole('option', { name: 'Anuncios' })).not.toBeInTheDocument();
    expect(screen.getByRole('option', { name: 'Preguntas' })).toBeInTheDocument();
  });

  it('offers announcements to users who can announce', async () => {
    render(<NewTopic courseId="c1" space={space({ canAnnounce: true })} onClose={() => {}} onCreated={() => {}} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Categoría' }));
    expect(screen.getByRole('option', { name: 'Anuncios' })).toBeInTheDocument();
  });

  it('submitCreatesTopicAndReportsItsIdWithoutNavigating', async () => {
    const onCreated = vi.fn();
    render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={onCreated} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    await waitFor(() => expect(onCreated).toHaveBeenCalledWith('new1'));
    // Quien lo monta abre el tema en su diálogo: el formulario no cambia de página.
    expect(useRouter().push).not.toHaveBeenCalled();
    expect(created).toEqual([{ category: 'GENERAL', title: 'Mi duda', body: 'Hola equipo', attachmentIds: [] }]);
  });

  it('validates required title and body without calling the server', async () => {
    render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    expect(screen.getByText('Escribe un título.')).toBeInTheDocument();
    expect(created).toHaveLength(0);
  });

  it.each([
    ['List<String>', 'El mensaje no admite «<» seguido de una letra; deja un espacio después de «<».'],
    ['Mira ![captura](/a.png)', 'Las imágenes van como adjuntos, no dentro del texto.'],
    ['Ver [aquí](javascript:alert(1))', 'Solo se admiten enlaces https:// o rutas internas, sin enlaces de referencia.'],
  ])('explains a body the server would reject (%s) without sending it', async (body, message) => {
    render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={() => {}} />);
    await userEvent.type(screen.getByLabelText(/^Título/), 'Mi duda');
    await userEvent.click(await screen.findByRole('textbox', { name: 'Mensaje' }));
    await userEvent.paste(body);
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(created).toHaveLength(0);
    expect(useRouter().push).not.toHaveBeenCalled();
  });

  it('uploads attachments before creating the topic and sends their ids', async () => {
    vi.spyOn(forumApi, 'requestAttachment').mockResolvedValue({ assetId: 'as1', uploadUrl: 'https://s3/x', headers: {}, expiresAt: 'x' });
    vi.spyOn(forumApi, 'completeAttachment').mockResolvedValue({ assetId: 'as1', filename: 'a.png', contentType: 'image/png', sizeBytes: 1 });
    const xhr = { open: vi.fn(), setRequestHeader: vi.fn(), send() { this.status = 200; this.onload?.(); }, upload: {} as Record<string, unknown>, status: 0, onload: undefined as undefined | (() => void), onerror: undefined, onabort: undefined, abort: vi.fn() };
    vi.stubGlobal('XMLHttpRequest', function () { return xhr; });
    render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={() => {}} />);
    await fill();
    await userEvent.upload(input(), new File(['x'], 'a.png', { type: 'image/png' }));
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    await waitFor(() => expect(created).toEqual([{ category: 'GENERAL', title: 'Mi duda', body: 'Hola equipo', attachmentIds: ['as1'] }]));
  });

  it('uploadFailureShowsErrorAndKeepsDraft', async () => {
    vi.spyOn(forumApi, 'requestAttachment').mockRejectedValue(new Error('boom'));
    render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={() => {}} />);
    await fill();
    await userEvent.upload(input(), new File(['x'], 'a.png', { type: 'image/png' }));
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    expect(await screen.findByText(/No se pudo subir «a.png»/)).toBeInTheDocument();
    expect(screen.getByLabelText(/^Título/)).toHaveValue('Mi duda');
    expect(screen.getByRole('textbox', { name: 'Mensaje' })).toHaveValue('Hola equipo');
    expect(screen.getByText('a.png')).toBeInTheDocument();
    expect(created).toHaveLength(0);
    expect(useRouter().push).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Publicar' })).toBeEnabled();
  });

  it('shows a translated error and keeps the draft when the server rejects the topic', async () => {
    vi.spyOn(forumApi, 'createTopic').mockRejectedValue(new (await import('@/lib/api/problem')).ApiError(409, 'FORUM_READ_ONLY', 'x'));
    render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={() => {}} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    expect(await screen.findByText(/solo lectura/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/^Título/)).toHaveValue('Mi duda');
  });

  it('creates exactly one topic on a double click and on a double Enter, and stays locked after reporting it', async () => {
    const onCreated = vi.fn();
    render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={onCreated} />);
    await fill();
    const publish = screen.getByRole('button', { name: 'Publicar' });
    await userEvent.dblClick(publish);
    await waitFor(() => expect(onCreated).toHaveBeenCalledTimes(1));
    await userEvent.type(screen.getByLabelText(/^Título/), '{Enter}{Enter}');
    await userEvent.click(screen.getByRole('button', { name: /Publicando|Publicar/ }));
    expect(created).toHaveLength(1);
    expect(onCreated).toHaveBeenCalledTimes(1);
    expect(screen.getByLabelText(/^Título/)).toBeDisabled();
  });

  it('unmounting during an in-flight upload aborts it: no topic, no navigation, no warnings', async () => {
    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    let release!: () => void;
    let signal: AbortSignal | undefined;
    vi.spyOn(forumApi, 'requestAttachment').mockImplementation(async () => { await new Promise<void>((r) => { release = r; }); return { assetId: 'as1', uploadUrl: 'https://s3/x', headers: {}, expiresAt: 'x' }; });
    vi.spyOn(forumApi, 'completeAttachment').mockResolvedValue({ assetId: 'as1', filename: 'a.png', contentType: 'image/png', sizeBytes: 1 });
    vi.stubGlobal('XMLHttpRequest', function () {
      const x = { open: vi.fn(), setRequestHeader: vi.fn(), upload: {}, status: 0, onload: undefined as undefined | (() => void), onabort: undefined as undefined | (() => void), onerror: undefined,
        send() { /* subida eterna */ }, abort() { this.onabort?.(); } };
      return x;
    });
    const orig = AbortController.prototype.abort;
    vi.spyOn(AbortController.prototype, 'abort').mockImplementation(function (this: AbortController, ...a: []) { signal = this.signal; return orig.apply(this, a); });
    const { unmount } = render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={() => {}} />);
    await fill();
    await userEvent.upload(input(), new File(['x'], 'a.png', { type: 'image/png' }));
    await userEvent.click(screen.getByRole('button', { name: 'Publicar' }));
    await waitFor(() => expect(forumApi.requestAttachment).toHaveBeenCalled());
    unmount();
    release();
    await new Promise((r) => setTimeout(r, 50));
    expect(signal?.aborted).toBe(true);
    expect(created).toHaveLength(0);
    expect(forumApi.completeAttachment).not.toHaveBeenCalled();
    expect(useRouter().push).not.toHaveBeenCalled();
    expect(errors).not.toHaveBeenCalled();
  });

  it('cancel closes the composer', async () => {
    const onClose = vi.fn();
    render(<NewTopic courseId="c1" space={space()} onClose={onClose} onCreated={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    expect(onClose).toHaveBeenCalled();
  });

  it('the close button and Escape close the dialog too', async () => {
    const onClose = vi.fn();
    render(<NewTopic courseId="c1" space={space()} onClose={onClose} onCreated={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar' }));
    await userEvent.keyboard('{Escape}');
    expect(onClose).toHaveBeenCalledTimes(2);
  });

  it('has no axe violations', async () => {
    const { container } = render(<NewTopic courseId="c1" space={space()} onClose={() => {}} onCreated={() => {}} />);
    await screen.findByRole('textbox', { name: 'Mensaje' });
    await expectNoA11yViolations(container);
  });
});
