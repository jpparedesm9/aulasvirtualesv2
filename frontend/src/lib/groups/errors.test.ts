import { ApiError } from '@/lib/api/problem';
import { groupErrorMessage } from './errors';

const t = (k: string) => `t:${k}`;

describe('groupErrorMessage', () => {
  it('traduce COURSE_READ_ONLY (el periodo del curso se cerró con la pantalla abierta)', () => {
    expect(groupErrorMessage(new ApiError(409, 'COURSE_READ_ONLY', 'raw'), t, 'fb')).toBe('t:COURSE_READ_ONLY');
  });
  it('traduce los códigos conocidos de paralelos', () => {
    for (const code of ['GROUP_NAME_TAKEN', 'GROUP_ID_NUMBER_TAKEN', 'GROUP_MEMBERSHIP_PROTECTED', 'FORBIDDEN']) {
      expect(groupErrorMessage(new ApiError(409, code, 'raw'), t, 'fb')).toBe(`t:${code}`);
    }
  });
  it('deja pasar el mensaje del servidor en los demás códigos', () => {
    expect(groupErrorMessage(new ApiError(422, 'VALIDATION', 'Nombre requerido'), t, 'fb')).toBe('Nombre requerido');
  });
  it('usa el texto de respaldo si no hay mensaje o el error no es de la API', () => {
    expect(groupErrorMessage(new ApiError(500, 'X', ''), t, 'fb')).toBe('fb');
    expect(groupErrorMessage(new Error('x'), t, 'fb')).toBe('fb');
  });
});
