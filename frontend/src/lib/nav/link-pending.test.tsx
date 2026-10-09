import { renderHook } from '@testing-library/react';
import { Link } from '@/components/ui/link';
import { Breadcrumbs } from '@/components/ui/breadcrumbs';
import { CourseCard } from '@/components/ui/course-card';
import { renderWithProviders as render, screen } from '@/test/render';
import { usePendingNavigation } from './pending';

const { linkStatus } = vi.hoisted(() => ({ linkStatus: { pending: false } }));
vi.mock('next/link', async (original) => ({ ...(await original<typeof import('next/link')>()), useLinkStatus: () => linkStatus }));

describe('every app link reports its pending navigation', () => {
  beforeEach(() => { linkStatus.pending = false; });

  it.each([
    ['ui Link', () => <Link href="/courses">Cursos</Link>],
    ['Breadcrumbs', () => <Breadcrumbs ariaLabel="Ruta" items={[{ label: 'Inicio', href: '/' }, { label: 'Actual' }]} />],
    ['CourseCard', () => <CourseCard href="/courses/1" title="Álgebra" meta="12 lecciones" tag="Mates" cover="iris" />],
  ])('%s: pending only while Next resolves the link', (_name, view) => {
    const { result } = renderHook(() => usePendingNavigation());
    const { unmount } = render(view());
    expect(result.current).toBe(false);
    unmount();
    linkStatus.pending = true;
    render(view());
    expect(result.current).toBe(true);
    expect(screen.getAllByRole('link').length).toBeGreaterThan(0);
  });
});
