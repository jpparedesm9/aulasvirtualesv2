import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { DomainsView } from './domains-view';
import type { DomainView } from '@/lib/api/types';

const domains: DomainView[] = [
  { id: 'd1', hostname: 'demo.aulasvirtuales.cloud', kind: 'SUBDOMAIN', primary: true, verificationStatus: 'VERIFIED', txtRecordName: null, txtRecordValue: null, verifiedAt: '2026-10-06T00:00:00Z' },
  { id: 'd2', hostname: 'aulas.demo.edu', kind: 'CUSTOM', primary: false, verificationStatus: 'PENDING', txtRecordName: '_aulasvirtuales-verify.aulas.demo.edu', txtRecordValue: 'av-verify=abc', verifiedAt: null },
];
const problem = (status: number, code: string, detail: string) => new Response(JSON.stringify({ status, code, detail }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('DomainsView', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows TXT instructions for pending custom domains and a verify-failed callout', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(422, 'DOMAIN_VERIFICATION_FAILED', 'No se encontró el registro TXT esperado en aulas.demo.edu.'));
    render(<DomainsView initial={domains} />);
    expect(screen.getByText('_aulasvirtuales-verify.aulas.demo.edu')).toBeInTheDocument();
    expect(screen.getByText('av-verify=abc')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Verificar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No se encontró el registro TXT');
  });

  it('primary domain has no remove action', () => {
    render(<DomainsView initial={domains} />);
    expect(screen.getAllByRole('button', { name: 'Eliminar' })).toHaveLength(1);
  });

  it('only verified, non-primary domains can become primary', async () => {
    const verified: DomainView = { ...domains[1]!, id: 'd3', hostname: 'aulas.ok.edu', verificationStatus: 'VERIFIED', txtRecordName: null, txtRecordValue: null };
    const list = [domains[0]!, domains[1]!, verified];
    const calls: { url: string; method?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), method: init?.method }); return init?.method === 'POST' ? Response.json({}) : Response.json(list); });
    render(<DomainsView initial={list} />);
    expect(screen.getAllByRole('button', { name: 'Hacer principal' })).toHaveLength(1);
    await userEvent.click(screen.getByRole('button', { name: 'Hacer principal' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/tenant/domains/d3/primary' && c.method === 'POST')).toBe(true));
  });

  it('removes a domain after confirming', async () => {
    const calls: { url: string; method?: string }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => { calls.push({ url: String(input), method: init?.method }); return init?.method === 'DELETE' ? new Response(null, { status: 204 }) : Response.json(domains); });
    render(<DomainsView initial={domains} />);
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar' }));
    expect(await screen.findByText('¿Eliminar aulas.demo.edu?')).toBeInTheDocument();
    await userEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/tenant/domains/d2' && c.method === 'DELETE')).toBe(true));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
  });

  it('shows the empty state with an add action when there are no custom domains', () => {
    render(<DomainsView initial={[domains[0]!]} />);
    expect(screen.getByText('Aún no hay dominios propios')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Añadir dominio' })).toHaveLength(2);
  });
});
