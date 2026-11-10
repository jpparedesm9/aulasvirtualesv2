import aulas from '@/lib/theme/fixtures/aulas.json';
import type { TenantThemeView, ThemeSummary } from '@/lib/api/types';
import { setTokenAt } from '@/lib/theme/editor';
import { themeTokensSchema } from '@/lib/theme/schema';
import { act, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { useRouter } from 'next/navigation';
import { ThemeEditor } from './theme-editor';

const base = themeTokensSchema.parse(aulas);
const catalog: ThemeSummary[] = [
  { code: 'aulas', name: 'Aulas', description: 'Tema base', tokens: base, enabled: true },
  { code: 'slate', name: 'Slate', description: 'Tema oscuro', tokens: setTokenAt(base, 'colorScheme', 'dark'), enabled: true },
];
const current: TenantThemeView = { themeCode: 'aulas', overrides: {}, logoAssetId: null, faviconAssetId: null, customCss: '', version: 3 };

const problem = (status: number, body: object) => Response.json({ status, ...body }, { status, headers: { 'content-type': 'application/problem+json' } });

describe('ThemeEditor', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('la barra de guardar fija se marca para que el foco no quede tapado por ella', () => {
    const { container } = render(<ThemeEditor catalog={catalog} current={current} />);
    expect(container.querySelector('[data-sticky-actions]')).toContainElement(screen.getByRole('button', { name: 'Guardar' }));
  });

  it('un enlace «Saltar la vista previa» va justo antes del iframe y lleva el foco al botón Guardar', async () => {
    render(<ThemeEditor catalog={catalog} current={current} />);
    const skip = screen.getByRole('link', { name: 'Saltar la vista previa' });
    const frame = screen.getByTitle('Vista previa del tema');
    expect(skip.compareDocumentPosition(frame) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(skip.nextElementSibling).toBe(frame);
    expect(frame).not.toHaveAttribute('tabindex', '-1');
    await userEvent.click(skip);
    expect(screen.getByRole('button', { name: 'Guardar' })).toHaveFocus();
  });

  it('saves only the changed leaves, toasts, revalidates and refreshes the router', async () => {
    const calls: { url: string; method: string; body?: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET', body: init?.body ? JSON.parse(String(init.body)) : undefined });
      return String(input).endsWith('/revalidate') ? new Response(null, { status: 204 }) : Response.json({});
    });
    render(<ThemeEditor catalog={catalog} current={current} />);
    await userEvent.click(screen.getByRole('tab', { name: 'Tokens' }));
    const input = screen.getByLabelText('Acento · default');
    await userEvent.clear(input);
    await userEvent.type(input, '#112233');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls.some((c) => c.url.endsWith('/bff/revalidate'))).toBe(true));
    const put = calls.find((c) => c.method === 'PUT')!;
    expect(put.url).toBe('/bff/tenant/theme');
    expect(put.body).toEqual({ themeCode: 'aulas', overrides: { color: { accent: { default: '#112233' } } }, logoAssetId: null, faviconAssetId: null, customCss: '' });
    expect(calls.find((c) => c.url.endsWith('/bff/revalidate'))?.method).toBe('POST');
    expect(await screen.findByText('Tema guardado')).toBeInTheDocument();
    await waitFor(() => expect(useRouter().refresh).toHaveBeenCalledTimes(1));
  });

  it('does not send an invalid hex: the field stays invalid and nothing is changed', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({}));
    render(<ThemeEditor catalog={catalog} current={current} />);
    await userEvent.click(screen.getByRole('tab', { name: 'Tokens' }));
    const input = screen.getByLabelText('Fondos · app');
    await userEvent.clear(input);
    await userEvent.type(input, '#ggg');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(spy).toHaveBeenCalled());
    const put = spy.mock.calls.find(([, init]) => init?.method === 'PUT')!;
    expect(JSON.parse(String(put[1]!.body)).overrides).toEqual({});
  });

  it('maps THEME_INVALID to the token field and opens the tokens tab; customCss errors open the advanced tab', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(422, { code: 'THEME_INVALID', detail: 'El tema no es válido: color.accent.default: color hex #RRGGBB' }));
    render(<ThemeEditor catalog={catalog} current={current} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('color hex #RRGGBB')).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Tokens' })).toHaveAttribute('data-state', 'active');
    expect(screen.getByLabelText('Acento · default')).toHaveAttribute('aria-invalid', 'true');

    spy.mockResolvedValue(problem(422, { code: 'VALIDATION_ERROR', errors: [{ field: 'customCss', message: 'demasiado largo' }] }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('demasiado largo')).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'CSS avanzado' })).toHaveAttribute('data-state', 'active');
  });

  it('un 422 por contraste pinta todas las rutas devueltas y abre la pestaña de tokens', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(422, { code: 'THEME_INVALID', detail: 'contraste insuficiente', errors: [
      { field: 'color.fg.muted', message: 'contraste 2,1 a 1 sobre bg.surface (mínimo 4,5 a 1)' },
      { field: 'color.fg.link', message: 'contraste 1,5 a 1 sobre bg.app (mínimo 4,5 a 1)' },
    ] }));
    render(<ThemeEditor catalog={catalog} current={current} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('contraste 2,1 a 1 sobre bg.surface (mínimo 4,5 a 1)')).toBeInTheDocument();
    expect(screen.getByText('contraste 1,5 a 1 sobre bg.app (mínimo 4,5 a 1)')).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Tokens' })).toHaveAttribute('data-state', 'active');
  });

  it('corregir el fondo del par quita el error de contraste del primer plano', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(422, { code: 'THEME_INVALID', detail: 'contraste insuficiente', errors: [
      { field: 'color.fg.muted', message: 'contraste 2,1 a 1 sobre bg.surface (mínimo 4,5 a 1)' },
    ] }));
    render(<ThemeEditor catalog={catalog} current={current} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    const muted = await screen.findByLabelText('Textos · muted');
    expect(muted).toHaveAttribute('aria-invalid', 'true');
    // Se arregla editando los fondos (el otro lado del par), no el campo que nombra el error.
    for (const k of ['app', 'surface', 'sunken', 'elevated', 'sidebar']) {
      const bg = screen.getByLabelText(`Fondos · ${k}`);
      await userEvent.clear(bg);
      await userEvent.type(bg, '#ffffff');
    }
    expect(screen.getByLabelText('Textos · muted')).not.toHaveAttribute('aria-invalid');
    expect(screen.queryByText(/sobre bg.surface/)).not.toBeInTheDocument();
  });

  it('un tema que ya incumplía al cargar da aviso; empeorarlo da error', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({}));
    render(<ThemeEditor catalog={catalog} current={{ ...current, overrides: { color: { fg: { muted: '#aaaaaa' } } } }} />);
    await userEvent.click(screen.getByRole('tab', { name: 'Tokens' }));
    const input = screen.getByLabelText('Textos · muted');
    expect(input).not.toHaveAttribute('aria-invalid');
    expect(screen.getAllByText(/mínimo 4,5 a 1/)[0]).toHaveClass('text-status-warning-fg');
    await userEvent.clear(input);
    await userEvent.type(input, '#cccccc');
    expect(input).toHaveAttribute('aria-invalid', 'true');
    await userEvent.clear(input);
    await userEvent.type(input, '#9a9a9a');
    expect(input).not.toHaveAttribute('aria-invalid');
  });

  it('tras guardar una mejora, lo guardado pasa a ser la referencia: un valor entre el antiguo y el nuevo ya es un empeoramiento', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input).endsWith('/revalidate') ? new Response(null, { status: 204 }) : Response.json({})));
    render(<ThemeEditor catalog={catalog} current={{ ...current, overrides: { color: { fg: { muted: '#aaaaaa' } } } }} />);
    await userEvent.click(screen.getByRole('tab', { name: 'Tokens' }));
    const input = screen.getByLabelText('Textos · muted');
    await userEvent.clear(input);
    await userEvent.type(input, '#9a9a9a');
    expect(input).not.toHaveAttribute('aria-invalid');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await screen.findByText('Tema guardado');
    await userEvent.clear(input);
    await userEvent.type(input, '#a4a4a4');
    expect(input).toHaveAttribute('aria-invalid', 'true');
  });

  it('posts the tokens to the preview frame (same origin only) on change and when the frame is ready', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({}));
    render(<ThemeEditor catalog={catalog} current={current} />);
    const frame = screen.getByTitle('Vista previa del tema') as HTMLIFrameElement;
    const post = vi.fn();
    Object.defineProperty(frame, 'contentWindow', { value: { postMessage: post }, configurable: true });
    const ready = (origin: string, source: unknown = frame.contentWindow) => act(() => { window.dispatchEvent(new MessageEvent('message', { data: { type: 'theme-preview-ready' }, origin, source: source as MessageEventSource })); });
    ready('https://evil.example');
    ready(window.location.origin, window);
    expect(post).not.toHaveBeenCalled();
    ready(window.location.origin);
    expect(post).toHaveBeenCalledWith({ type: 'theme-preview', tokens: base }, window.location.origin);

    post.mockClear();
    await userEvent.click(screen.getByRole('tab', { name: 'Tokens' }));
    await userEvent.click(screen.getByRole('radio', { name: 'Oscuro' }));
    await waitFor(() => expect(post).toHaveBeenCalledWith({ type: 'theme-preview', tokens: setTokenAt(base, 'colorScheme', 'dark') }, window.location.origin));
  });

  it('resolves the saved logo URL on mount', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input).endsWith('/tenant/assets/a9/url') ? Response.json({ url: 'https://s3.test/logo.png' }) : Response.json({})));
    render(<ThemeEditor catalog={catalog} current={{ ...current, logoAssetId: 'a9' }} />);
    await userEvent.click(screen.getByRole('tab', { name: 'Marca' }));
    await waitFor(() => expect(document.querySelector('img[src="https://s3.test/logo.png"]')).not.toBeNull());
  });
});
