import type { EnrolMethodDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { MethodsPanel } from './methods-panel';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const method = (over: Partial<EnrolMethodDto>): EnrolMethodDto => ({
  id: 'm1', type: 'SELF', name: '', enabled: true, roleCode: 'student', periodSeconds: null, availableFrom: null, availableTo: null,
  hasKey: false, maxEnrolled: null, cohortId: null, expiryAction: 'SUSPEND', removedAction: 'SUSPEND', groupId: null, ...over,
});

const groups = [
  { id: 'g1', name: 'Paralelo A', idNumber: null, description: '', students: 0, teachers: 0 },
  { id: 'g2', name: 'Paralelo B', idNumber: null, description: '', students: 0, teachers: 0 },
];

function mockApi(methods: EnrolMethodDto[], withGroups = false, calls: { url: string; method?: string; body?: string }[] = []) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push({ url, method: init?.method, body: init?.body ? String(init.body) : undefined });
    if (url.endsWith('/groups')) return Response.json(withGroups ? groups : []);
    if (url.includes('/enrol-methods')) return Response.json(methods);
    if (url.includes('/course-roles')) return Response.json([{ code: 'student', name: 'Estudiante', archetype: 'STUDENT' }]);
    return Response.json([]);
  });
}

describe('MethodsPanel', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows a membership method read-only: switch disabled, no edit and no remove', async () => {
    mockApi([method({ id: 'mm', type: 'MEMBERSHIP' })]);
    const { container } = render(<MethodsPanel courseId="c1" canConfigure />);
    expect(await screen.findByText('Habilitado')).toBeInTheDocument();
    expect(screen.getAllByText('Membresía').length).toBeGreaterThan(0);
    expect(screen.getByRole('switch')).toBeDisabled();
    expect(screen.queryByRole('button', { name: /Configurar método/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Eliminar método/ })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('keeps edit and remove for ordinary methods', async () => {
    mockApi([method({ id: 'ms', type: 'SELF' })]);
    render(<MethodsPanel courseId="c1" canConfigure />);
    expect(await screen.findByRole('button', { name: /Configurar método/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Eliminar método/ })).toBeInTheDocument();
    expect(screen.getByRole('switch')).toBeEnabled();
  });

  describe('paralelo de destino', () => {
    const open = async (name: RegExp) => { await userEvent.click(await screen.findByRole('button', { name })); return screen.findByRole('dialog'); };

    it('muestra el nombre del paralelo de destino junto al método', async () => {
      mockApi([method({ id: 'ms', type: 'SELF', groupId: 'g2' })], true);
      render(<MethodsPanel courseId="c1" canConfigure />);
      expect(await screen.findByText(/Paralelo: Paralelo B/)).toBeInTheDocument();
    });

    it('sin paralelos no muestra el paralelo en el método ni lo ofrece en el diálogo', async () => {
      mockApi([method({ id: 'ms', type: 'SELF' })]);
      render(<MethodsPanel courseId="c1" canConfigure />);
      const dlg = await open(/Configurar método/);
      expect(screen.queryByText(/Paralelo:/)).toBeNull();
      expect(within(dlg).queryByRole('combobox', { name: 'Paralelo de destino' })).toBeNull();
    });

    it('ofrece paralelo de destino en auto-matrícula y cohorte, no en el manual', async () => {
      mockApi([method({ id: 'ms', type: 'SELF' }), method({ id: 'mc', type: 'COHORT', cohortId: 'k1' })], true);
      render(<MethodsPanel courseId="c1" canConfigure />);
      const buttons = await screen.findAllByRole('button', { name: /Configurar método/ });
      await userEvent.click(buttons[0]!);
      const dlg = await screen.findByRole('dialog');
      expect(within(dlg).getByRole('combobox', { name: 'Paralelo de destino' })).toBeInTheDocument();
      expect(within(dlg).getByText(/el del método lo sustituye/)).toBeInTheDocument();
      await expectNoA11yViolations(document.body);
    });

    it('añadir un método manual no ofrece paralelo de destino', async () => {
      mockApi([method({ id: 'ms', type: 'SELF' })], true);
      render(<MethodsPanel courseId="c1" canConfigure />);
      const dlg = await open(/^Añadir método/);
      await userEvent.click(within(dlg).getByRole('combobox', { name: 'Método' }));
      await userEvent.click(await screen.findByRole('option', { name: 'Manual' }));
      expect(within(dlg).queryByRole('combobox', { name: 'Paralelo de destino' })).toBeNull();
    });

    it('al editar, elegir un paralelo lo envía y elegir «Sin paralelo de destino» envía clearGroup', async () => {
      const calls: { url: string; method?: string; body?: string }[] = [];
      mockApi([method({ id: 'ms', type: 'SELF', groupId: 'g1' })], true, calls);
      render(<MethodsPanel courseId="c1" canConfigure />);
      const dlg = await open(/Configurar método/);
      const select = within(dlg).getByRole('combobox', { name: 'Paralelo de destino' });
      expect(select).toHaveTextContent('Paralelo A');
      await userEvent.click(select);
      await userEvent.click(await screen.findByRole('option', { name: 'Sin paralelo de destino' }));
      await userEvent.click(within(dlg).getByRole('button', { name: 'Guardar' }));
      await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
      const body = JSON.parse(calls.find((c) => c.method === 'PATCH')!.body!);
      expect(body.clearGroup).toBe(true);
      expect(body.groupId).toBeUndefined();
    });
  });
});
