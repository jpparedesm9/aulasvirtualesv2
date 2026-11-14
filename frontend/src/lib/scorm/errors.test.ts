import { ApiError } from '@/lib/api/problem';
import { UnsupportedFileTypeError } from '@/lib/material/unsupported-file-type';
import es from '../../../messages/es.json';
import en from '../../../messages/en.json';
import { failureReasonText, FAILURE_REASONS, fieldProblems, scormErrorMessage } from './errors';

const t = (key: string, values?: Record<string, string | number>) => `${key}${values ? JSON.stringify(values) : ''}`;
const err = (status: number, code: string, extra: Record<string, unknown> = {}) => new ApiError(status, code, '', {}, { status, code, ...extra } as never);

describe('scormErrorMessage', () => {
  it('traduce los códigos de SCORM y los comunes', () => {
    for (const code of ['SCORM_UNAVAILABLE', 'SCORM_NOT_READY', 'SCORM_NOT_OPEN', 'SCORM_NO_ATTEMPTS_LEFT', 'SCORM_STALE_COMMIT', 'SCORM_ATTEMPT_FINISHED', 'COURSE_READ_ONLY', 'ASSET_INVALID', 'QUOTA_EXCEEDED']) {
      expect(scormErrorMessage(err(409, code), t)).toBe(code);
    }
  });
  it('un CONFLICT processing es «ya hay un paquete en proceso»; otro CONFLICT, el genérico de conflicto', () => {
    expect(scormErrorMessage(err(409, 'CONFLICT', { reason: 'processing' }), t)).toBe('processing');
    expect(scormErrorMessage(err(409, 'CONFLICT', { reason: 'replaced' }), t)).toBe('CONFLICT');
  });
  it('UPLOAD_TOO_LARGE lleva el máximo formateado', () => {
    expect(scormErrorMessage(err(413, 'UPLOAD_TOO_LARGE', { maxBytes: 1_048_576 }), t)).toMatch(/^UPLOAD_TOO_LARGE\{"max":"1\.0 MB"\}$/);
    expect(scormErrorMessage(err(413, 'UPLOAD_TOO_LARGE'), t)).toBe('UPLOAD_TOO_LARGE_GENERIC');
  });
  it('un código desconocido o un fallo de red cae en el genérico, sin texto crudo', () => {
    expect(scormErrorMessage(err(500, 'SOMETHING_NEW'), t)).toBe('generic');
    expect(scormErrorMessage(new Error('boom'), t)).toBe('generic');
    expect(scormErrorMessage(new UnsupportedFileTypeError(), t)).toBe('notZip');
  });
  it('lee los errores de campo del 422', () => {
    expect(fieldProblems(err(422, 'VALIDATION', { errors: [{ field: 'closeAt', reason: 'beforeOpen' }, { nope: 1 }] }))).toEqual([{ field: 'closeAt', reason: 'beforeOpen' }]);
  });
});

describe('failureReasonText', () => {
  it('cada código tiene su texto y uno desconocido cae en el genérico', () => {
    expect(FAILURE_REASONS).toHaveLength(10);
    expect(failureReasonText('quota', t)).toBe('quota');
    expect(failureReasonText('algo-nuevo', t)).toBe('unknown');
    expect(failureReasonText(null, t)).toBe('unknown');
  });
  it('es y en tienen los mismos códigos y todos los de errors', () => {
    for (const m of [es, en]) {
      for (const code of FAILURE_REASONS) expect((m.scorm.failure as Record<string, string>)[code]).toBeTruthy();
      for (const code of ['SCORM_UNAVAILABLE', 'SCORM_NOT_READY', 'SCORM_NOT_OPEN', 'SCORM_NO_ATTEMPTS_LEFT', 'SCORM_STALE_COMMIT', 'SCORM_ATTEMPT_FINISHED']) expect((m.scorm.errors as Record<string, string>)[code]).toBeTruthy();
    }
  });
});
