import type { MyCourse } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { Dashboard } from './dashboard';

vi.mock('server-only', () => ({}));

const m = vi.hoisted(() => ({ mine: [] as unknown[] }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: async (_p: string, load: (a: string) => Promise<unknown>) => ({ me: { displayName: 'Ana Pérez', capabilities: [] }, access: 'a', data: await load('a') }),
  serverApi: async () => m.mine,
  hasCapability: () => false,
}));
vi.mock('next-intl/server', async () => {
  const es = (await import('../../../../messages/es.json')).default as Record<string, unknown>;
  return {
    getTranslations: async (ns: string) => (key: string, values?: Record<string, string>) => {
      const text = (es[ns] as Record<string, string>)[key] ?? `${ns}.${key}`;
      return text.replace(/\{(\w+)\}/g, (_, k: string) => values?.[k] ?? '');
    },
  };
});
vi.mock('./first-steps', () => ({ FirstSteps: () => null }));

const mc = (id: string, fullName: string, readOnly: boolean): MyCourse => ({
  course: { id, categoryId: null, shortName: id.toUpperCase(), fullName, summary: '', visible: true, startAt: null, endAt: null, periodId: readOnly ? 'p0' : null, readOnly },
  roles: ['student'], endsAt: null,
});

async function renderDashboard() {
  return render(await Dashboard());
}

describe('Dashboard: «Mis cursos»', () => {
  it('los cursos de solo lectura van a «Anteriores», debajo de los demás', async () => {
    m.mine = [mc('c1', 'Matemática', false), mc('c2', 'Curso viejo', true)];
    await renderDashboard();
    const previous = screen.getByRole('region', { name: 'Anteriores' });
    expect(previous).toHaveTextContent('Curso viejo');
    expect(screen.getByRole('region', { name: 'Mis cursos' })).toHaveTextContent('Matemática');
    expect(screen.getByRole('region', { name: 'Mis cursos' })).not.toHaveTextContent('Curso viejo');
  });

  it('sin cursos de solo lectura no hay sección «Anteriores»', async () => {
    m.mine = [mc('c1', 'Matemática', false)];
    await renderDashboard();
    expect(screen.queryByRole('region', { name: 'Anteriores' })).toBeNull();
  });

  it('solo con cursos anteriores no queda vacía la sección principal', async () => {
    m.mine = [mc('c2', 'Curso viejo', true)];
    await renderDashboard();
    expect(screen.getByRole('region', { name: 'Anteriores' })).toHaveTextContent('Curso viejo');
    expect(screen.queryByRole('region', { name: 'Mis cursos' })).toBeNull();
  });

  it('el panel con «Anteriores» pasa axe', async () => {
    m.mine = [mc('c1', 'Matemática', false), mc('c2', 'Curso viejo', true)];
    const { container } = await renderDashboard();
    screen.getByRole('region', { name: 'Anteriores' });
    await expectNoA11yViolations(container);
  });
});
