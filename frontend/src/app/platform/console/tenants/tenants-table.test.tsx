import type { PageResponse, TenantInfo } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantsTable } from './tenants-table';

const tenant = (over: Partial<TenantInfo>): TenantInfo => ({ id: '00000000-0000-4000-8000-000000000001', slug: 'demo', name: 'Demo', status: 'ACTIVE', defaultLocale: 'es', supportedLocales: ['es'], primaryHostname: 'demo.aulasvirtuales.cloud', storage: { publicBaseUrl: '', uploadOrigin: '' }, ...over });
const page = (content: TenantInfo[]): PageResponse<TenantInfo> => ({ content, totalElements: content.length, page: 0, size: 50 });

describe('TenantsTable', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('lists tenants with status badges and links to the detail', () => {
    render(<TenantsTable initial={page([tenant({}), tenant({ id: '00000000-0000-4000-8000-000000000002', slug: 'b', name: 'Beta', status: 'SUSPENDED' })])} page={0} />);
    expect(screen.getByRole('link', { name: 'Demo' })).toHaveAttribute('href', '/console/tenants/00000000-0000-4000-8000-000000000001');
    expect(screen.getByText('Activa')).toBeInTheDocument();
    expect(screen.getByText('Suspendida')).toBeInTheDocument();
  });

  it('shows the empty state', () => {
    render(<TenantsTable initial={page([])} page={0} />);
    expect(screen.getByText('Aún no hay instituciones')).toBeInTheDocument();
  });

  it('suspends after confirming and refetches', async () => {
    const calls: { url: string; method?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method });
      if (init?.method === 'POST') return Response.json(tenant({ status: 'SUSPENDED' }));
      // La lista refleja el estado del servidor: solo cambia tras el POST.
      return Response.json(page([tenant({ status: calls.some((c) => c.method === 'POST') ? 'SUSPENDED' : 'ACTIVE' })]));
    });
    render(<TenantsTable initial={page([tenant({})])} page={0} />);
    await userEvent.click(screen.getByRole('button', { name: /Acciones: Demo/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Suspender' }));
    expect(await screen.findByText('¿Suspender esta institución?')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Suspender' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/platform/tenants/00000000-0000-4000-8000-000000000001/suspend' && c.method === 'POST')).toBe(true));
    expect(await screen.findByText('Suspendida')).toBeInTheDocument();
    expect(screen.queryByText('¿Suspender esta institución?')).toBeNull();
  });

  it('keeps the dialog open and warns when the call fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 500, code: 'X' }), { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    render(<TenantsTable initial={page([tenant({})])} page={0} />);
    await userEvent.click(screen.getByRole('button', { name: /Acciones: Demo/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Suspender' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Suspender' }));
    expect(await screen.findByText('Algo ha fallado. Inténtalo de nuevo.')).toBeInTheDocument();
    expect(screen.getByText('¿Suspender esta institución?')).toBeInTheDocument();
  });
  it('leaves the page clickable after cancelling a dialog opened from the row menu', async () => {
    render(<TenantsTable initial={page([tenant({})])} page={0} />);
    await userEvent.click(screen.getByRole('button', { name: /Acciones: Demo/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Suspender' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(document.body.style.pointerEvents).not.toBe('none'));
  });
});
