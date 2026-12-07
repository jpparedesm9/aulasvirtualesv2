import type { NexoraSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { NexoraForm } from './nexora-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const WEBHOOK = 'https://api.aulasvirtuales.cloud/api/webhooks/nexora';
const empty: NexoraSettings = { configured: false, apiKeySet: false, baseUrl: '', webhookUrl: WEBHOOK, connected: false, provider: 'REALTIMEKIT' };
const saved: NexoraSettings = { ...empty, configured: true, apiKeySet: true };

let calls: { url: string; method?: string; body: unknown }[];
/** Answers every request with `respond(url, body)`; the calls (url, method, parsed body) are kept in `calls`. */
const mockFetch = (respond: (url: string, body: any) => Response) => {
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const body = init?.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ url: String(input), method: init?.method, body });
    return respond(String(input), body);
  });
};
const keyField = () => screen.getByLabelText(/^Clave de la API/);

describe('NexoraForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('showsOnlyKeyFieldByDefault', async () => {
    const { container } = render(<NexoraForm initial={saved} />);
    expect(keyField()).toHaveAttribute('type', 'password');
    expect(keyField()).toHaveAttribute('autocomplete', 'new-password');
    expect(keyField()).toHaveValue('');
    expect(keyField()).toHaveAttribute('placeholder', '••••••••');
    expect(screen.getByRole('combobox', { name: 'Proveedor de las reuniones nuevas' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Avanzado' })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByLabelText(/^URL base de Nexora/).closest('[inert]')).not.toBeNull();
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Clave guardada');
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Sin conectar');
    await expectNoA11yViolations(container);
  });

  it('has no placeholder and says so when there is no key yet', () => {
    render(<NexoraForm initial={empty} />);
    expect(keyField()).toHaveAttribute('placeholder', '');
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Sin clave');
    expect(screen.getByRole('button', { name: 'Conectar' })).toBeDisabled();
  });

  it('savesKeyWithoutEchoingIt', async () => {
    mockFetch(() => Response.json(saved));
    const { container } = render(<NexoraForm initial={empty} />);
    await userEvent.type(keyField(), '  nx_clave_de_prueba  ');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));

    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({ url: '/bff/platform/settings/nexora', method: 'PUT', body: { apiKey: 'nx_clave_de_prueba', baseUrl: '', provider: 'REALTIMEKIT' } });
    await waitFor(() => expect(keyField()).toHaveValue(''));
    expect(keyField()).toHaveAttribute('placeholder', '••••••••');
    expect(container.innerHTML).not.toContain('nx_clave_de_prueba');
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('omits the key from the body when none was typed', async () => {
    mockFetch(() => Response.json({ ...saved, provider: 'NEXORA' }));
    render(<NexoraForm initial={saved} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Proveedor de las reuniones nuevas' }));
    await userEvent.click(screen.getByRole('option', { name: 'Nexora' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));

    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toEqual({ baseUrl: '', provider: 'NEXORA' });
    expect(screen.getByText(/las reuniones de Nexora todavía no se graban/i)).toBeInTheDocument();
  });

  it('shows the backend message when saving is rejected', async () => {
    mockFetch(() => Response.json({ status: 422, code: 'error.validation', detail: 'La URL base de Nexora no es válida', field: 'meetings.nexora.base_url' },
      { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<NexoraForm initial={saved} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('La URL base de Nexora no es válida')).toBeInTheDocument();
    expect(refresh).not.toHaveBeenCalled();
  });

  it.each([
    ['TENANT_SUSPENDED', /La cuenta de Nexora está suspendida/],
    ['SERVICE_DISABLED', /El servicio de reuniones está desactivado en Nexora/],
    ['BUDGET_EXCEEDED', /Se agotó el presupuesto de Nexora/],
    ['KEY_SERVICE_MISMATCH', /Esta clave no es del servicio de reuniones/],
    ['INVALID_KEY', /Nexora no reconoce esta clave/],
    ['not-configured', /Falta la clave/],
  ])('testShowsNamedBlockers: %s', async (code, text) => {
    mockFetch(() => Response.json({ ok: false, error: code }));
    render(<NexoraForm initial={saved} />);
    await userEvent.type(keyField(), 'nx_otra_clave');
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));

    const region = await screen.findByTestId('nexora-result');
    await waitFor(() => expect(region).toHaveTextContent(text));
    expect(region).toHaveAttribute('aria-live', 'polite');
    expect(calls).toEqual([{ url: '/bff/platform/settings/nexora/test', method: 'POST', body: { apiKey: 'nx_otra_clave' } }]);
    expect(region).not.toHaveTextContent('nx_otra_clave');
    expect(refresh).not.toHaveBeenCalled();
  });

  it('testShowsNamedBlockers: an unknown code is shown as a generic failure with the code', async () => {
    mockFetch(() => Response.json({ ok: false, error: 'SOMETHING_NEW' }));
    render(<NexoraForm initial={saved} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText(/SOMETHING_NEW/)).toBeInTheDocument();
  });

  it('reports a successful test and clears it when the form changes', async () => {
    mockFetch(() => Response.json({ ok: true, error: null }));
    render(<NexoraForm initial={saved} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    expect(await screen.findByText('La clave es válida y la cuenta puede crear reuniones.')).toBeInTheDocument();
    expect(calls[0]!.body).toEqual({});
    await userEvent.type(keyField(), 'x');
    await waitFor(() => expect(screen.queryByText(/La clave es válida/)).toBeNull());
  });

  it('connectShowsWebhookUrl', async () => {
    mockFetch(() => Response.json({ ok: true, error: null }));
    render(<NexoraForm initial={saved} />);
    expect(screen.queryByRole('group', { name: 'URL del webhook' })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Conectar' }));

    const group = await screen.findByRole('group', { name: 'URL del webhook' });
    expect(group).toHaveTextContent(WEBHOOK);
    expect(calls).toEqual([{ url: '/bff/platform/settings/nexora/connect', method: 'POST', body: undefined }]);
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Conectado');
    expect(screen.getByRole('list', { name: 'Estado' })).not.toHaveTextContent('Sin conectar');
    expect(screen.getByRole('button', { name: 'Copiar' })).toBeInTheDocument();
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('shows the webhook URL of an already connected deployment', () => {
    render(<NexoraForm initial={{ ...saved, connected: true }} />);
    expect(screen.getByRole('group', { name: 'URL del webhook' })).toHaveTextContent(WEBHOOK);
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Conectado');
  });

  it('connect failure shows the named blocker and stays disconnected', async () => {
    mockFetch(() => Response.json({ ok: false, error: 'TENANT_SUSPENDED' }));
    render(<NexoraForm initial={saved} />);
    await userEvent.click(screen.getByRole('button', { name: 'Conectar' }));
    expect(await screen.findByText(/La cuenta de Nexora está suspendida/)).toBeInTheDocument();
    expect(screen.queryByRole('group', { name: 'URL del webhook' })).toBeNull();
    expect(screen.getByRole('list', { name: 'Estado' })).toHaveTextContent('Sin conectar');
    expect(refresh).not.toHaveBeenCalled();
  });

  it('advancedRevealsBaseUrl', async () => {
    mockFetch(() => Response.json({ ...saved, baseUrl: 'https://nexora.example.com' }));
    render(<NexoraForm initial={saved} />);
    const toggle = screen.getByRole('button', { name: 'Avanzado' });
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    const base = screen.getByLabelText(/^URL base de Nexora/);
    expect(base.closest('[inert]')).toBeNull();
    expect(base).toHaveValue('');
    await userEvent.type(base, ' https://nexora.example.com ');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toEqual({ baseUrl: 'https://nexora.example.com', provider: 'REALTIMEKIT' });
  });

  it('proposes the typed base URL when testing', async () => {
    mockFetch(() => Response.json({ ok: true, error: null }));
    render(<NexoraForm initial={saved} />);
    await userEvent.click(screen.getByRole('button', { name: 'Avanzado' }));
    await userEvent.type(screen.getByLabelText(/^URL base de Nexora/), 'https://nexora.example.com');
    await userEvent.click(screen.getByRole('button', { name: 'Probar conexión' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toEqual({ baseUrl: 'https://nexora.example.com' });
  });

  it('warns when Nexora is the default provider but is not connected', () => {
    render(<NexoraForm initial={{ ...saved, provider: 'NEXORA' }} />);
    expect(screen.getByText(/Nexora aún no está conectado/).closest('[data-tone]')).toHaveAttribute('data-tone', 'warning');
  });
});
