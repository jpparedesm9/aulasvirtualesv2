import { act, renderHook } from '@testing-library/react';
import * as z from 'zod/mini';
import { useApiForm } from './use-api-form';
import { ApiError } from '@/lib/api/problem';

const schema = z.object({ name: z.string() });
const setup = (error: unknown) => renderHook(() => useApiForm({ schema, defaultValues: { name: 'Ada' }, fallbackError: 'Sin conexión', mutate: async () => { throw error; } }));
const submit = async (r: ReturnType<typeof setup>) => { await act(async () => { await r.result.current.onSubmit(); }); };

describe('useApiForm', () => {
  it('maps a field error onto a registered field without a form-level error', async () => {
    const r = setup(new ApiError(422, 'VALIDATION', 'Datos inválidos', { name: 'Demasiado largo' }));
    await submit(r);
    expect(r.result.current.form.getFieldState('name').error?.message).toBe('Demasiado largo');
    expect(r.result.current.formError).toBeNull();
  });

  it('shows the form-level error when none of the field errors belongs to the form', async () => {
    const r = setup(new ApiError(422, 'VALIDATION', 'Datos inválidos', { timezone: 'Zona no válida' }));
    await submit(r);
    expect(r.result.current.formError).toBe('Datos inválidos');
  });

  it('falls back to the code, then to the localized fallback for non-API errors', async () => {
    const a = renderHook(() => useApiForm({ schema, defaultValues: { name: 'Ada' }, mutate: async () => { throw new ApiError(500, 'HTTP_500', ''); } }));
    await act(async () => { await a.result.current.onSubmit(); });
    expect(a.result.current.formError).toBe('HTTP_500');
    const b = setup(new TypeError('Failed to fetch'));
    await submit(b);
    expect(b.result.current.formError).toBe('Sin conexión');
  });

  it('clears the previous form error on a new submit', async () => {
    let fail = true;
    const r = renderHook(() => useApiForm({ schema, defaultValues: { name: 'Ada' }, mutate: async () => { if (fail) throw new ApiError(400, 'X', 'Falló'); } }));
    await act(async () => { await r.result.current.onSubmit(); });
    expect(r.result.current.formError).toBe('Falló');
    fail = false;
    await act(async () => { await r.result.current.onSubmit(); });
    expect(r.result.current.formError).toBeNull();
  });
});
