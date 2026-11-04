import type { MeetingsDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantMeetingsCard } from './tenant-meetings-card';

const off: MeetingsDto = { tenantId: 't1', enabled: false };
const on: MeetingsDto = { tenantId: 't1', enabled: true };

let calls: { url: string; method?: string; body: unknown }[];
const mockFetch = (respond: (body: any) => Response = (b) => Response.json({ tenantId: 't1', ...b })) => {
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
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/meetings', method: 'PUT', body: { enabled: true } }]));
    expect(await screen.findByText('Reuniones guardadas')).toBeInTheDocument();
    expect(toggle()).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByText('Activadas')).toBeInTheDocument();
  });

  it('turning off is allowed even when not configured', async () => {
    mockFetch();
    render(<TenantMeetingsCard tenantId="t1" configured={false} initial={on} />);
    expect(toggle()).toBeEnabled();
    await userEvent.click(toggle());
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/meetings', method: 'PUT', body: { enabled: false } }]));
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

  it('shows a load error when the state could not be read', () => {
    render(<TenantMeetingsCard tenantId="t1" configured initial={null} />);
    expect(screen.getByText(/No se pudo cargar/)).toBeInTheDocument();
    expect(screen.queryByRole('switch')).toBeNull();
  });
});
