import type { MaintenanceView } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent as ue, waitFor, within } from '@/test/render';
import { useRouter } from 'next/navigation';
import { MaintenanceForm } from './maintenance-form';

const NOW = new Date('2026-10-09T12:00:00.000Z');
const view = (over: Partial<MaintenanceView> = {}): MaintenanceView => ({
  enabled: false, title: {}, message: {}, startsAt: null, endsAt: null, showEndsAt: false, platformHold: false, platformHoldMessage: null, active: false, ...over,
});
const problem = (status: number, code: string, detail = '') =>
  Response.json({ type: 'about:blank', title: code, status, code, detail }, { status, headers: { 'content-type': 'application/problem+json' } });
const local = (iso: string) => {                       // el valor que mostraría un <input type="datetime-local"> para ese instante
  const d = new Date(iso);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`;
};

interface Call { method: string; path: string; body: any }
let calls: Call[];
let putResponse: (body: any) => Response;
const puts = () => calls.filter((c) => c.method === 'PUT');

beforeEach(() => {
  vi.restoreAllMocks();
  vi.useFakeTimers({ toFake: ['Date'], now: NOW });
  calls = [];
  putResponse = (body) => Response.json({ ...view(), ...body, platformHold: false, platformHoldMessage: null, active: false });
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = new URL(String(input), 'http://x.test');
    const call: Call = { method: init?.method ?? 'GET', path: url.pathname, body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined };
    calls.push(call);
    if (call.path === '/bff/revalidate') return new Response(null, { status: 204 });
    if (call.path === '/bff/tenant/site/maintenance' && call.method === 'PUT') return putResponse(call.body);
    return new Response(null, { status: 404 });
  });
});
afterEach(() => vi.useRealTimers());

const setup = (over: Partial<MaintenanceView> = {}, locales = ['es', 'en'], canBypass = true) =>
  render(<MaintenanceForm initial={view(over)} defaultLocale="es" locales={locales} canBypass={canBypass} />);
const save = () => screen.getByRole('button', { name: 'Guardar cambios' });
const title = () => screen.getByRole('textbox', { name: /^Título/ });
const message = () => screen.getByRole('textbox', { name: /^Mensaje/ });
const start = () => screen.getByLabelText(/^Inicio/);
const end = () => screen.getByLabelText(/^Fin/);
const typeInto = async (el: HTMLElement, text: string) => { await ue.clear(el); await ue.click(el); await ue.paste(text); };
const setDate = (el: HTMLElement, value: string) => {
  // userEvent no escribe en datetime-local: se asigna el valor como lo hace el navegador y se dispara el evento.
  const input = el as HTMLInputElement;
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value);
  input.dispatchEvent(new Event('input', { bubbles: true }));
};

describe('MaintenanceForm', () => {
  it('has no accessibility violations', async () => {
    const { container } = setup({ enabled: true, title: { es: 'Parada' }, message: { es: 'Volvemos pronto' } });
    await expectNoA11yViolations(container);
  });

  it('saves the exact body: locale maps, ISO instants from local time, nulls and showEndsAt', async () => {
    const user = ue.setup({ advanceTimers: () => undefined });
    setup();
    await user.click(screen.getByRole('switch', { name: 'Activar modo mantenimiento' }));
    await user.click(title()); await user.paste('Parada técnica');
    await user.click(message()); await user.paste('Volvemos **pronto**');
    await user.click(screen.getByRole('tab', { name: 'English' }));
    await user.click(title()); await user.paste('Planned downtime');
    setDate(start(), '2026-10-10T08:00');
    setDate(end(), '2026-10-10T10:30');
    await user.click(screen.getByRole('switch', { name: 'Mostrar hora estimada de fin' }));
    await user.click(save());
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]!.path).toBe('/bff/tenant/site/maintenance');
    expect(puts()[0]!.body).toEqual({
      enabled: true,
      title: { es: 'Parada técnica', en: 'Planned downtime' },
      message: { es: 'Volvemos **pronto**' },
      startsAt: new Date('2026-10-10T08:00').toISOString(),
      endsAt: new Date('2026-10-10T10:30').toISOString(),
      showEndsAt: true,
    });
  });

  it('sends nulls for an empty schedule and omits blank locales', async () => {
    setup();
    await ue.click(screen.getByRole('switch', { name: 'Activar modo mantenimiento' }));
    await ue.click(title()); await ue.paste('Parada');
    await ue.click(message()); await ue.paste('Texto');
    await ue.click(save());
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]!.body).toEqual({ enabled: true, title: { es: 'Parada' }, message: { es: 'Texto' }, startsAt: null, endsAt: null, showEndsAt: false });
  });

  it('shows the stored instants as local time and keeps them untouched when not edited', async () => {
    setup({ startsAt: '2026-10-11T08:00:30.000Z', endsAt: '2026-10-11T12:00:00.000Z', title: { es: 'a' }, message: { es: 'b' } });
    expect(start()).toHaveValue(local('2026-10-11T08:00:30.000Z'));
    expect(end()).toHaveValue(local('2026-10-11T12:00:00.000Z'));
    await ue.click(title()); await ue.paste('x');
    await ue.click(save());
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]!.body).toMatchObject({ startsAt: '2026-10-11T08:00:30.000Z', endsAt: '2026-10-11T12:00:00.000Z' });
  });

  it('names the time zone in the schedule labels', () => {
    setup();
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
    expect(start().closest('div')!.textContent).toContain(zone);
    expect(end().closest('div')!.textContent).toContain(zone);
  });

  it('rejects an end that is not after the start, with the backend wording, and does not send', async () => {
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    setDate(start(), '2026-10-10T10:00');
    setDate(end(), '2026-10-10T10:00');
    expect(await screen.findByText('La hora de fin debe ser posterior a la de inicio.')).toBeInTheDocument();
    await ue.click(save());
    expect(puts()).toHaveLength(0);
    setDate(end(), '2026-10-10T10:01');
    await waitFor(() => expect(screen.queryByText('La hora de fin debe ser posterior a la de inicio.')).toBeNull());
  });

  it('requires the default-locale title and message when enabled', async () => {
    setup();
    await ue.click(screen.getByRole('switch', { name: 'Activar modo mantenimiento' }));
    await ue.click(save());
    expect(await screen.findByText('El título es obligatorio en el idioma por defecto.')).toBeInTheDocument();
    expect(screen.getByText('El mensaje es obligatorio en el idioma por defecto.')).toBeInTheDocument();
    expect(puts()).toHaveLength(0);
  });

  it('does not require texts while disabled', async () => {
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    await ue.click(title()); await ue.paste('x');
    await ue.click(save());
    await waitFor(() => expect(puts()).toHaveLength(1));
  });

  it.each([
    ['raw HTML', '<script>alert(1)</script>'],
    ['a reference definition', '[a]: x'],
    ['an unsafe link', '[x](javascript:alert(1))'],
  ])('rejects Markdown with %s', async (_n, text) => {
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    await typeInto(message(), text);
    expect(await screen.findByText(/contiene HTML, enlaces de referencia o un enlace no seguro/)).toBeInTheDocument();
    await ue.click(save());
    expect(puts()).toHaveLength(0);
  });

  it('counts code points in the message and rejects more than 2000', async () => {
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    expect(screen.getByText('1 de 2000 caracteres')).toBeInTheDocument();
    await typeInto(message(), '😀'.repeat(2001));
    expect(screen.getByText('2001 de 2000 caracteres')).toBeInTheDocument();
    expect(screen.getByText('El mensaje admite hasta 2000 caracteres.')).toBeInTheDocument();
    await typeInto(message(), '😀'.repeat(2000));
    expect(screen.queryByText('El mensaje admite hasta 2000 caracteres.')).toBeNull();
  });

  it('limits the title to 200 characters', async () => {
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    await typeInto(title(), 'x'.repeat(201));
    expect(screen.getByText('El título admite hasta 200 caracteres.')).toBeInTheDocument();
  });

  it('maps a 422 to the field it names', async () => {
    putResponse = () => problem(422, 'VALIDATION', 'message.es: unsafe link or markup');
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    await ue.click(title()); await ue.paste('x');
    await ue.click(save());
    expect(await screen.findByText(/contiene HTML, enlaces de referencia o un enlace no seguro/)).toBeInTheDocument();
    expect(message()).toHaveAttribute('aria-invalid', 'true');
    expect(useRouter().refresh).not.toHaveBeenCalled();
  });

  it('maps a 422 on the end date and shows a generic alert for anything else', async () => {
    putResponse = () => problem(422, 'VALIDATION', 'endsAt: must be after startsAt');
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    await ue.click(title()); await ue.paste('x');
    await ue.click(save());
    expect(await screen.findByText('La hora de fin debe ser posterior a la de inicio.')).toBeInTheDocument();
    putResponse = () => problem(500, 'INTERNAL_ERROR');
    await ue.click(save());
    expect(await screen.findByText('No se pudo guardar. Inténtalo de nuevo.')).toBeInTheDocument();
  });

  it('disables Save until something changes, and again after saving', async () => {
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    expect(save()).toBeDisabled();
    await ue.click(title()); await ue.paste('x');
    expect(save()).toBeEnabled();
    await ue.click(save());
    await waitFor(() => expect(save()).toBeDisabled());
  });

  it('after saving: toast, revalidates the site and refreshes the router', async () => {
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    await ue.click(title()); await ue.paste('x');
    await ue.click(save());
    expect(await screen.findByText('Mantenimiento guardado')).toBeInTheDocument();
    await waitFor(() => expect(useRouter().refresh).toHaveBeenCalled());
    expect(calls.map((c) => `${c.method} ${c.path}`)).toEqual(['PUT /bff/tenant/site/maintenance', 'POST /bff/revalidate']);
  });

  describe('platform hold', () => {
    const held = { platformHold: true, platformHoldMessage: 'Migración de datos **en curso**', active: true, title: { es: 'a' }, message: { es: 'b' } };

    it('locks the switch, explains why and shows the platform message read-only', async () => {
      const { container } = setup(held);
      const sw = screen.getByRole('switch', { name: 'Activar modo mantenimiento' });
      expect(sw).toBeDisabled();
      expect(screen.getByText('La plataforma ha puesto esta institución en mantenimiento; solo ella puede levantarlo.')).toBeInTheDocument();
      // en el aviso del formulario y, como ve el público, en la vista previa
      expect(screen.getAllByText('en curso', { selector: 'strong' })).toHaveLength(2);
      expect(screen.queryByRole('textbox', { name: /Mensaje de la plataforma/ })).toBeNull();
      await expectNoA11yViolations(container);
    });

    it('still lets the tenant edit texts and schedule', async () => {
      setup(held);
      await ue.click(title()); await ue.paste('x');
      await ue.click(save());
      await waitFor(() => expect(puts()).toHaveLength(1));
      expect(puts()[0]!.body).toMatchObject({ title: { es: 'ax' } });
    });
  });

  describe('status badge', () => {
    const badge = () => screen.getByTestId('maintenance-status');
    it('is Inactivo when off', () => { setup(); expect(badge()).toHaveTextContent('Inactivo'); });
    it('is Activo ahora when on with no window', () => {
      setup({ enabled: true, title: { es: 'a' }, message: { es: 'b' } });
      expect(badge()).toHaveTextContent('Activo ahora');
    });
    it('is Activo ahora inside the window and at its start', () => {
      setup({ enabled: true, startsAt: NOW.toISOString(), endsAt: '2026-10-09T13:00:00.000Z', title: { es: 'a' }, message: { es: 'b' } });
      expect(badge()).toHaveTextContent('Activo ahora');
    });
    it('is Programado para <date> before the start', () => {
      setup({ enabled: true, startsAt: '2026-10-10T08:00:00.000Z', title: { es: 'a' }, message: { es: 'b' } });
      expect(badge().textContent).toMatch(/^Programado para .*2026/);
    });
    it('is Vencido once the end has passed (end is exclusive)', () => {
      setup({ enabled: true, endsAt: NOW.toISOString(), title: { es: 'a' }, message: { es: 'b' } });
      expect(badge()).toHaveTextContent('Vencido');
    });
    it('is Impuesto por la plataforma on hold, whatever the form says', () => {
      setup({ platformHold: true, active: true });
      expect(badge()).toHaveTextContent('Impuesto por la plataforma');
    });
    it('follows the form as you edit it', async () => {
      setup({ title: { es: 'a' }, message: { es: 'b' } });
      await ue.click(screen.getByRole('switch', { name: 'Activar modo mantenimiento' }));
      expect(badge()).toHaveTextContent('Activo ahora');
      setDate(end(), local('2026-10-09T11:00:00.000Z'));
      await waitFor(() => expect(badge()).toHaveTextContent('Vencido'));
    });
  });

  it('only allows showing the end time when an end is set', async () => {
    setup({ title: { es: 'a' }, message: { es: 'b' } });
    const sw = screen.getByRole('switch', { name: 'Mostrar hora estimada de fin' });
    expect(sw).toBeDisabled();
    setDate(end(), '2026-10-10T10:00');
    await waitFor(() => expect(sw).toBeEnabled());
  });

  describe('preview', () => {
    const preview = () => screen.getByRole('region', { name: 'Vista previa' });
    it('renders the maintenance screen with the current locale text and updates as you type', async () => {
      setup({ title: { es: 'Parada', en: 'Downtime' }, message: { es: 'Volvemos **pronto**', en: 'Back soon' } });
      expect(within(preview()).getByRole('heading', { name: 'Parada' })).toBeInTheDocument();
      expect(within(preview()).getByText('pronto', { selector: 'strong' })).toBeInTheDocument();
      await typeInto(title(), 'Nueva parada');
      expect(within(preview()).getByRole('heading', { name: 'Nueva parada' })).toBeInTheDocument();
      await ue.click(screen.getByRole('tab', { name: 'English' }));
      expect(within(preview()).getByRole('heading', { name: 'Downtime' })).toBeInTheDocument();
    });
    it('falls back to the default-locale text for a locale with none', async () => {
      setup({ title: { es: 'Parada' }, message: { es: 'Texto' } });
      await ue.click(screen.getByRole('tab', { name: 'English' }));
      expect(within(preview()).getByRole('heading', { name: 'Parada' })).toBeInTheDocument();
    });
    it('shows the estimated end only when asked to', async () => {
      setup({ title: { es: 'a' }, message: { es: 'b' }, endsAt: '2026-10-10T10:00:00.000Z', showEndsAt: true });
      expect(within(preview()).getByText(/Volvemos aproximadamente el/)).toBeInTheDocument();
      await ue.click(screen.getByRole('switch', { name: 'Mostrar hora estimada de fin' }));
      expect(within(preview()).queryByText(/Volvemos aproximadamente el/)).toBeNull();
    });
    it('cannot navigate: clicking its link does nothing and the link is not focusable', async () => {
      setup({ title: { es: 'a' }, message: { es: 'b [x](https://example.com)' } });
      const links = within(preview()).getAllByRole('link');
      for (const l of links) {
        const ev = new MouseEvent('click', { bubbles: true, cancelable: true });
        l.dispatchEvent(ev);
        expect(ev.defaultPrevented).toBe(true);
        expect(l.closest('[inert]')).not.toBeNull();
      }
    });
  });

  it('with a single locale there are no tabs', () => {
    setup({}, ['es']);
    expect(screen.queryByRole('tab')).toBeNull();
    expect(title()).toBeInTheDocument();
  });

  describe('local time in the badge', () => {
    const original = process.env.TZ;
    afterEach(() => { if (original === undefined) delete process.env.TZ; else process.env.TZ = original; });

    it.each([['Asia/Tokyo', '17:00', /GMT\+9/], ['America/New_York', '04:00', /GMT-4/]])('shows the schedule in the browser zone (%s) with its label', (zone, hour, label) => {
      process.env.TZ = zone;
      setup({ enabled: true, startsAt: '2026-10-10T08:00:00.000Z', title: { es: 'a' }, message: { es: 'b' } });
      const text = screen.getByTestId('maintenance-status').textContent!;
      expect(text).toContain(hour);
      expect(text).toMatch(label);
      expect(start()).toHaveValue(`2026-10-10T${hour}`);
    });
  });

  describe('lockout warning', () => {
    const on = { title: { es: 'a' }, message: { es: 'b' } };
    it('without bypass, activating now warns and needs an explicit confirmation before saving', async () => {
      setup(on, ['es', 'en'], false);
      await ue.click(screen.getByRole('switch', { name: 'Activar modo mantenimiento' }));
      expect(screen.getByText(/Tu rol no tiene acceso durante el mantenimiento/)).toBeInTheDocument();
      expect(save()).toBeDisabled();
      await ue.click(screen.getByRole('checkbox', { name: 'Entiendo que me bloquearé' }));
      expect(save()).toBeEnabled();
      await ue.click(save());
      await waitFor(() => expect(puts()).toHaveLength(1));
    });
    it('resets the confirmation when the switch is toggled off and on again', async () => {
      setup(on, ['es', 'en'], false);
      const sw = () => screen.getByRole('switch', { name: 'Activar modo mantenimiento' });
      await ue.click(sw());
      await ue.click(screen.getByRole('checkbox', { name: 'Entiendo que me bloquearé' }));
      await ue.click(sw()); await ue.click(sw());
      expect(screen.getByRole('checkbox', { name: 'Entiendo que me bloquearé' })).not.toBeChecked();
      expect(save()).toBeDisabled();
    });
    it('resets the confirmation when the start date moves to the future and back', async () => {
      setup(on, ['es', 'en'], false);
      await ue.click(screen.getByRole('switch', { name: 'Activar modo mantenimiento' }));
      await ue.click(screen.getByRole('checkbox', { name: 'Entiendo que me bloquearé' }));
      setDate(start(), '2026-10-20T08:00');
      await waitFor(() => expect(screen.queryByRole('checkbox', { name: 'Entiendo que me bloquearé' })).toBeNull());
      setDate(start(), '');
      expect(await screen.findByRole('checkbox', { name: 'Entiendo que me bloquearé' })).not.toBeChecked();
      expect(save()).toBeDisabled();
    });
    it('without bypass, a future window or a disabled switch does not warn', async () => {
      setup(on, ['es', 'en'], false);
      expect(screen.queryByText(/Tu rol no tiene acceso/)).toBeNull();
      await ue.click(screen.getByRole('switch', { name: 'Activar modo mantenimiento' }));
      setDate(start(), '2026-10-20T08:00');
      await waitFor(() => expect(screen.queryByText(/Tu rol no tiene acceso/)).toBeNull());
      expect(screen.queryByRole('checkbox', { name: 'Entiendo que me bloquearé' })).toBeNull();
    });
    it('with bypass there is no warning, only the soft info line', async () => {
      setup(on);
      expect(screen.getByText('Los usuarios sin permiso de acceso verán la pantalla de mantenimiento; los administradores seguirán entrando.')).toBeInTheDocument();
      await ue.click(screen.getByRole('switch', { name: 'Activar modo mantenimiento' }));
      expect(screen.queryByText(/Tu rol no tiene acceso/)).toBeNull();
      expect(screen.queryByRole('checkbox')).toBeNull();
    });
  });

  it('clearing the end resets showEndsAt in the state and the body', async () => {
    setup({ title: { es: 'a' }, message: { es: 'b' }, endsAt: '2026-10-10T10:00:00.000Z', showEndsAt: true });
    await ue.clear(end());
    expect(screen.getByRole('switch', { name: 'Mostrar hora estimada de fin' })).not.toBeChecked();
    await ue.click(save());
    await waitFor(() => expect(puts()).toHaveLength(1));
    expect(puts()[0]!.body).toMatchObject({ endsAt: null, showEndsAt: false });
  });

  describe('platform hold extras', () => {
    it('keeps enabled: true in the PUT body while the hold is active', async () => {
      setup({ enabled: true, platformHold: true, platformHoldMessage: 'x', active: true, title: { es: 'a' }, message: { es: 'b' } });
      await ue.click(title()); await ue.paste('z');
      await ue.click(save());
      await waitFor(() => expect(puts()).toHaveLength(1));
      expect(puts()[0]!.body).toMatchObject({ enabled: true });
    });
    it('links the disabled switch to the explanation', () => {
      setup({ platformHold: true, platformHoldMessage: 'x', active: true });
      expect(screen.getByRole('switch', { name: 'Activar modo mantenimiento' })).toHaveAccessibleDescription(/solo ella puede levantarlo/);
    });
    it('previews the platform message (and default title, no end) over the tenant text during a hold', () => {
      setup({ enabled: true, platformHold: true, platformHoldMessage: 'Aviso **de plataforma**', active: true,
        title: { es: 'Parada propia' }, message: { es: 'Mensaje propio' }, endsAt: '2099-01-01T10:00:00Z', showEndsAt: true });
      const region = within(screen.getByRole('region', { name: 'Vista previa' }));
      expect(region.getByText('de plataforma', { selector: 'strong' })).toBeInTheDocument();
      expect(region.queryByText('Mensaje propio')).toBeNull();
      expect(region.getByRole('heading', { name: 'Estamos en mantenimiento' })).toBeInTheDocument();
      expect(region.queryByText(/Volvemos aproximadamente el/)).toBeNull();
    });
    it('keeps previewing the tenant text when the hold has no message', () => {
      setup({ enabled: true, platformHold: true, platformHoldMessage: null, active: true, title: { es: 'Parada propia' }, message: { es: 'Mensaje propio' } });
      const region = within(screen.getByRole('region', { name: 'Vista previa' }));
      expect(region.getByText('Mensaje propio')).toBeInTheDocument();
      expect(region.getByRole('heading', { name: 'Parada propia' })).toBeInTheDocument();
    });
    it('previews the platform message when the tenant has none', () => {
      setup({ platformHold: true, platformHoldMessage: 'Aviso **de plataforma**', active: true, title: { es: 'T' } });
      expect(within(screen.getByRole('region', { name: 'Vista previa' })).getByText('de plataforma', { selector: 'strong' })).toBeInTheDocument();
    });
  });
});
