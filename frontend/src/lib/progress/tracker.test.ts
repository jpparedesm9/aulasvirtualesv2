import { describe, expect, it, vi } from 'vitest';
import { ProgressTracker } from './tracker';

describe('ProgressTracker', () => {
  it('acumula solo avances reales de reproducción y envía al llegar al umbral', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    for (let s = 0; s <= 16; s++) t.tick(s, 100);
    expect(send).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 15, position: 15, duration: 100 });
  });

  it('un salto (seek) no suma tiempo', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(1, 100);
    t.tick(60, 100);   // salto de 59 s
    t.stop(60);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 0, position: 60, duration: 100 });
  });

  it('pausa envía lo pendiente una sola vez', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(0); t.tick(1); t.tick(2);
    t.stop(2);
    t.stop(2);
    expect(send).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 2, position: 2, duration: undefined });
  });

  it('ignora duraciones no finitas', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(0, Number.NaN); t.tick(1, Number.POSITIVE_INFINITY);
    t.stop(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 1, position: 1, duration: undefined });
  });
});
