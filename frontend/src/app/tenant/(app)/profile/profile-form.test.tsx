import { useRouter } from 'next/navigation';
import { ProfileForm } from './profile-form';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const locales = [{ value: 'es', label: 'Español' }, { value: 'en', label: 'English' }];
const props = { userId: 'u1', displayName: 'Ana Pérez', locale: 'es' as const, timezone: 'America/Guayaquil', locales };

describe('ProfileForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('PATCHes the user, toasts and refreshes; does not touch the locale cookie when unchanged', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ id: 'u1' }));
    render(<ProfileForm {...props} />);
    const name = screen.getByLabelText(/^Nombre/);
    await userEvent.clear(name);
    await userEvent.type(name, 'Ana María');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Perfil guardado')).toBeInTheDocument();
    expect(useRouter().refresh).toHaveBeenCalled();
    expect(spy).toHaveBeenCalledTimes(1);
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/users/u1');
    expect(spy.mock.calls[0]![1]?.method).toBe('PATCH');
    expect(JSON.parse(String(spy.mock.calls[0]![1]?.body))).toEqual({ displayName: 'Ana María', locale: 'es', timezone: 'America/Guayaquil' });
  });

  it('changing the language also updates the UI cookie through /bff/locale', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    render(<ProfileForm {...props} />);
    await userEvent.click(screen.getByRole('combobox', { name: /Idioma/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'English' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(spy).toHaveBeenCalledTimes(2));
    expect(spy.mock.calls[1]![0]).toBe('/bff/locale');
    expect(JSON.parse(String(spy.mock.calls[1]![1]?.body))).toEqual({ locale: 'en' });
  });

  it('a failing /bff/locale after a successful PATCH still toasts success and shows no error', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input) === '/bff/locale' ? new Response(null, { status: 500 }) : Response.json({ id: 'u1' })));
    render(<ProfileForm {...props} />);
    await userEvent.click(screen.getByRole('combobox', { name: /Idioma/ }));
    await userEvent.click(await screen.findByRole('option', { name: 'English' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Perfil guardado')).toBeInTheDocument();
    expect(screen.queryByRole('alert')).toBeNull();
    expect(spy).toHaveBeenCalledTimes(2);
  });

  it('sends an empty timezone when the field is cleared', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ id: 'u1' }));
    render(<ProfileForm {...props} />);
    await userEvent.clear(screen.getByLabelText(/^Zona horaria/));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(spy).toHaveBeenCalledTimes(1));
    expect(JSON.parse(String(spy.mock.calls[0]![1]?.body))).toMatchObject({ timezone: '' });
  });

  it('changing only the zone keeps the UI language, even when it differs from the profile one', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ id: 'u1' }));
    render(<ProfileForm {...props} locale="en" />);
    await userEvent.clear(screen.getByLabelText(/^Zona horaria/));
    await userEvent.type(screen.getByLabelText(/^Zona horaria/), 'Europe/Madrid');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Perfil guardado')).toBeInTheDocument();
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('offers the zone of this device, like the self-service form', async () => {
    vi.spyOn(Intl.DateTimeFormat.prototype, 'resolvedOptions').mockReturnValue({ timeZone: 'Europe/Madrid' } as Intl.ResolvedDateTimeFormatOptions);
    render(<ProfileForm {...props} />);
    await userEvent.click(screen.getByRole('button', { name: 'Usar la de este dispositivo' }));
    expect(screen.getByLabelText(/^Zona horaria/)).toHaveValue('Europe/Madrid');
  });

  it('rejects an invalid time zone without calling the server', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<ProfileForm {...props} />);
    const tz = screen.getByLabelText(/^Zona horaria/);
    await userEvent.clear(tz);
    await userEvent.type(tz, 'Marte/Olympus');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Zona horaria no válida')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it('puts backend field errors on the field', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 422, code: 'VALIDATION', errors: [{ field: 'displayName', message: 'Demasiado largo' }] }), { status: 422, headers: { 'content-type': 'application/problem+json' } }));
    render(<ProfileForm {...props} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Demasiado largo')).toBeInTheDocument();
  });
});
