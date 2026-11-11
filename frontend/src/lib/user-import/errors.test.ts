import { createTranslator } from 'next-intl';
import es from '../../../messages/es.json';
import en from '../../../messages/en.json';
import { ApiError } from '@/lib/api/problem';
import { userImportErrorMessage } from './errors';

type T = (k: string, v?: Record<string, string | number>) => string;
const t = createTranslator({ locale: 'es', messages: es, namespace: 'userImport' }) as unknown as T;
const tEn = createTranslator({ locale: 'en', messages: en, namespace: 'userImport' }) as unknown as T;
const err = (status: number, code: string, extra: Record<string, unknown> = {}, detail = 'detalle del servidor') => new ApiError(status, code, detail, {}, { status, code, detail, ...extra });

describe('userImportErrorMessage', () => {
  it('IMPORT_BUSY: ya hay una carga en curso', () => {
    expect(userImportErrorMessage(err(409, 'IMPORT_BUSY'), t, 'fallo')).toBe('Ya hay una carga de usuarios en curso; espera a que termine.');
  });

  it('IMPORT_EXCEEDS_PLAN: cuántas caben de cuántas', () => {
    expect(userImportErrorMessage(err(409, 'IMPORT_EXCEEDS_PLAN', { newAccounts: 120, freeSeats: 40 }), t, 'fallo')).toBe('Caben 40 de 120 cuentas nuevas en los cupos libres del plan.');
    expect(userImportErrorMessage(err(409, 'IMPORT_EXCEEDS_PLAN', { newAccounts: 120, freeSeats: 40 }), tEn, 'failed')).toBe('Only 40 of 120 new accounts fit in the free seats of the plan.');
  });

  it('IMPORT_EXCEEDS_PLAN sin cifras: no inventa números', () => {
    expect(userImportErrorMessage(err(409, 'IMPORT_EXCEEDS_PLAN'), t, 'fallo')).toBe('Las cuentas nuevas no caben en los cupos libres del plan.');
  });

  it.each([
    ['too-large', 'El archivo no es válido: pesa más de 2 MB.'],
    ['too-many-rows', 'El archivo no es válido: tiene más de 5000 filas de datos.'],
    ['not-utf8', 'El archivo no es válido: no está en UTF-8 (guárdalo como «CSV UTF-8»).'],
    ['no-header', 'El archivo no es válido: falta la cabecera (la primera línea, con los nombres de las columnas).'],
    ['no-email-column', 'El archivo no es válido: falta la columna «correo» (o «email»).'],
    ['no-valid-rows', 'El archivo no es válido: ninguna fila es válida (revisa la vista previa).'],
  ])('IMPORT_FILE_INVALID con motivo %s', (reason, text) => {
    expect(userImportErrorMessage(err(422, 'IMPORT_FILE_INVALID', { reason }), t, 'fallo')).toBe(text);
  });

  it('IMPORT_FILE_INVALID con un motivo desconocido: texto genérico', () => {
    expect(userImportErrorMessage(err(422, 'IMPORT_FILE_INVALID', { reason: 'otro' }), t, 'fallo')).toBe('El archivo no es válido.');
  });

  it('FORBIDDEN: sin permiso', () => {
    expect(userImportErrorMessage(err(403, 'FORBIDDEN'), t, 'fallo')).toBe('No tienes permiso para importar usuarios.');
  });

  it('otro código: el mensaje del servidor; algo que no es ApiError: el respaldo', () => {
    expect(userImportErrorMessage(err(500, 'INTERNAL'), t, 'fallo')).toBe('detalle del servidor');
    expect(userImportErrorMessage(err(500, 'INTERNAL', {}, ''), t, 'fallo')).toBe('fallo');
    expect(userImportErrorMessage(new Error('red'), t, 'fallo')).toBe('fallo');
  });
});
