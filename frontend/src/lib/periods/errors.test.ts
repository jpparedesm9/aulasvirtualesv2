import { ApiError } from '@/lib/api/problem';
import { periodErrorMessage } from './errors';

const t = (k: string) => `t:${k}`;

describe('periodErrorMessage', () => {
  it('traduce COURSE_READ_ONLY (los ajustes de un curso cuyo periodo se cerró)', () => {
    expect(periodErrorMessage(new ApiError(409, 'COURSE_READ_ONLY', 'raw'), t, 'fb')).toBe('t:COURSE_READ_ONLY');
  });
  it('traduce los códigos conocidos de periodos', () => {
    for (const code of ['PERIOD_NAME_TAKEN', 'PERIOD_IN_USE', 'PERIOD_CLOSED', 'FORBIDDEN']) {
      expect(periodErrorMessage(new ApiError(409, code, 'raw'), t, 'fb')).toBe(`t:${code}`);
    }
  });
  it('deja pasar el mensaje del servidor en los demás códigos', () => {
    expect(periodErrorMessage(new ApiError(422, 'VALIDATION', 'La fecha de fin es anterior'), t, 'fb')).toBe('La fecha de fin es anterior');
  });
  it('usa el texto de respaldo si no hay mensaje o el error no es de la API', () => {
    expect(periodErrorMessage(new ApiError(500, 'X', ''), t, 'fb')).toBe('fb');
    expect(periodErrorMessage(new Error('x'), t, 'fb')).toBe('fb');
  });
});
