import { Home } from 'lucide-react';
import { renderHook } from '@testing-library/react';
import { usePendingNavigation } from '@/lib/nav/pending';
import { renderWithProviders as render, screen } from '@/test/render';
import { NavItem } from './nav-item';

const { linkStatus } = vi.hoisted(() => ({ linkStatus: { pending: false } }));
vi.mock('next/link', async (original) => ({ ...(await original<typeof import('next/link')>()), useLinkStatus: () => linkStatus }));

describe('NavItem', () => {
  beforeEach(() => { linkStatus.pending = false; });
  const item = { href: '/courses', label: 'Cursos', icon: Home };

  it('is plain when its navigation is not pending', () => {
    const { result } = renderHook(() => usePendingNavigation());
    render(<NavItem item={item} active={false} />);
    expect(screen.queryByTestId('nav-item-pending')).toBeNull();
    expect(result.current).toBe(false);
  });

  it('shows a cue and reports the pending navigation while Next resolves the link; the cue fades in after 150 ms', () => {
    linkStatus.pending = true;
    const { result } = renderHook(() => usePendingNavigation());
    render(<NavItem item={item} active={false} />);
    const cue = screen.getByTestId('nav-item-pending');
    expect(cue).toHaveAttribute('aria-hidden', 'true');
    expect(cue.className).toContain('animation-delay:150ms');       // CSS puro: invisible hasta pasar el umbral, como recomienda Next
    expect(result.current).toBe(true);
  });
});
