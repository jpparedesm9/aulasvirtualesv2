import type { PlatformHoldDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantMaintenanceCard } from './tenant-maintenance-card';

const off: PlatformHoldDto = { hold: false, message: null };
const problem = (status: number, code: string, detail = '') =>
  Response.json({ type: 'about:blank', title: code, status, code, detail }, { status, headers: { 'content-type': 'application/problem+json' } });

let calls: { url: string; method?: string; body: unknown }[];
const mockPut = (respond: (body: any) => Response = (b) => Response.json(b)) => {
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const body = init?.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ url: String(input), method: init?.method, body });
    return respond(body);
  });
};
const toggle = () => screen.getByRole('switch', { name: 'Mantener esta institución en mantenimiento (retención de plataforma)' });
const save = () => screen.getByRole('button', { name: 'Guardar' });

describe('TenantMaintenanceCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('explains the hold, that the tenant admin cannot lift it and that admins and platform sessions keep access', async () => {
    const { container } = render(<TenantMaintenanceCard tenantId="t1" initial={off} />);
    expect(screen.getByRole('heading', { name: 'Mantenimiento' })).toBeInTheDocument();
    expect(screen.getByText(/Los administradores de la institución y las sesiones de plataforma conservan el acceso/)).toBeInTheDocument();
    expect(toggle()).toHaveAccessibleDescription(/no puede levantar esta retención/);
    await expectNoA11yViolations(container);
  });

  it('puts the hold on with a message and sends the exact body', async () => {
    mockPut();
    render(<TenantMaintenanceCard tenantId="t1" initial={off} />);
    expect(save()).toBeDisabled();
    await userEvent.click(toggle());
    await userEvent.click(screen.getByRole('textbox', { name: /Mensaje para los usuarios/ }));
    await userEvent.paste('Migración **en curso**');
    await userEvent.click(save());
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/maintenance', method: 'PUT', body: { hold: true, message: 'Migración **en curso**' } }]));
    expect(await screen.findByText('Institución en mantenimiento por la plataforma')).toBeInTheDocument();
    expect(toggle()).toBeChecked();
    expect(save()).toBeDisabled();
  });

  it('sends a null message when blank and lifts the hold', async () => {
    mockPut((b) => Response.json(b));
    render(<TenantMaintenanceCard tenantId="t1" initial={{ hold: true, message: 'Antes' }} />);
    await userEvent.click(toggle());
    await userEvent.clear(screen.getByRole('textbox', { name: /Mensaje para los usuarios/ }));
    await userEvent.click(save());
    await waitFor(() => expect(calls[0]!.body).toEqual({ hold: false, message: null }));
    expect(await screen.findByText('Retención de plataforma levantada')).toBeInTheDocument();
  });

  it('rejects an over-long or unsafe message before sending', async () => {
    mockPut();
    render(<TenantMaintenanceCard tenantId="t1" initial={off} />);
    await userEvent.click(toggle());                                                        // el mensaje solo se valida con la retención activa
    const box = screen.getByRole('textbox', { name: /Mensaje para los usuarios/ });
    await userEvent.click(box);
    await userEvent.paste('<script>x</script>');
    expect(screen.getByText(/contiene HTML, enlaces de referencia o un enlace no seguro/)).toBeInTheDocument();
    expect(save()).toBeDisabled();
    await userEvent.clear(box);
    await userEvent.paste('a'.repeat(2001));
    expect(screen.getByText('El mensaje admite hasta 2000 caracteres.')).toBeInTheDocument();
    expect(calls).toEqual([]);
  });

  it('keeps the state and says so when saving fails', async () => {
    mockPut(() => problem(500, 'INTERNAL_ERROR'));
    render(<TenantMaintenanceCard tenantId="t1" initial={off} />);
    await userEvent.click(toggle());
    await userEvent.click(save());
    expect(await screen.findByText(/No se pudo guardar el cambio/)).toBeInTheDocument();
    expect(save()).toBeEnabled();
  });

  it('shows the server validation message on a 422', async () => {
    mockPut(() => problem(422, 'VALIDATION', 'message: unsafe link or markup'));
    render(<TenantMaintenanceCard tenantId="t1" initial={off} />);
    await userEvent.click(toggle());
    await userEvent.click(save());
    expect(await screen.findByText(/contiene HTML, enlaces de referencia o un enlace no seguro/)).toBeInTheDocument();
  });

  it('shows a load error when the state could not be read', async () => {
    const { container } = render(<TenantMaintenanceCard tenantId="t1" initial={null} />);
    expect(screen.getByText(/No se pudo cargar el estado de mantenimiento/)).toBeInTheDocument();
    expect(screen.queryByRole('switch')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('never blocks turning the hold off, even with a stale invalid message', async () => {
    mockPut();
    render(<TenantMaintenanceCard tenantId="t1" initial={{ hold: true, message: '<b>x</b>' }} />);
    await userEvent.click(toggle());
    expect(screen.queryByText(/contiene HTML/)).toBeNull();
    await userEvent.click(save());
    await waitFor(() => expect(calls[0]!.body).toEqual({ hold: false, message: '<b>x</b>' }));
  });

  it('says the platform message replaces the institution message while the hold lasts', () => {
    render(<TenantMaintenanceCard tenantId="t1" initial={off} />);
    expect(screen.getByText(/Es el mensaje que verán los visitantes mientras dure la retención; sustituye al de la institución\./)).toBeInTheDocument();
  });
});
