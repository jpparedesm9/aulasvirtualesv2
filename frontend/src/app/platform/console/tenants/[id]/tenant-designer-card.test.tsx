/**
 * File: tenant-designer-card.test.tsx
 * Tests of the platform console card that switches the class designer on or off for one institution.
 */
import type { DesignerAccessDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { TenantDesignerCard } from './tenant-designer-card';

const off: DesignerAccessDto = { tenantId: 't1', enabled: false };
const on: DesignerAccessDto = { tenantId: 't1', enabled: true };

let calls: { url: string; method?: string; body: unknown }[];
const mockFetch = (respond: (body: any) => Response = (b) => Response.json({ tenantId: 't1', ...b })) => {
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const body = init?.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ url: String(input), method: init?.method, body });
    return respond(body);
  });
};
const toggle = () => screen.getByRole('switch', { name: 'Diseñador de clases con IA' });

describe('TenantDesignerCard', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('rendersOffByDefaultWithItsBadge', () => {
    render(<TenantDesignerCard tenantId="t1" initial={off} />);
    expect(toggle()).toBeEnabled();
    expect(toggle()).toHaveAttribute('aria-checked', 'false');
    expect(screen.getByText('Desactivado')).toBeInTheDocument();
    expect(screen.queryByText('Activado')).toBeNull();
  });

  it('enablingSendsPutWithEnabledTrueAndShowsSaved', async () => {
    mockFetch();
    render(<TenantDesignerCard tenantId="t1" initial={off} />);
    await userEvent.click(toggle());
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/designer', method: 'PUT', body: { enabled: true } }]));
    expect(await screen.findByText('Diseñador guardado')).toBeInTheDocument();
    expect(toggle()).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByText('Activado')).toBeInTheDocument();
  });

  it('disablingSendsFalse', async () => {
    mockFetch();
    render(<TenantDesignerCard tenantId="t1" initial={on} />);
    expect(screen.getByText('Activado')).toBeInTheDocument();
    await userEvent.click(toggle());
    await waitFor(() => expect(calls).toEqual([{ url: '/bff/platform/tenants/t1/designer', method: 'PUT', body: { enabled: false } }]));
    await waitFor(() => expect(toggle()).toHaveAttribute('aria-checked', 'false'));
    expect(screen.getByText('Desactivado')).toBeInTheDocument();
  });

  it('failedPutShowsTheErrorAndKeepsTheOldState', async () => {
    mockFetch(() => Response.json({ status: 500, code: 'INTERNAL_ERROR' }, { status: 500 }));
    render(<TenantDesignerCard tenantId="t1" initial={off} />);
    await userEvent.click(toggle());
    expect(await screen.findByText(/No se pudo guardar el cambio/)).toBeInTheDocument();
    expect(toggle()).toHaveAttribute('aria-checked', 'false');
    expect(screen.getByText('Desactivado')).toBeInTheDocument();
  });

  it('nullInitialShowsTheLoadError', () => {
    render(<TenantDesignerCard tenantId="t1" initial={null} />);
    expect(screen.getByText(/No se pudo cargar/)).toBeInTheDocument();
    expect(screen.queryByRole('switch')).toBeNull();
  });

  it('noAxeViolations', async () => {
    const { container } = render(<TenantDesignerCard tenantId="t1" initial={off} />);
    await expectNoA11yViolations(container);
  });
});
