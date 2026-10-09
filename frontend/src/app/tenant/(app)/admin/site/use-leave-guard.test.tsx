import { renderHook, act } from '@testing-library/react';
import { useLeaveGuard } from './use-leave-guard';

function link(href: string, attrs: Record<string, string> = {}) {
  const a = document.createElement('a');
  a.href = href;
  for (const [k, v] of Object.entries(attrs)) a.setAttribute(k, v);
  a.textContent = 'x';
  document.body.append(a);
  return a;
}
/** Hace clic y dice si la protección lo detuvo (la sonda va en la misma fase de captura, registrada después de la protección). */
function click(a: HTMLElement, init: MouseEventInit = {}) {
  let prevented = false;
  const probe = (e: Event) => { prevented = e.defaultPrevented; e.preventDefault(); };
  document.addEventListener('click', probe, true);
  a.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, button: 0, ...init }));
  document.removeEventListener('click', probe, true);
  return prevented;
}

describe('useLeaveGuard', () => {
  afterEach(() => { document.body.innerHTML = ''; });

  it('intercepts a plain click on a same-origin link while active and exposes the target', () => {
    const a = link('/admin/users?x=1#top');
    const { result } = renderHook(() => useLeaveGuard(true));
    let prevented = false;
    act(() => { prevented = click(a); });
    expect(prevented).toBe(true);
    expect(result.current.target).toBe('/admin/users?x=1#top');
    act(() => result.current.stay());
    expect(result.current.target).toBeNull();
  });
  it('does nothing when inactive', () => {
    const a = link('/admin/users');
    const { result } = renderHook(() => useLeaveGuard(false));
    expect(click(a)).toBe(false);
    expect(result.current.target).toBeNull();
  });
  it('ignores modified clicks, other targets, downloads, other origins, hash-only links and links inside the canvas', () => {
    renderHook(() => useLeaveGuard(true));
    expect(click(link('/a'), { ctrlKey: true })).toBe(false);
    expect(click(link('/a'), { metaKey: true })).toBe(false);
    expect(click(link('/a'), { button: 1 })).toBe(false);
    expect(click(link('/a', { target: '_blank' }))).toBe(false);
    expect(click(link('/a', { download: '' }))).toBe(false);
    expect(click(link('https://otro.example/a'))).toBe(false);
    expect(click(link('#seccion'))).toBe(false);
    const block = document.createElement('div');
    block.setAttribute('data-canvas-block', 'b1');
    document.body.append(block);
    const inside = document.createElement('a');
    inside.href = '/login';
    block.append(inside);
    expect(click(inside)).toBe(false);
  });
});
