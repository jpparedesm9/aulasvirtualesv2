import type { MaintenanceView } from '@/lib/api/types';
import { fromView, statusOf, validate } from './maintenance-model';

const view = (startsAt: string | null, endsAt: string | null): MaintenanceView =>
  ({ enabled: true, title: { es: 'T' }, message: { es: 'M' }, startsAt, endsAt, showEndsAt: false, platformHold: false, platformHoldMessage: null }) as unknown as MaintenanceView;

describe('validate: fin posterior al inicio a precisión de segundo', () => {
  it('acepta un fin segundos posterior al inicio aunque ambos caigan en el mismo minuto', () => {
    const v = view('2026-10-10T10:00:00Z', '2026-10-10T10:00:30Z');
    const errors = validate(fromView(v), 'es', ['es'], false, v);
    expect(errors['endsAt']).toBeUndefined();
  });

  it('rechaza un fin segundos anterior al inicio en el mismo minuto', () => {
    const v = view('2026-10-10T10:00:30Z', '2026-10-10T10:00:10Z');
    expect(validate(fromView(v), 'es', ['es'], false, v)['endsAt']).toBe('endBeforeStart');
  });

  it('rechaza fin igual al inicio al milisegundo', () => {
    const v = view('2026-10-10T10:00:00.250Z', '2026-10-10T10:00:00.250Z');
    expect(validate(fromView(v), 'es', ['es'], false, v)['endsAt']).toBe('endBeforeStart');
    const w = view('2026-10-10T10:00:00.250Z', '2026-10-10T10:00:00.251Z');
    expect(validate(fromView(w), 'es', ['es'], false, w)['endsAt']).toBeUndefined();
  });

  it('un valor editado (distinto del guardado) se compara con su minuto', () => {
    const v = view('2026-10-10T10:00:30Z', '2026-10-10T10:00:45Z');
    const s = fromView(v);
    const edited = { ...s, endsAt: '2026-10-09T23:59' };      // fin escrito a mano, otro minuto distinto del guardado
    expect(validate(edited, 'es', ['es'], false, v)['endsAt']).toBe('endBeforeStart');
  });

  it('sin referencia guardada compara los valores del formulario', () => {
    const s = { ...fromView(view(null, null)), startsAt: '2026-10-10T10:00', endsAt: '2026-10-10T10:00' };
    expect(validate(s, 'es', ['es'], false)['endsAt']).toBe('endBeforeStart');
    expect(validate({ ...s, endsAt: '2026-10-10T10:01' }, 'es', ['es'], false)['endsAt']).toBeUndefined();
  });
});

describe('statusOf con segundos', () => {
  it('usa el instante guardado con sus segundos', () => {
    const v = view('2026-10-10T10:00:30Z', null);
    const at = Date.parse('2026-10-10T10:00:10Z');
    expect(statusOf(fromView(v), false, at, v).kind).toBe('scheduled');
    expect(statusOf(fromView(v), false, Date.parse('2026-10-10T10:00:31Z'), v).kind).toBe('active');
  });
});
