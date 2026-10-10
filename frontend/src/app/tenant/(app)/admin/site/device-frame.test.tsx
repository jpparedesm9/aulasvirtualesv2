import { act, renderWithProviders as render, screen, userEvent } from '@/test/render';
import { DeviceFrame } from './device-frame';

type Cb = (entries: { target: Element; contentRect: { width: number; height: number } }[]) => void;
const observers: { cb: Cb; els: Element[] }[] = [];
class MockResizeObserver {
  private entry: { cb: Cb; els: Element[] };
  constructor(cb: Cb) { this.entry = { cb, els: [] }; observers.push(this.entry); }
  observe(el: Element) { this.entry.els.push(el); }
  unobserve() {}
  disconnect() { this.entry.els = []; }
}
const emit = (el: Element, width: number, height: number) =>
  act(() => { for (const o of observers) if (o.els.includes(el)) o.cb([{ target: el, contentRect: { width, height } }]); });

beforeEach(() => {
  observers.length = 0;
  vi.stubGlobal('ResizeObserver', MockResizeObserver);
  document.documentElement.style.fontSize = '16px';
});
afterEach(() => vi.unstubAllGlobals());

const parts = () => ({ viewport: screen.getByTestId('device-viewport'), stage: screen.getByTestId('device-stage'), frame: screen.getByTestId('device-frame') });
const scaleOf = (el: HTMLElement) => Number(/scale\(([\d.]+)\)/.exec(el.style.transform)?.[1] ?? NaN);

describe('DeviceFrame', () => {
  it('renders the device at its nominal width and scales it down to the available width (container queries must see the device width)', async () => {
    render(<DeviceFrame><p>x</p></DeviceFrame>);
    const { viewport, frame } = parts();
    await emit(viewport, 560, 0);
    expect(frame.style.width).toBe('75rem');
    expect(scaleOf(frame)).toBeCloseTo(560 / 1200, 3);
    expect(frame.style.transformOrigin).toBe('top left');

    await userEvent.click(screen.getByRole('radio', { name: 'Tableta' }));
    expect(frame.style.width).toBe('48rem');
    expect(scaleOf(frame)).toBeCloseTo(560 / 768, 3);

    await userEvent.click(screen.getByRole('radio', { name: 'Móvil' }));
    expect(frame.style.width).toBe('24rem');
    expect(scaleOf(frame)).toBe(1); // 384px caben en 560px
  });

  it('publishes the scale as --canvas-scale so inner rings can keep a visible width', async () => {
    render(<DeviceFrame><p>x</p></DeviceFrame>);
    const { viewport, frame } = parts();
    await emit(viewport, 600, 0);
    expect(Number(frame.style.getPropertyValue('--canvas-scale'))).toBeCloseTo(0.5, 3);
    await userEvent.click(screen.getByRole('radio', { name: 'Móvil' }));
    expect(Number(frame.style.getPropertyValue('--canvas-scale'))).toBe(1);
  });

  it('does not upscale when the device fits', async () => {
    render(<DeviceFrame><p>x</p></DeviceFrame>);
    await emit(parts().viewport, 2000, 0);
    expect(scaleOf(parts().frame)).toBe(1);
  });

  it('the stage takes the scaled width and height of the content', async () => {
    render(<DeviceFrame><p>x</p></DeviceFrame>);
    const { viewport, stage, frame } = parts();
    await emit(viewport, 600, 0);
    await emit(frame, 1200, 800);
    expect(stage.style.width).toBe('600px');
    expect(stage.style.height).toBe('400px');
    await emit(frame, 1200, 1000);
    expect(stage.style.height).toBe('500px');
  });
});
