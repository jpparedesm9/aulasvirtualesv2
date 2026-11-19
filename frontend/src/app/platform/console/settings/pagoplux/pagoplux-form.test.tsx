import type { PagoPluxSettings, SettingView } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { PagoPluxForm } from './pagoplux-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const WEBHOOK_URL = 'https://api.aulasvirtuales.cloud/api/webhooks/pagoplux';
const PEPPER = 'app.pagoplux.hash-pepper';
const MISSING_LIST = 'Qué falta para poder cobrar';

const plain = (key: string, value: string | null): SettingView => ({ key, secret: false, set: value !== null, value, last4: null });
const configured: PagoPluxSettings = {
  enabled: true, ready: true, missing: [], webhookUrl: WEBHOOK_URL,
  fields: [
    plain('pagoplux.enabled', 'true'), plain('pagoplux.mode', 'sandbox'),
    plain('pagoplux.establishment_email', 'cobros@aulas.test'), plain('pagoplux.establishment_name', 'Aulas Virtuales'),
    plain('pagoplux.webhook_client_id', 'aulas-webhook'),
    { key: 'pagoplux.webhook_client_secret', secret: true, set: true, value: null, last4: '9f3a' },
    plain('billing.pagoplux_fee_bp', '350'), plain('billing.pagoplux_fee_fixed_cents', '30'), plain('billing.pagoplux_tax_mode', 'BASE0'),
  ],
};
const empty: PagoPluxSettings = {
  enabled: false, ready: false, webhookUrl: WEBHOOK_URL,
  missing: ['pagoplux.establishment_email', 'pagoplux.establishment_name', 'pagoplux.webhook_client_id', 'pagoplux.webhook_client_secret',
    'billing.pagoplux_fee_bp', 'billing.pagoplux_fee_fixed_cents', PEPPER],
  fields: configured.fields.map((f) => ({ ...f, set: false, value: null, last4: null })),
};

const problem = (status: number, code: string, detail: string, extra: Record<string, unknown> = {}) =>
  Response.json({ status, code, detail, ...extra }, { status, headers: { 'content-type': 'application/problem+json' } });

interface Call { url: string; method: string; body: Record<string, unknown> }
/** Registra cada petición (URL, método y cuerpo JSON) y responde con lo que decida `respond`. */
function mockApi(respond: (call: Call) => Response): Call[] {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
    const call = { url: String(url), method: init?.method ?? 'GET', body: JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown> };
    calls.push(call);
    return respond(call);
  });
  return calls;
}

/** El aviso de «no se guardó»: los errores de campo también son role=alert, así que se localiza por su título. */
async function incompleteAlert(): Promise<HTMLElement> {
  const title = await screen.findByText('No se guardó: faltan datos para activar PagoPlux');
  return title.closest('[data-tone]') as HTMLElement;
}

describe('PagoPluxForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('masksSavedSecretAndNeverRendersIt', () => {
    const leaky: PagoPluxSettings = { ...configured, fields: configured.fields.map((f) => (f.secret ? { ...f, value: 'EXPOSED-SECRET-VALUE' } : f)) };
    const { container } = render(<PagoPluxForm initial={leaky} />);
    expect(screen.getByText('••••9f3a')).toBeInTheDocument();
    const secret = screen.getByLabelText(/^Client Secret del webhook/);
    expect(secret).toHaveValue('');
    expect(secret).toHaveAttribute('type', 'password');
    expect(secret).toHaveAttribute('placeholder', '••••9f3a');
    expect(container.innerHTML).not.toContain('EXPOSED-SECRET-VALUE');
  });

  it('sendsSecretOnlyWhenTyped', async () => {
    const calls = mockApi(() => Response.json(configured));
    render(<PagoPluxForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({
      url: '/bff/platform/settings/pagoplux', method: 'PUT',
      body: { enabled: 'true', mode: 'sandbox', establishmentEmail: 'cobros@aulas.test', establishmentName: 'Aulas Virtuales', webhookClientId: 'aulas-webhook',
        feeBp: 350, feeFixedCents: 30, taxMode: 'BASE0' },
    });
    expect(calls[0]!.body).not.toHaveProperty('webhookClientSecret');
    expect(await screen.findByText('PagoPlux guardado')).toBeInTheDocument();
    expect(refresh).toHaveBeenCalledTimes(1);

    await userEvent.type(screen.getByLabelText(/^Client Secret del webhook/), 'clave-nueva-9999');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(2));
    expect(calls[1]!.body).toEqual({ ...calls[0]!.body, webhookClientSecret: 'clave-nueva-9999' });
    // lo escrito no se queda en el formulario tras guardar
    await waitFor(() => expect(screen.getByLabelText(/^Client Secret del webhook/)).toHaveValue(''));
  });

  it('showsMissingFieldsFromTest', async () => {
    const calls = mockApi(() => Response.json({ ok: false, missing: ['pagoplux.webhook_client_secret', 'billing.pagoplux_fee_bp', PEPPER] }));
    render(<PagoPluxForm initial={configured} />);
    expect(screen.queryByRole('list', { name: MISSING_LIST })).not.toBeInTheDocument();
    expect(screen.getByText('Configuración completa')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Probar configuración' }));
    const list = await screen.findByRole('list', { name: MISSING_LIST });
    // solo ajustes del formulario en la lista; la pimienta es una nota de entorno y no un campo
    expect(within(list).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Client Secret del webhook', 'Tarifa porcentual (puntos básicos)']);
    expect(screen.getByText(/APP_PAGOPLUX_HASH_PEPPER/)).toBeInTheDocument();
    expect(screen.getByText('Configuración incompleta')).toBeInTheDocument();
    expect(screen.getByText(/Revisión hecha: falta configuración/)).toBeInTheDocument();
    // la prueba no llama a PagoPlux ni envía los valores del formulario
    expect(calls).toEqual([{ url: '/bff/platform/settings/pagoplux/test', method: 'POST', body: {} }]);
    expect(refresh).not.toHaveBeenCalled();
  });

  it('showsTheCompleteResultOfTheTest', async () => {
    mockApi(() => Response.json({ ok: true, missing: [] }));
    render(<PagoPluxForm initial={{ ...configured, ready: false, missing: ['billing.pagoplux_fee_bp'] }} />);
    expect(screen.getByRole('list', { name: MISSING_LIST })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Probar configuración' }));
    expect(await screen.findByText('Revisión hecha: la configuración guardada está completa.')).toBeInTheDocument();
    expect(screen.queryByRole('list', { name: MISSING_LIST })).not.toBeInTheDocument();
  });

  it('showsWebhookUrlWithCopy', async () => {
    const writeText = vi.fn(async () => {});
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    render(<PagoPluxForm initial={configured} />);
    const group = screen.getByRole('group', { name: 'URL del webhook' });
    expect(within(group).getByText(WEBHOOK_URL)).toBeInTheDocument();
    expect(screen.getByText(/Developers → Web Hook/)).toBeInTheDocument();
    expect(screen.getByText(/Escribe aquí los mismos valores/)).toBeInTheDocument();
    fireEvent.click(within(group).getByRole('button', { name: 'Copiar' }));
    await waitFor(() => expect(writeText).toHaveBeenCalledWith(WEBHOOK_URL));
    expect(await within(group).findByRole('button', { name: 'Copiado' })).toBeInTheDocument();
  });

  it('mapsFieldErrorsFromBackend', async () => {
    mockApi(() => problem(422, 'VALIDATION', 'La solicitud contiene datos inválidos.', {
      errors: [{ field: 'webhookClientId', message: 'tamaño fuera de rango' }, { field: 'pagoplux.establishment_email', message: 'dirección de correo no válida' }],
    }));
    const { container } = render(<PagoPluxForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    const clientId = screen.getByLabelText(/^Client ID del webhook/);
    await waitFor(() => expect(clientId).toHaveAccessibleDescription(/tamaño fuera de rango/));
    expect(clientId).toBeInvalid();
    const email = screen.getByLabelText(/^Correo del establecimiento/);
    expect(email).toHaveAccessibleDescription(/dirección de correo no válida/);
    expect(email).toBeInvalid();
    // con errores de campo no se repite el aviso genérico
    expect(screen.queryByText('La solicitud contiene datos inválidos.')).not.toBeInTheDocument();
    expect(refresh).not.toHaveBeenCalled();
    await expectNoA11yViolations(container);
  });

  it('mapsTheFailedSettingKeyOfTheProblem', async () => {
    mockApi(() => problem(422, 'VALIDATION', 'La tarifa debe estar entre 0 y 2000.', { field: 'billing.pagoplux_fee_bp' }));
    render(<PagoPluxForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(screen.getByLabelText(/^Tarifa porcentual/)).toHaveAccessibleDescription(/La tarifa debe estar entre 0 y 2000/));
    expect(screen.getByLabelText(/^Tarifa porcentual/)).toBeInvalid();
  });

  it('showsAGenericErrorWhenTheBackendNamesNoField', async () => {
    mockApi(() => problem(422, 'VALIDATION', 'La solicitud contiene datos inválidos.'));
    render(<PagoPluxForm initial={configured} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('La solicitud contiene datos inválidos.')).toBeInTheDocument();
    expect(refresh).not.toHaveBeenCalled();
  });

  it('explainsWhenEnablingFailsBecauseSomethingIsMissing', async () => {
    const calls = mockApi(() => problem(422, 'PAGOPLUX_INCOMPLETE', 'No se puede activar PagoPlux: faltan ajustes por completar.', {
      missing: ['pagoplux.webhook_client_secret', 'billing.pagoplux_fee_bp', PEPPER],
    }));
    render(<PagoPluxForm initial={empty} />);
    await userEvent.click(screen.getByRole('switch', { name: 'Cobrar con PagoPlux' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    const alert = await incompleteAlert();
    expect(calls[0]!.body).toMatchObject({ enabled: 'true' });
    expect(within(alert).getByText('No se guardó: faltan datos para activar PagoPlux')).toBeInTheDocument();
    expect(within(alert).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Client Secret del webhook', 'Tarifa porcentual (puntos básicos)']);
    expect(within(alert).getByText(/APP_PAGOPLUX_HASH_PEPPER/)).toBeInTheDocument();
    // cada ajuste que falta se marca en su campo
    expect(screen.getByLabelText(/^Client Secret del webhook/)).toHaveAccessibleDescription(/Obligatorio para activar PagoPlux/);
    expect(screen.getByLabelText(/^Tarifa porcentual/)).toBeInvalid();
    expect(screen.getByLabelText(/^Client ID del webhook/)).not.toBeInvalid();
    expect(screen.getByRole('switch', { name: 'Cobrar con PagoPlux' })).toBeChecked();
    expect(refresh).not.toHaveBeenCalled();
  });

  it('showsThePepperAloneAsAnEnvironmentNote', async () => {
    mockApi(() => problem(422, 'PAGOPLUX_INCOMPLETE', 'No se puede activar PagoPlux: faltan ajustes por completar.', { missing: [PEPPER] }));
    render(<PagoPluxForm initial={{ ...configured, enabled: false, ready: false, missing: [PEPPER] }} />);
    // sin ajustes pendientes no hay lista: solo la nota de la variable de entorno, que no es un campo del formulario
    expect(screen.queryByRole('list', { name: MISSING_LIST })).not.toBeInTheDocument();
    expect(screen.getByText(/Falta la variable APP_PAGOPLUX_HASH_PEPPER en el servidor/)).toBeInTheDocument();
    expect(screen.queryByLabelText(/pepper/i)).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('switch', { name: 'Cobrar con PagoPlux' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    const alert = await incompleteAlert();
    expect(within(alert).getByText('No se guardó: faltan datos para activar PagoPlux')).toBeInTheDocument();
    expect(within(alert).getByText(/APP_PAGOPLUX_HASH_PEPPER/)).toBeInTheDocument();
    // el aviso no se repite como error genérico del formulario
    expect(screen.getAllByRole('alert')).toHaveLength(1);
  });

  it('showsWhetherPagoPluxActuallyChargesAndWarnsWhenItDoesNot', () => {
    const { rerender } = render(<PagoPluxForm initial={configured} />);
    expect(screen.getByText('PagoPlux cobra')).toBeInTheDocument();
    expect(screen.getByText('Interruptor activado')).toBeInTheDocument();
    expect(screen.getByText('Configuración completa')).toBeInTheDocument();
    expect(screen.queryByText('El interruptor está activado, pero PagoPlux no cobra')).not.toBeInTheDocument();

    // interruptor apagado con todo listo: no cobra y no es una advertencia
    rerender(<PagoPluxForm key="off" initial={{ ...configured, enabled: false }} />);
    expect(screen.getByText('PagoPlux no cobra')).toBeInTheDocument();
    expect(screen.getByText('Interruptor apagado')).toBeInTheDocument();
    expect(screen.queryByText('El interruptor está activado, pero PagoPlux no cobra')).not.toBeInTheDocument();

    // interruptor activado pero con algo que falta: PagoPlux está apagado de hecho
    rerender(<PagoPluxForm key="warn" initial={{ ...empty, enabled: true }} />);
    expect(screen.getByText('PagoPlux no cobra')).toBeInTheDocument();
    const warning = screen.getByText('El interruptor está activado, pero PagoPlux no cobra').closest('[data-tone]');
    expect(warning).toHaveAttribute('data-tone', 'warning');
    expect(screen.getByText('Configuración incompleta')).toBeInTheDocument();
  });

  it('leavesTheContractFeesEmptyAndRequiredToEnable', async () => {
    const calls = mockApi(() => Response.json(empty));
    render(<PagoPluxForm initial={empty} />);
    const bp = screen.getByLabelText(/^Tarifa porcentual/);
    const fixed = screen.getByLabelText(/^Tarifa fija/);
    expect(bp).toHaveValue('');
    expect(fixed).toHaveValue('');
    expect(bp).toBeRequired();
    expect(fixed).toBeRequired();
    expect(screen.getByText(/no tienen valor por defecto/)).toBeInTheDocument();
    expect(screen.getByRole('radio', { name: /Base 0/ })).toBeChecked();
    // sin valores no viajan tarifas (el backend no las puede borrar) y el interruptor queda apagado
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toEqual({
      enabled: 'false', mode: 'sandbox', establishmentEmail: '', establishmentName: '', webhookClientId: '', taxMode: 'BASE0',
    });
  });

  it('rejectsFeesOutOfRangeBeforeSending', async () => {
    const calls = mockApi(() => Response.json(configured));
    render(<PagoPluxForm initial={configured} />);
    const bp = screen.getByLabelText(/^Tarifa porcentual/);
    await userEvent.clear(bp);
    await userEvent.type(bp, '2500');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Escribe un entero entre 0 y 2000.')).toBeInTheDocument();
    const fixed = screen.getByLabelText(/^Tarifa fija/);
    await userEvent.clear(fixed);
    await userEvent.type(fixed, '1,5');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Escribe un entero entre 0 y 500.')).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it('sendsTheProductionModeAndTheTaxBaseTheAdminPicked', async () => {
    const calls = mockApi(() => Response.json(configured));
    render(<PagoPluxForm initial={configured} />);
    expect(screen.getByRole('radio', { name: /Sandbox/ })).toBeChecked();
    await userEvent.click(screen.getByRole('radio', { name: /Producción/ }));
    expect(screen.getByText('Con Producción se cobra dinero real.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('radio', { name: /Base 12/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toMatchObject({ mode: 'prod', taxMode: 'BASE12' });
  });

  it('hasNoA11yViolations', async () => {
    const { container, rerender } = render(<PagoPluxForm initial={configured} />);
    await expectNoA11yViolations(container);
    // con el aviso de interruptor activado sin configuración completa y la nota de la pimienta
    rerender(<PagoPluxForm key="warn" initial={{ ...empty, enabled: true }} />);
    await expectNoA11yViolations(container);
  });
});
