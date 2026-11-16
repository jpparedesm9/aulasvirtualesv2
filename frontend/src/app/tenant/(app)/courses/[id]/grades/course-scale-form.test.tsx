import type { CourseSettings } from '@/lib/gradebook/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { CourseScaleForm } from './course-scale-form';
import { problem, settings } from './fixtures';

interface Call { method: string; url: string; body: unknown }
const calls: Call[] = [];
/** `current`: lo que devuelve cada lectura (una escritura puede cambiarlo para simular a otra persona). */
let current: CourseSettings;
function mockApi(initial: CourseSettings = settings(), write: (c: Call) => Response = (c) => Response.json({ ...initial, ...(c.body as object), version: 8 })) {
  calls.length = 0;
  current = initial;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const call = { method: String(init?.method ?? 'GET'), url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined };
    calls.push(call);
    return call.method === 'GET' ? Response.json(current) : write(call);
  });
}
const writes = () => calls.filter((c) => c.method !== 'GET');
const show = (canManage = true) => render(<CourseScaleForm courseId="c1" canManage={canManage} />);
const section = () => screen.findByRole('region', { name: 'Escala y nota mínima del curso' });

describe('CourseScaleForm', () => {
  afterEach(() => vi.restoreAllMocks());

  it('muestra lo que se hereda de la institución y manda siempre las dos (nula = hereda)', async () => {
    mockApi(settings({ institutionScale: 10, institutionPassing: 6.5, effectivePassing: 6.5 }));
    show();
    const form = await section();
    expect(within(form).getByText('Rige: escala de 10 · nota mínima 6,50')).toBeInTheDocument();
    const scale = within(form).getByLabelText('Escala');
    expect(scale).toHaveValue('');
    expect(within(scale).getByRole('option', { name: 'Como la institución (sobre 10)' })).toBeInTheDocument();
    const passing = within(form).getByLabelText('Nota mínima para aprobar');
    expect(passing).toHaveAccessibleDescription('Vacía: la de la institución (6,50).');
    await userEvent.type(passing, '8,5');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar escala y nota mínima' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ method: 'PUT', url: '/bff/tenant/courses/c1/gradebook/settings', body: { scale: null, passing: 8.5, version: 7 } });
  });

  it('con otra escala la nota mínima heredada es la de esa escala; volver a heredar manda nulos', async () => {
    mockApi(settings({ scale: 100, passing: 60, effectiveScale: 100, effectivePassing: 60 }));
    show();
    const form = await section();
    expect(within(form).getByLabelText('Escala')).toHaveValue('100');
    const passing = within(form).getByLabelText('Nota mínima para aprobar');
    expect(passing).toHaveValue('60');
    expect(passing).toHaveAccessibleDescription('Vacía: 70,00 (la de la escala de 100).');
    await userEvent.selectOptions(within(form).getByLabelText('Escala'), '');
    await userEvent.clear(passing);
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar escala y nota mínima' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ scale: null, passing: null, version: 7 });
  });

  it('valida la nota mínima en la escala elegida y muestra el 422 del servidor', async () => {
    mockApi(settings(), () => problem(422, { code: 'VALIDATION', errors: [{ field: 'passing', reason: 'out_of_scale' }] }));
    show();
    const form = await section();
    const passing = within(form).getByLabelText('Nota mínima para aprobar');
    await userEvent.type(passing, '11');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar escala y nota mínima' }));
    expect(passing).toHaveAccessibleDescription(/Mayor que 0 y como mucho 10, con hasta 2 decimales/);
    expect(writes()).toHaveLength(0);
    await userEvent.selectOptions(within(form).getByLabelText('Escala'), '100');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar escala y nota mínima' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ scale: 100, passing: 11, version: 7 });
    await waitFor(() => expect(passing).toHaveAccessibleDescription(/fuera de la escala/));
  });

  it('si la institución deja de permitirlo (409) la sección queda de solo lectura y lo explica', async () => {
    mockApi(settings(), () => {
      current = settings({ courseMayOverride: false });       // la relectura ya lo dice
      return problem(409, { code: 'GRADEBOOK_OVERRIDE_FORBIDDEN' });
    });
    show();
    const form = await section();
    await userEvent.selectOptions(within(form).getByLabelText('Escala'), '100');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar escala y nota mínima' }));
    expect(await within(form).findByRole('alert')).toHaveTextContent('La institución no permite que los cursos cambien la escala ni la nota mínima.');
    await waitFor(() => expect(calls.filter((c) => c.method === 'GET')).toHaveLength(2));
    expect(screen.getByRole('region', { name: 'Escala y nota mínima del curso' })).toBeInTheDocument();
    expect(within(form).getByLabelText('Escala')).toBeDisabled();
    expect(within(form).queryByRole('button', { name: 'Guardar escala y nota mínima' })).not.toBeInTheDocument();
  });

  it('si la institución deja de permitirlo y la relectura falla, el aviso sale igual', async () => {
    mockApi(settings(), () => problem(409, { code: 'GRADEBOOK_OVERRIDE_FORBIDDEN' }));
    show();
    const form = await section();
    vi.mocked(globalThis.fetch).mockImplementation(async (input, init) => {
      const call = { method: String(init?.method ?? 'GET'), url: String(input), body: init?.body ? JSON.parse(String(init.body)) : undefined };
      calls.push(call);
      return call.method === 'GET' ? new Response('boom', { status: 503 }) : problem(409, { code: 'GRADEBOOK_OVERRIDE_FORBIDDEN' });
    });
    await userEvent.selectOptions(within(form).getByLabelText('Escala'), '100');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar escala y nota mínima' }));
    expect(await within(form).findByRole('alert')).toHaveTextContent('La institución no permite que los cursos cambien la escala ni la nota mínima.');
    await waitFor(() => expect(calls.filter((c) => c.method === 'GET')).toHaveLength(2));
    expect(within(form).getByRole('alert')).toHaveTextContent('La institución no permite');
  });

  it('un 409 por versión conserva lo escrito y el aviso; el reintento va con la versión vigente', async () => {
    let n = 0;
    mockApi(settings(), (c) => {
      n += 1;
      if (n === 1) { current = settings({ version: 8 }); return problem(409, { code: 'GRADEBOOK_CONFLICT' }); }
      return Response.json({ ...current, ...(c.body as object), version: 9 });
    });
    show();
    const form = await section();
    const passing = within(form).getByLabelText('Nota mínima para aprobar');
    await userEvent.type(passing, '6');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar escala y nota mínima' }));
    expect(await within(form).findByRole('alert')).toHaveTextContent('La estructura del libro cambió mientras tanto');
    await waitFor(() => expect(calls.filter((c) => c.method === 'GET')).toHaveLength(2));
    expect(passing).toHaveValue('6');
    expect(within(form).getByRole('alert')).toHaveTextContent('La estructura del libro cambió mientras tanto');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar escala y nota mínima' }));
    await waitFor(() => expect(writes()).toHaveLength(2));
    expect(writes()[0]!.body).toEqual({ scale: null, passing: 6, version: 7 });
    expect(writes()[1]!.body).toEqual({ scale: null, passing: 6, version: 8 });
  });

  it('no aparece si la institución no permite cambiarlas', async () => {
    mockApi(settings({ courseMayOverride: false }));
    show();
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(screen.queryByRole('region', { name: 'Escala y nota mínima del curso' })).not.toBeInTheDocument();
  });

  it('sin permiso para cambiarlas solo se leen', async () => {
    mockApi();
    show(false);
    const form = await section();
    expect(within(form).getByLabelText('Escala')).toBeDisabled();
    expect(within(form).queryByRole('button', { name: 'Guardar escala y nota mínima' })).not.toBeInTheDocument();
  });

  it('no tiene violaciones de axe', async () => {
    mockApi();
    show();
    await section();
    await expectNoA11yViolations(document.body);
  });
});
