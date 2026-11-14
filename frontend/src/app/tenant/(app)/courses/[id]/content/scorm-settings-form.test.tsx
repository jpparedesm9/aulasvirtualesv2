import { toIsoOrNull } from '@/lib/utils/datetime';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { mockFetch, problem } from '../questions/fixtures';
import { activity } from './scorm-fixtures';
import { ScormSettingsForm } from './scorm-settings-form';

const BASE = '/bff/tenant/courses/c1/scorm/s9';
const api = (write: () => Response = () => Response.json(activity())) => mockFetch((method) => (method === 'PATCH' ? write() : undefined));
const save = () => userEvent.click(screen.getByRole('button', { name: 'Guardar cambios' }));
const patchOf = (calls: { method: string; body: unknown; url: string }[]) => calls.find((c) => c.method === 'PATCH');
const withClose = () => activity({ settings: { ...activity().settings, closeAt: '2030-05-20T10:00:00Z', maxAttempts: 3 } });

describe('ScormSettingsForm', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('parte de la configuración, sin cambios no envía nada y no tiene fallos de accesibilidad', async () => {
    const calls = api();
    const { container } = render(<ScormSettingsForm courseId="c1" activity={activity()} />);
    expect(screen.getByLabelText(/^Título/)).toHaveValue('Seguridad laboral');
    expect(screen.getByLabelText(/^Nota máxima/)).toHaveValue('10');
    await expectNoA11yViolations(container);
    await save();
    expect(await screen.findByText('No hay cambios que guardar.')).toBeInTheDocument();
    expect(patchOf(calls)).toBeUndefined();
  });

  it('intentos: «1», de 2 a 10 e «Ilimitados»; ilimitados envía null', async () => {
    const calls = api();
    render(<ScormSettingsForm courseId="c1" activity={activity()} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Intentos permitidos' }));
    const options = await screen.findAllByRole('option');
    expect(options.map((o) => o.textContent)).toEqual(['1', '2', '3', '4', '5', '6', '7', '8', '9', '10', 'Ilimitados']);
    await userEvent.click(screen.getByRole('option', { name: 'Ilimitados' }));
    await save();
    await waitFor(() => expect(patchOf(calls)).toBeDefined());
    expect(patchOf(calls)!.url).toBe(BASE);
    expect(patchOf(calls)!.body).toEqual({ maxAttempts: null });
  });

  it('ausente frente a null: solo viaja lo que cambió; vaciar una fecha la quita con null', async () => {
    const calls = api(() => Response.json(withClose()));
    render(<ScormSettingsForm courseId="c1" activity={withClose()} />);
    // Cambiar solo la nota: las fechas y los intentos no viajan (ausentes = sin cambio).
    await userEvent.clear(screen.getByLabelText(/^Nota máxima/));
    await userEvent.type(screen.getByLabelText(/^Nota máxima/), '20,5');
    await save();
    await waitFor(() => expect(patchOf(calls)).toBeDefined());
    expect(patchOf(calls)!.body).toEqual({ maxPoints: 20.5 });
    expect(await screen.findByText('Cambios guardados.')).toBeInTheDocument();

    // Vaciar el cierre (ya guardado con otra nota): viaja `closeAt: null` y nada más.
    calls.length = 0;
    fireEvent.change(screen.getByLabelText(/^Cierra/), { target: { value: '' } });
    await save();
    await waitFor(() => expect(patchOf(calls)).toBeDefined());
    expect(patchOf(calls)!.body).toEqual({ closeAt: null });
  });

  it('las fechas se envían en ISO y los métodos y el criterio cambian por su cuenta', async () => {
    const calls = api();
    render(<ScormSettingsForm courseId="c1" activity={activity()} />);
    fireEvent.change(screen.getByLabelText(/^Abre/), { target: { value: '2030-05-10T10:00' } });
    fireEvent.change(screen.getByLabelText(/^Cierra/), { target: { value: '2030-05-20T10:00' } });
    await userEvent.click(screen.getByRole('combobox', { name: 'Nota de un intento' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Módulos completados' }));
    await userEvent.click(screen.getByRole('combobox', { name: 'Nota entre intentos' }));
    await userEvent.click(await screen.findByRole('option', { name: 'El último' }));
    await userEvent.click(screen.getByRole('combobox', { name: 'Se da por hecha' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Al empezar el primer módulo' }));
    await save();
    await waitFor(() => expect(patchOf(calls)).toBeDefined());
    expect(patchOf(calls)!.body).toEqual({
      openAt: toIsoOrNull('2030-05-10T10:00'), closeAt: toIsoOrNull('2030-05-20T10:00'), scoreMethod: 'COMPLETED_SCOS', attemptMethod: 'LAST', completion: 'FIRST_LAUNCH',
    });
  });

  it('nota máxima fuera de (0, 1000] o con más de 2 decimales no se envía y enfoca el campo', async () => {
    const calls = api();
    render(<ScormSettingsForm courseId="c1" activity={activity()} />);
    for (const bad of ['0', '1000,5', '1,234', 'abc']) {
      await userEvent.clear(screen.getByLabelText(/^Nota máxima/));
      await userEvent.type(screen.getByLabelText(/^Nota máxima/), bad);
      await save();
      expect(await screen.findByText(/Escribe una nota mayor que 0/)).toBeInTheDocument();
      await waitFor(() => expect(screen.getByLabelText(/^Nota máxima/)).toHaveFocus());
    }
    expect(calls.some((c) => c.method === 'PATCH')).toBe(false);
    await userEvent.clear(screen.getByLabelText(/^Nota máxima/));
    await userEvent.type(screen.getByLabelText(/^Nota máxima/), '1000');
    await save();
    await waitFor(() => expect(patchOf(calls)!.body).toEqual({ maxPoints: 1000 }));
  });

  it('fechas invertidas: el cierre debe ser posterior a la apertura', async () => {
    const calls = api();
    render(<ScormSettingsForm courseId="c1" activity={activity()} />);
    fireEvent.change(screen.getByLabelText(/^Abre/), { target: { value: '2030-05-20T10:00' } });
    fireEvent.change(screen.getByLabelText(/^Cierra/), { target: { value: '2030-05-10T10:00' } });
    await save();
    expect(await screen.findByText('El cierre debe ser posterior a la apertura.')).toBeInTheDocument();
    expect(screen.getByLabelText(/^Cierra/)).toHaveFocus();
    expect(calls.some((c) => c.method === 'PATCH')).toBe(false);
  });

  it('un 422 del servidor marca su campo; otros errores salen traducidos', async () => {
    api(() => problem(422, { code: 'VALIDATION', errors: [{ field: 'closeAt', reason: 'beforeOpen' }] }));
    render(<ScormSettingsForm courseId="c1" activity={activity()} />);
    await userEvent.clear(screen.getByLabelText(/^Título/));
    await userEvent.type(screen.getByLabelText(/^Título/), 'Otro');
    await save();
    expect(await screen.findByText('El cierre debe ser posterior a la apertura.')).toBeInTheDocument();
    vi.restoreAllMocks();
    api(() => problem(409, { code: 'COURSE_READ_ONLY' }));
    await save();
    expect(await screen.findByText(/El periodo de este curso está cerrado/)).toBeInTheDocument();
  });

  it('en solo lectura o sin permiso de editar solo se consulta', () => {
    const { rerender } = render(<ScormSettingsForm courseId="c1" activity={activity({ readOnly: true })} />);
    expect(screen.getByLabelText(/^Título/)).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Guardar cambios' })).toBeNull();
    rerender(<ScormSettingsForm courseId="c1" activity={activity({ canEdit: false })} />);
    expect(screen.getByLabelText(/^Título/)).toBeDisabled();
  });
});
