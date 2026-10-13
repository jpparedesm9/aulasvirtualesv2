import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook } from '@testing-library/react';
import type { ReactNode } from 'react';
import { useProgressBeacon } from './hooks';

const { sendBeat } = vi.hoisted(() => ({ sendBeat: vi.fn() }));
vi.mock('./api', async (orig) => ({ ...(await orig<typeof import('./api')>()), sendBeat }));

const wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{children}</QueryClientProvider>
);

describe('useProgressBeacon', () => {
  beforeEach(() => { sendBeat.mockReset(); sendBeat.mockResolvedValue({ itemId: 'i1', completed: false, position: 0 }); });

  it('con enabled=false no envía nada', () => {
    const { result, unmount } = renderHook(() => useProgressBeacon('c1', 'i1', false), { wrapper });
    result.current.onTick(0, 100); result.current.onTick(1, 100); result.current.onStop(1);
    unmount();
    expect(sendBeat).not.toHaveBeenCalled();
  });

  it('con enabled=true envía el latido al parar', () => {
    const { result } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    result.current.onTick(0, 100); result.current.onTick(1, 100); result.current.onStop(1);
    expect(sendBeat).toHaveBeenCalledWith('c1', 'i1', { deltaSeconds: 1, position: 1, duration: 100 }, { keepalive: false });
  });
});
