import { act, fireEvent, render, screen } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import messages from '../../../../../../../messages/es.json';
import { DockedPlayer } from './docked-player';

type Cb = (entries: Partial<IntersectionObserverEntry>[]) => void;
let cb: Cb;
let scrollIntoView: ReturnType<typeof vi.fn>;
let reduced: boolean;
const emit = (isIntersecting: boolean, top: number) => act(() => cb([{ isIntersecting, boundingClientRect: { top } as DOMRectReadOnly }]));
const control = () => ({ currentTime: () => 0, seek: vi.fn(), pause: vi.fn() });

beforeEach(() => {
  reduced = false;
  scrollIntoView = vi.fn();
  HTMLElement.prototype.scrollIntoView = scrollIntoView as never;
  window.matchMedia = ((q: string) => ({ matches: reduced && q.includes('reduce'), addEventListener() {}, removeEventListener() {} })) as never;
  globalThis.IntersectionObserver = class { constructor(c: Cb) { cb = c; } observe() {} disconnect() {} unobserve() {} } as never;
});

const ui = (started: boolean, c = control()) => (
  <NextIntlClientProvider locale="es" messages={messages}>
    <DockedPlayer started={started} control={c}><iframe title="v" data-testid="frame" /></DockedPlayer>
  </NextIntlClientProvider>
);
const docked = () => !!screen.queryByRole('button', { name: 'Volver al vídeo' });

describe('DockedPlayer', () => {
  it('neverDocksBeforeStart', () => {
    render(ui(false)); emit(false, -200);
    expect(docked()).toBe(false);
  });

  it('docksWhenStartedAndOutOfViewAbove_notBelow', () => {
    render(ui(true));
    emit(false, 900); expect(docked()).toBe(false);
    emit(false, -200); expect(docked()).toBe(true);
    emit(true, 10); expect(docked()).toBe(false);
  });

  it('keepsTheSameFrameNodeAcrossStates', () => {
    const { rerender } = render(ui(false));
    const node = screen.getByTestId('frame');
    rerender(ui(true)); emit(false, -200);
    expect(docked()).toBe(true);
    expect(screen.getByTestId('frame')).toBe(node);
    emit(true, 0);
    expect(screen.getByTestId('frame')).toBe(node);
  });

  it('backToVideoScrollsSmoothlyOrInstantlyWithReducedMotion', () => {
    render(ui(true)); emit(false, -200);
    fireEvent.click(screen.getByRole('button', { name: 'Volver al vídeo' }));
    expect(scrollIntoView).toHaveBeenLastCalledWith({ behavior: 'smooth', block: 'center' });
    reduced = true;
    fireEvent.click(screen.getByRole('button', { name: 'Volver al vídeo' }));
    expect(scrollIntoView).toHaveBeenLastCalledWith({ behavior: 'auto', block: 'center' });
  });

  it('closePausesHidesAndRearmsOnReentry', () => {
    const c = control();
    render(ui(true, c)); emit(false, -200);
    fireEvent.click(screen.getByRole('button', { name: 'Cerrar vídeo flotante' }));
    expect(c.pause).toHaveBeenCalledTimes(1);
    expect(docked()).toBe(false);
    emit(false, -300); expect(docked()).toBe(false);
    emit(true, 0); emit(false, -200);
    expect(docked()).toBe(true);
  });

  it('hasNoTransitionClasses', () => {
    render(ui(true)); emit(false, -200);
    expect(screen.getByTestId('frame').parentElement!.className).not.toMatch(/transition|animate-/);
  });

  const slotOf = () => screen.getByTestId('frame').parentElement!.parentElement as HTMLElement;

  it('undockedChildFlowsNaturallyAndHoleKeepsItsHeightWhenDocked', () => {
    render(ui(true));
    const box = screen.getByTestId('frame').parentElement!;
    expect(box.className).not.toMatch(/aspect-video|overflow-hidden|size-full/);
    expect(slotOf().className).not.toMatch(/aspect-video/);
    slotOf().getBoundingClientRect = () => ({ height: 410 }) as DOMRect;
    emit(false, -200);
    expect(slotOf().style.minHeight).toBe('410px');
    emit(true, 0);
    expect(slotOf().style.minHeight).toBe('');
  });

  it('slotHasAnAccessibleName', () => {
    render(ui(true));
    expect(screen.getByRole('group', { name: 'Reproductor de vídeo' })).toBe(slotOf());
  });

  it('barDoesNotSwallowClicksOnlyButtonsDo', () => {
    render(ui(true)); emit(false, -200);
    const bar = screen.getByRole('button', { name: 'Volver al vídeo' }).parentElement!;
    expect(bar.className).toContain('pointer-events-none');
    expect(screen.getByRole('button', { name: 'Volver al vídeo' }).className).toContain('pointer-events-auto');
    expect(screen.getByRole('button', { name: 'Cerrar vídeo flotante' }).className).toContain('pointer-events-auto');
  });

  it('closedClearsWhenScrollingFromAboveToBelow', () => {
    render(ui(true)); emit(false, -200);
    fireEvent.click(screen.getByRole('button', { name: 'Cerrar vídeo flotante' }));
    emit(false, 900); // pasó de «arriba» a «abajo» sin intersectar
    emit(false, -200);
    expect(docked()).toBe(true);
  });

  it('movesFocusToTheSlotOnBackAndClose', () => {
    render(ui(true)); emit(false, -200);
    fireEvent.click(screen.getByRole('button', { name: 'Volver al vídeo' }));
    expect(slotOf()).toHaveFocus();
    (document.activeElement as HTMLElement).blur();
    fireEvent.click(screen.getByRole('button', { name: 'Cerrar vídeo flotante' }));
    expect(slotOf()).toHaveFocus();
  });
});
