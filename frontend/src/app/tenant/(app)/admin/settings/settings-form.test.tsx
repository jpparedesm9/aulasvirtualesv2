import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { SettingsForm } from './settings-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const initial = { name: 'Demo', defaultLocale: 'es', supportedLocales: ['es', 'en'], settings: { password: { minLength: 12 } } };

describe('SettingsForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('saves name and locales and re-sends the current settings untouched', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json({}); });
    render(<SettingsForm initial={initial} />);
    const name = screen.getByLabelText(/Nombre/);
    await userEvent.clear(name);
    await userEvent.type(name, 'Instituto Demo');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({ name: 'Instituto Demo', defaultLocale: 'es', supportedLocales: ['es', 'en'], settings: { password: { minLength: 12 } } });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
  });

  it('does not allow removing the default language from the available ones', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<SettingsForm initial={initial} />);
    await userEvent.click(screen.getByRole('checkbox', { name: 'Español' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('El idioma por defecto debe estar entre los disponibles')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });
});
