import { renderWithProviders as render, screen } from '@/test/render';
import { section } from './fixtures';
import { UnitCard } from './unit-card';

vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => '/courses/c1',
  useSearchParams: () => new URLSearchParams(''),
}));

const base = { section: section('s1', 'Funciones lineales', 1, []), percent: 40, context: null, href: '/courses/c1/units/s1', cover: 'iris' as const, timezone: 'UTC' };

describe('UnitCard', () => {
  it('el enlace se nombra con «UNIDAD n» y el título, y el estado queda como descripción accesible', () => {
    render(<UnitCard {...base} state="inProgress" />);
    const link = screen.getByRole('link', { name: /Funciones lineales/ });
    expect(link).toHaveAccessibleDescription(/En curso · 40\s?%/);
  });
  it('una unidad completada anuncia «Completada» al enfocar el enlace', () => {
    render(<UnitCard {...base} percent={100} state="done" />);
    expect(screen.getByRole('link', { name: /Funciones lineales/ })).toHaveAccessibleDescription(/Completada/);
  });
  it('en la vista del editor la insignia de borrador también se anuncia', () => {
    render(<UnitCard {...base} state="available" badge="DRAFT" />);
    expect(screen.getByRole('link', { name: /Funciones lineales/ })).toHaveAccessibleDescription(/Borrador/);
  });
});
