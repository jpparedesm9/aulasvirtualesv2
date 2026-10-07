import * as z from 'zod/mini';

// `zod/mini` (en vez de `zod`) por presupuesto de JS: las rutas con formulario no pagan los métodos encadenables ni los locales de zod clásico.
// Los mensajes son claves de i18n que cada formulario traduce al pintar el error.

export const required = () => z.string().check(z.minLength(1, 'required'));
export const newPassword = () => z.string().check(z.minLength(10, 'passwordHint'), z.maxLength(128, 'passwordHint'));
export const passwordsMatch = () => z.refine<{ newPassword: string; confirm: string }>((v) => v.newPassword === v.confirm, { path: ['confirm'], error: 'passwordsDiffer' });
