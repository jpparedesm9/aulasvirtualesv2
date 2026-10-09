import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { MaintenanceSignOut } from './maintenance-sign-out';

describe('MaintenanceSignOut', () => {
  afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals(); });

  it('posts the logout and then navigates to /login', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    const assign = vi.fn();
    vi.stubGlobal('location', { pathname: '/maintenance', search: '', assign });
    render(<MaintenanceSignOut />);
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar sesión' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('/login'));
    expect(fetchSpy).toHaveBeenCalledWith('/bff/auth/logout', expect.objectContaining({ method: 'POST' }));
  });

  it('navigates to /login even if the logout request fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockRejectedValue(new Error('offline'));
    const assign = vi.fn();
    vi.stubGlobal('location', { pathname: '/maintenance', search: '', assign });
    render(<MaintenanceSignOut />);
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar sesión' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('/login'));
  });
});
