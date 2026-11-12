import { ApiError } from '@/lib/api/problem';
import { certificateErrorMessage } from './errors';

const t = (k: string) => `t:${k}`;

describe('certificateErrorMessage', () => {
  it('traduce los códigos conocidos', () => {
    for (const code of ['CERTIFICATE_NO_GRADED_ITEMS', 'CERTIFICATE_INVALID_CONFIG', 'COURSE_READ_ONLY', 'FORBIDDEN',
      'CERTIFICATE_TEMPLATE_IN_USE', 'CERTIFICATE_TEMPLATE_NAME_TAKEN', 'CERTIFICATE_TEMPLATE_IMAGE_INVALID', 'CERTIFICATE_REVOKED', 'CERTIFICATE_ALREADY_ISSUED']) {
      expect(certificateErrorMessage(new ApiError(422, code, 'raw'), t, 'fb')).toBe(`t:${code}`);
    }
  });
  it('deja pasar el mensaje del servidor o usa el respaldo', () => {
    expect(certificateErrorMessage(new ApiError(422, 'VALIDATION', 'Lista vacía'), t, 'fb')).toBe('Lista vacía');
    expect(certificateErrorMessage(new ApiError(500, 'X', ''), t, 'fb')).toBe('fb');
    expect(certificateErrorMessage(new Error('x'), t, 'fb')).toBe('fb');
  });
});
