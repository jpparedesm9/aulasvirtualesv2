import { enrolErrorMessage } from './enrol-errors';
import { ApiError } from './problem';

const t = (k: string) => `t:${k}`;

describe('enrolErrorMessage', () => {
  it('traduce COURSE_READ_ONLY (el periodo del curso se cerró con la pantalla abierta)', () => {
    expect(enrolErrorMessage(new ApiError(409, 'COURSE_READ_ONLY', 'raw'), t, 'fb')).toBe('t:courseReadOnly');
  });
  it('sigue traduciendo los códigos de matrícula', () => {
    expect(enrolErrorMessage(new ApiError(409, 'ENROLMENT_FULL', 'raw'), t, 'fb')).toBe('t:selfFull');
  });
  it('deja pasar el mensaje del servidor o usa el respaldo', () => {
    expect(enrolErrorMessage(new ApiError(422, 'VALIDATION', 'Fechas inválidas'), t, 'fb')).toBe('Fechas inválidas');
    expect(enrolErrorMessage(new Error('x'), t, 'fb')).toBe('fb');
  });
});
