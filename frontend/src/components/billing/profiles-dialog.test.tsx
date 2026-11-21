import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import type { BillingProfile, ProfileListing } from '@/lib/billing-profiles/types';
import { ProfilesDialog } from './profiles-dialog';

const ANA: BillingProfile = {
  id: 'p1', label: 'Institución', isDefault: true, updatedAt: '2026-11-21T10:00:00Z',
  data: { idType: 'CEDULA', identification: '1710034065', name: 'Ana Pérez', address: 'Av. Siempre Viva 742', phone: '0991234567', email: 'ana@x.test' },
};
const EMPRESA: BillingProfile = {
  id: 'p2', label: null, isDefault: false, updatedAt: '2026-11-20T10:00:00Z',
  data: { idType: 'RUC', identification: '1791234561001', name: 'Empresa S.A.', address: 'Av. Amazonas 100', phone: '022345678', email: 'facturas@empresa.test' },
};

interface Call { url: string; method: string; body: unknown }
const problem = (status: number, body: object) => new Response(JSON.stringify({ status, ...body }), { status, headers: { 'content-type': 'application/problem+json' } });

/** Responde la lista (mutable: PUT y DELETE la cambian como el servidor) y registra las llamadas. */
function mockApi(initial: BillingProfile[], opts: { put?: () => Response } = {}) {
  let profiles = [...initial];
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input);
    const body = init?.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ url, method, body });
    if (method === 'GET' && url.startsWith('/bff/tenant/billing-profiles?')) return Response.json({ profiles, canSave: true, max: 5 } satisfies ProfileListing);
    const id = url.replace('/bff/tenant/billing-profiles/', '');
    if (method === 'PUT') {
      if (opts.put) return opts.put();
      profiles = profiles.map((p) => (p.id === id ? { ...p, ...body, data: { ...p.data, ...body }, isDefault: body.isDefault || p.isDefault } : (body.isDefault ? { ...p, isDefault: false } : p)));
      return Response.json(profiles.find((p) => p.id === id));
    }
    if (method === 'DELETE') { profiles = profiles.filter((p) => p.id !== id); return new Response(null, { status: 204 }); }
    return problem(404, { code: 'NOT_FOUND' });
  });
  return calls;
}

const open = (scope: 'INSTITUTION' | 'PERSONAL' = 'INSTITUTION') => render(<ProfilesDialog scope={scope} open onOpenChange={() => {}} />);

describe('ProfilesDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lists the profiles of the scope with a masked identification and marks the default', async () => {
    const calls = mockApi([ANA, EMPRESA]);
    open();
    expect(await screen.findByText('Ana Pérez')).toBeInTheDocument();
    expect(calls[0]).toMatchObject({ url: '/bff/tenant/billing-profiles?scope=INSTITUTION', method: 'GET' });
    expect(screen.getByText(/••••••4065 · ana@x\.test/)).toBeInTheDocument();
    expect(screen.queryByText(/1710034065/)).not.toBeInTheDocument();
    expect(screen.getByText('Predeterminado')).toBeInTheDocument();
    expect(screen.getByText('Sin etiqueta')).toBeInTheDocument();
    expect(screen.getByText(/esta institución/)).toBeInTheDocument();
  });

  it('only offers «Usar como predeterminado» on non-default profiles, and says «Solo tú» for personal data', async () => {
    mockApi([ANA, EMPRESA]);
    open('PERSONAL');
    await screen.findByText('Ana Pérez');
    expect(screen.getAllByRole('button', { name: 'Usar como predeterminado' })).toHaveLength(1);
    expect(screen.getByText(/Solo tú los ves/)).toBeInTheDocument();
  });

  it('shows the empty state', async () => {
    mockApi([]);
    open();
    expect(await screen.findByText('No hay datos guardados')).toBeInTheDocument();
  });

  it('marks another profile as default with a PUT', async () => {
    const calls = mockApi([ANA, EMPRESA]);
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Usar como predeterminado' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')).toBeDefined());
    expect(calls.find((c) => c.method === 'PUT')).toMatchObject({ url: '/bff/tenant/billing-profiles/p2', body: { isDefault: true, identification: '1791234561001', idType: 'RUC' } });
    await waitFor(() => expect(screen.getAllByText('Predeterminado')).toHaveLength(1));
  });

  it('edits a profile with a PUT and returns to the list', async () => {
    const calls = mockApi([ANA, EMPRESA]);
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Editar: Institución' }));
    const name = screen.getByLabelText(/Nombre completo/);
    await userEvent.clear(name);
    await userEvent.type(name, '  Ana María Pérez  ');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar cambios' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT')).toBeDefined());
    expect(calls.find((c) => c.method === 'PUT')).toMatchObject({
      url: '/bff/tenant/billing-profiles/p1',
      body: { idType: 'CEDULA', identification: '1710034065', name: 'Ana María Pérez', label: 'Institución', isDefault: true },
    });
    expect(await screen.findByText('Ana María Pérez')).toBeInTheDocument();
  });

  it('validates before sending: a mismatching type is flagged and nothing is sent', async () => {
    const calls = mockApi([ANA]);
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Editar: Institución' }));
    await userEvent.clear(screen.getByLabelText(/Identificación/));
    await userEvent.type(screen.getByLabelText(/Identificación/), '1791234561001');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar cambios' }));
    expect(await screen.findByText('La identificación no corresponde al tipo elegido.')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'PUT')).toBe(false);
  });

  it('shows the field the server rejected and keeps the form', async () => {
    mockApi([ANA], { put: () => problem(422, { code: 'VALIDATION_FAILED', field: 'payer.email' }) });
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Editar: Institución' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar cambios' }));
    expect(await screen.findByText('Introduce un correo válido.')).toBeInTheDocument();
    expect(screen.getByLabelText(/Correo electrónico/)).toBeInvalid();
  });

  it('can cancel editing without sending anything', async () => {
    const calls = mockApi([ANA]);
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Editar: Institución' }));
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    expect(await screen.findByText('Ana Pérez')).toBeInTheDocument();
    expect(calls.some((c) => c.method === 'PUT')).toBe(false);
  });

  it('deletes only after the confirmation', async () => {
    const calls = mockApi([ANA, EMPRESA]);
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Borrar: Empresa S.A.' }));
    const confirm = await screen.findByRole('alertdialog');
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    await userEvent.click(within(confirm).getByRole('button', { name: 'Borrar' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'DELETE')).toMatchObject({ url: '/bff/tenant/billing-profiles/p2' }));
    await waitFor(() => expect(screen.queryByText('Empresa S.A.')).not.toBeInTheDocument());
    expect(screen.getByText('Ana Pérez')).toBeInTheDocument();
  });

  it('does not delete when the confirmation is cancelled', async () => {
    const calls = mockApi([ANA]);
    open();
    await userEvent.click(await screen.findByRole('button', { name: 'Borrar: Institución' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Cancelar' }));
    expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
    expect(screen.getByText('Ana Pérez')).toBeInTheDocument();
  });

  it('has no accessibility violations (list and edit form)', async () => {
    mockApi([ANA, EMPRESA]);
    open();
    await screen.findByText('Ana Pérez');
    await expectNoA11yViolations(document.body);
    await userEvent.click(screen.getByRole('button', { name: 'Editar: Institución' }));
    await screen.findByLabelText(/Nombre completo/);
    await expectNoA11yViolations(document.body);
  });
});
