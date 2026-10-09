import { act, renderWithProviders as render, screen } from '@/test/render';
import { renderHook } from '@testing-library/react';
import { Suspense, use, useState } from 'react';
import { usePendingNavigation } from './pending';
import { NavigateProvider, useNavigate } from './use-navigate';

const { nav } = vi.hoisted(() => ({ nav: { push: vi.fn(), replace: vi.fn() } }));
vi.mock('next/navigation', () => ({ useRouter: () => nav }));

/**
 * Imita a Next: router.push/replace actualiza el estado dentro de la transición y la nueva página «suspende» hasta que llegan sus
 * datos. Mientras tanto la transición sigue pendiente y la pantalla anterior se mantiene.
 */
function Harness({ gate }: { gate: Promise<string> }) {
  const [target, setTarget] = useState<Promise<string> | null>(null);
  const navigate = useNavigate();
  nav.push.mockImplementation(() => setTarget(gate));
  nav.replace.mockImplementation(() => setTarget(gate));
  return (
    <>
      <button onClick={() => navigate.push('/courses')}>ir</button>
      <button onClick={() => navigate.replace('/login')}>reemplazar</button>
      <Suspense fallback={<p>fallback</p>}><Page target={target} /></Suspense>
    </>
  );
}
function Page({ target }: { target: Promise<string> | null }) { return <p>{target ? use(target) : 'pantalla anterior'}</p>; }

describe('useNavigate', () => {
  it('keeps the navigation pending (and the old screen) until the new page is ready, for push and replace', async () => {
    let arrive: (v: string) => void = () => undefined;
    const gate = new Promise<string>((resolve) => { arrive = resolve; });
    const { result } = renderHook(() => usePendingNavigation());
    render(<NavigateProvider><Harness gate={gate} /></NavigateProvider>);
    expect(result.current).toBe(false);
    await act(async () => { screen.getByText('ir').click(); });
    expect(nav.push).toHaveBeenCalledWith('/courses');
    expect(result.current).toBe(true);
    expect(screen.getByText('pantalla anterior')).toBeInTheDocument();     // sin fallback: la página anterior sigue visible
    expect(screen.queryByText('fallback')).toBeNull();
    await act(async () => { arrive('pantalla nueva'); await gate; });
    expect(screen.getByText('pantalla nueva')).toBeInTheDocument();
    expect(result.current).toBe(false);
  });

  it('replace goes through the router too', async () => {
    const gate = Promise.resolve('x');
    render(<NavigateProvider><Harness gate={gate} /></NavigateProvider>);
    await act(async () => { screen.getByText('reemplazar').click(); });
    expect(nav.replace).toHaveBeenCalledWith('/login');
  });

  it('stays pending when the component that triggered it unmounts right away (dialogs and the command palette close on select)', async () => {
    let arrive: (v: string) => void = () => undefined;
    const gate = new Promise<string>((resolve) => { arrive = resolve; });
    nav.push.mockClear();
    function Dialog({ onDone }: { onDone: () => void }) {
      const navigate = useNavigate();
      return <button onClick={() => { navigate.push('/courses'); onDone(); }}>elegir</button>;
    }
    function Shell() {
      const [open, setOpen] = useState(true);
      const [target, setTarget] = useState<Promise<string> | null>(null);
      nav.push.mockImplementation(() => setTarget(gate));
      return <NavigateProvider>{open ? <Dialog onDone={() => setOpen(false)} /> : <p>cerrado</p>}<Suspense fallback={<p>fallback</p>}><Page target={target} /></Suspense></NavigateProvider>;
    }
    const { result } = renderHook(() => usePendingNavigation());
    render(<Shell />);
    await act(async () => { screen.getByText('elegir').click(); });
    expect(screen.getByText('cerrado')).toBeInTheDocument();         // el diálogo ya no existe
    expect(result.current).toBe(true);                                // y la navegación sigue contando como pendiente
    await act(async () => { arrive('pantalla nueva'); await gate; });
    expect(result.current).toBe(false);
  });
});
