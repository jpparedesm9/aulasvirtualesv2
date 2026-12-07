import type { MeetingsDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantMeetingsCard } from './tenant-meetings-card';

const off: MeetingsDto = { tenantId: 't1', enabled: false, provider: null, effectiveProvider: 'REALTIMEKIT' };
const on: MeetingsDto = { ...off, enabled: true };

let calls: { url: string; method?: string; body: unknown }[];
const mockFetch = (respond: (body: any) => Response = (b) => Response.json({ tenantId: 't1', ...b, effectiveProvider: b.provider ?? 'REALTIMEKIT' })) => {
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const body = init?.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ url: String(input), method: init?.method, body });
    return respond(body);
  });
};
const toggle = () => screen.getByRole('switch', { name: 'Reuniones en la plataforma' });

describe('TenantMeetingsCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('meetings toggle is disabled when not configured', async () => {
    const { container } = render(<TenantMeetingsCard tenantId="t1" configured={false} initial={off} />);
    expect(toggle()).toBeDisabled();
    expect(toggle()).toHaveAccessibleDescription(/RealtimeKit no está configurado en la plataforma/);
    await expectNoA11yViolations(container);
  });

  it('is enabled and describes the state when configured', () => {
    render(<TenantMeetingsCard tenantId="t1" configured initial={off} />);
    expect(toggle()).toBeEnabled();
    expect(toggle()).toHaveAttribute('aria-checked', 'false');
    expect(screen.getByText('Desactivadas')).toBeInTheDocument();
    expect(screen.queryByText(/no está configurado/)).toBeNull();
  });

  it('enabling sends PUT with enabled true and shows saved', async () => {
    mockFetch();
    render(<TenantMeetingsCard tenantId="t1" configured initial={off} />);
    await userEvent.click(toggle());
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/meetings', method: 'PUT', body: { enabled: true, provider: null } }]));
    expect(await screen.findByText('Reuniones guardadas')).toBeInTheDocument();
    expect(toggle()).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByText('Activadas')).toBeInTheDocument();
  });

  it('turning off is allowed even when not configured', async () => {
    mockFetch();
    render(<TenantMeetingsCard tenantId="t1" configured={false} initial={on} />);
    expect(toggle()).toBeEnabled();
    await userEvent.click(toggle());
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/meetings', method: 'PUT', body: { enabled: false, provider: null } }]));
    await waitFor(() => expect(toggle()).toHaveAttribute('aria-checked', 'false'));
    // Ya apagada y sin configuración de plataforma: ahora sí queda bloqueada para volver a encenderla.
    await waitFor(() => expect(toggle()).toBeDisabled());
  });

  it('keeps the previous state and says so when saving fails', async () => {
    mockFetch(() => Response.json({ status: 500, code: 'INTERNAL_ERROR' }, { status: 500 }));
    render(<TenantMeetingsCard tenantId="t1" configured initial={off} />);
    await userEvent.click(toggle());
    expect(await screen.findByText(/No se pudo guardar el cambio/)).toBeInTheDocument();
    expect(toggle()).toHaveAttribute('aria-checked', 'false');
  });

  it('providerSelectorSendsOverrideAndNullForDefault', async () => {
    mockFetch();
    render(<TenantMeetingsCard tenantId="t1" configured nexoraConfigured initial={on} />);
    const select = screen.getByRole('combobox', { name: 'Proveedor de las reuniones' });
    await userEvent.click(select);
    expect(screen.getByRole('option', { name: 'Por defecto de la plataforma' })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: 'RealtimeKit' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('option', { name: 'Nexora' }));
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/meetings', method: 'PUT', body: { enabled: true, provider: 'NEXORA' } }]));
    expect(await screen.findByText('Proveedor efectivo: Nexora')).toBeInTheDocument();
    expect(select).toHaveTextContent('Nexora');

    await userEvent.click(select);
    await userEvent.click(screen.getByRole('option', { name: 'Por defecto de la plataforma' }));
    await waitFor(() => expect(calls).toHaveLength(2));
    expect(calls[1]!.body).toEqual({ enabled: true, provider: null });
    expect(await screen.findByText('Proveedor efectivo: RealtimeKit')).toBeInTheDocument();
  });

  it('keeps the assigned provider when the switch is toggled', async () => {
    mockFetch();
    render(<TenantMeetingsCard tenantId="t1" configured nexoraConfigured initial={{ ...on, provider: 'NEXORA', effectiveProvider: 'NEXORA' }} />);
    await userEvent.click(toggle());
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/meetings', method: 'PUT', body: { enabled: false, provider: 'NEXORA' } }]));
  });

  it('shows the effective provider', () => {
    render(<TenantMeetingsCard tenantId="t1" configured initial={off} />);
    expect(screen.getByText('Proveedor efectivo: RealtimeKit')).toBeInTheDocument();
  });

  it('says Nexora is not connected when the server answers 409 and keeps the previous provider', async () => {
    mockFetch(() => Response.json({ status: 409, code: 'error.meetings.not-configured', detail: 'Las reuniones en línea no están configuradas en esta plataforma.' },
      { status: 409, headers: { 'content-type': 'application/problem+json' } }));
    render(<TenantMeetingsCard tenantId="t1" configured initial={on} />);
    const select = screen.getByRole('combobox', { name: 'Proveedor de las reuniones' });
    await userEvent.click(select);
    await userEvent.click(screen.getByRole('option', { name: 'Nexora' }));
    expect(await screen.findByText(/Nexora no está conectado en la plataforma/)).toBeInTheDocument();
    expect(select).toHaveTextContent('Por defecto de la plataforma');
    expect(screen.getByText('Proveedor efectivo: RealtimeKit')).toBeInTheDocument();
  });

  it('blocks turning on when the effective provider is Nexora and Nexora is not connected', () => {
    render(<TenantMeetingsCard tenantId="t1" configured nexoraConfigured={false} initial={{ ...off, provider: 'NEXORA', effectiveProvider: 'NEXORA' }} />);
    expect(toggle()).toBeDisabled();
    expect(toggle()).toHaveAccessibleDescription(/Nexora no está conectado en la plataforma/);
  });

  it('shows a load error when the state could not be read', () => {
    render(<TenantMeetingsCard tenantId="t1" configured initial={null} />);
    expect(screen.getByText(/No se pudo cargar/)).toBeInTheDocument();
    expect(screen.queryByRole('switch')).toBeNull();
  });
});
