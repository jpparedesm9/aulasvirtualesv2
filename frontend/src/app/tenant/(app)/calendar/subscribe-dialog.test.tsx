import type { FeedCreated, FeedStatus } from '@/lib/calendar/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SubscribeDialog } from './subscribe-dialog';

const created: FeedCreated = {
  url: 'https://aula.example/api/public/calendar/feed/abc123.ics',
  webcalUrl: 'webcal://aula.example/api/public/calendar/feed/abc123.ics',
  createdAt: '2026-10-16T12:00:00Z',
};

let status: FeedStatus;
let calls: { url: string; method: string }[];
let failWith: number | null;
let writeText: ReturnType<typeof vi.fn<(text: string) => Promise<void>>>;

beforeEach(() => {
  vi.restoreAllMocks();
  status = { active: false, createdAt: null, lastUsedAt: null };
  calls = []; failWith = null;
  writeText = vi.fn<(text: string) => Promise<void>>().mockResolvedValue(undefined);
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); const method = init?.method ?? 'GET';
    calls.push({ url, method });
    if (url !== '/bff/tenant/calendar/feed') return Response.json({ title: 'not found' }, { status: 404 });
    if (method !== 'GET' && failWith) return Response.json({ status: failWith, code: 'INTERNAL', title: 'x' }, { status: failWith });
    if (method === 'POST') return Response.json(created, { status: 201 });
    if (method === 'DELETE') return new Response(null, { status: 204 });
    return Response.json(status);
  });
});

const writes = () => calls.filter((c) => c.method !== 'GET');

describe('SubscribeDialog', () => {
  it('without an active link explains it, warns and offers to create one', async () => {
    render(<SubscribeDialog onClose={() => {}} />);
    expect(await screen.findByRole('button', { name: 'Crear enlace' })).toBeInTheDocument();
    expect(screen.getByRole('dialog', { name: 'Suscribirse al calendario' })).toBeInTheDocument();
    expect(screen.getByText('Pega este enlace una vez en tu calendario y los eventos se actualizarán solos.')).toBeInTheDocument();
    expect(screen.getByText('Quien tenga este enlace ve tus eventos. No lo compartas; si se filtra, genera uno nuevo.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Desactivar' })).toBeNull();
  });

  it('shows the instructions for Google, Outlook and Apple and the refresh delay', async () => {
    render(<SubscribeDialog onClose={() => {}} />);
    await screen.findByRole('button', { name: 'Crear enlace' });
    expect(screen.getByText('Google Calendar: Otros calendarios → Desde URL, pega el enlace.')).toBeInTheDocument();
    expect(screen.getByText('Outlook: Agregar calendario → Suscribirse desde la web.')).toBeInTheDocument();
    expect(screen.getByText('Apple Calendar: Archivo → Nueva suscripción a calendario.')).toBeInTheDocument();
    expect(screen.getByText('Cada aplicación refresca a su ritmo: un cambio puede tardar unas horas en verse.')).toBeInTheDocument();
  });

  it('creates the link, shows it once in a read-only field and copies it', async () => {
    render(<SubscribeDialog onClose={() => {}} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Crear enlace' }));
    const field = await screen.findByDisplayValue(created.url);
    expect(field).toHaveAttribute('readonly');
    expect(screen.getByText('Copia el enlace ahora: por seguridad no se vuelve a mostrar.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Abrir en mi calendario' })).toHaveAttribute('href', created.webcalUrl);
    await userEvent.click(screen.getByRole('button', { name: 'Copiar' }));
    expect(writeText).toHaveBeenCalledWith(created.url);
    expect(await screen.findByText('Enlace copiado')).toBeInTheDocument();
    expect(writes()).toEqual([{ url: '/bff/tenant/calendar/feed', method: 'POST' }]);
  });

  it('with an active link shows since when and never the link', async () => {
    status = { active: true, createdAt: '2026-10-15T12:00:00Z', lastUsedAt: '2026-10-16T09:00:00Z' };
    render(<SubscribeDialog onClose={() => {}} />);
    expect(await screen.findByText(/^Tienes un enlace activo desde .*2026\.$/)).toBeInTheDocument();
    expect(screen.getByText(/^Último uso: .*2026.*\.$/)).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Crear enlace' })).toBeNull();
    expect(screen.queryByText(/abc123/)).toBeNull();
  });

  it('omits the last use when the link was never used', async () => {
    status = { active: true, createdAt: '2026-10-15T12:00:00Z', lastUsedAt: null };
    render(<SubscribeDialog onClose={() => {}} />);
    await screen.findByText(/^Tienes un enlace activo/);
    expect(screen.queryByText(/Último uso/)).toBeNull();
  });

  it('asks to confirm before generating a new link, then POSTs and shows it', async () => {
    status = { active: true, createdAt: '2026-10-15T12:00:00Z', lastUsedAt: null };
    render(<SubscribeDialog onClose={() => {}} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Generar un enlace nuevo' }));
    const confirm = await screen.findByRole('alertdialog');
    expect(within(confirm).getByText('El enlace anterior dejará de funcionar en los calendarios donde lo pegaste.')).toBeInTheDocument();
    expect(writes()).toEqual([]);
    await userEvent.click(within(confirm).getByRole('button', { name: 'Generar un enlace nuevo' }));
    expect(await screen.findByDisplayValue(created.url)).toBeInTheDocument();
    expect(writes()).toEqual([{ url: '/bff/tenant/calendar/feed', method: 'POST' }]);
  });

  it('asks to confirm before turning it off, then DELETEs and offers to create again', async () => {
    status = { active: true, createdAt: '2026-10-15T12:00:00Z', lastUsedAt: null };
    render(<SubscribeDialog onClose={() => {}} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Desactivar' }));
    const confirm = await screen.findByRole('alertdialog');
    expect(within(confirm).getByText('Los calendarios donde lo pegaste dejarán de recibir eventos.')).toBeInTheDocument();
    expect(writes()).toEqual([]);
    status = { active: false, createdAt: null, lastUsedAt: null };
    await userEvent.click(within(confirm).getByRole('button', { name: 'Desactivar' }));
    await waitFor(() => expect(writes()).toEqual([{ url: '/bff/tenant/calendar/feed', method: 'DELETE' }]));
    expect(await screen.findByRole('button', { name: 'Crear enlace' })).toBeInTheDocument();
  });

  it('shows the error when the server fails', async () => {
    failWith = 500;
    render(<SubscribeDialog onClose={() => {}} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Crear enlace' }));
    expect(await screen.findByText('No se pudo completar. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(screen.queryByDisplayValue(created.url)).toBeNull();
  });

  it('forgets the created link when the dialog is closed and opened again', async () => {
    status = { active: true, createdAt: '2026-10-16T12:00:00Z', lastUsedAt: null };
    const { unmount } = render(<SubscribeDialog onClose={() => {}} />);
    await userEvent.click(await screen.findByRole('button', { name: 'Generar un enlace nuevo' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Generar un enlace nuevo' }));
    await screen.findByDisplayValue(created.url);
    unmount();
    render(<SubscribeDialog onClose={() => {}} />);
    await screen.findByText(/^Tienes un enlace activo/);
    expect(screen.queryByDisplayValue(created.url)).toBeNull();
  });

  it('calls onClose from the close button', async () => {
    const onClose = vi.fn();
    render(<SubscribeDialog onClose={onClose} />);
    await screen.findByRole('button', { name: 'Crear enlace' });
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar' }));
    expect(onClose).toHaveBeenCalled();
  });

  it('has no axe violations without a link, with the created link and with an active one', async () => {
    const first = render(<SubscribeDialog onClose={() => {}} />);
    await screen.findByRole('button', { name: 'Crear enlace' });
    await expectNoA11yViolations(document.body);
    await userEvent.click(screen.getByRole('button', { name: 'Crear enlace' }));
    await screen.findByDisplayValue(created.url);
    await expectNoA11yViolations(document.body);
    first.unmount();
    status = { active: true, createdAt: '2026-10-15T12:00:00Z', lastUsedAt: '2026-10-16T09:00:00Z' };
    render(<SubscribeDialog onClose={() => {}} />);
    await screen.findByText(/^Tienes un enlace activo/);
    await expectNoA11yViolations(document.body);
  });
});
