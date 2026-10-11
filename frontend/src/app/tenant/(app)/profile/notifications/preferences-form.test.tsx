import { PreferencesForm } from './preferences-form';
import en from '../../../../../../messages/en.json';
import es from '../../../../../../messages/es.json';
import type { NotificationMode } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';

const initial = {
  types: [
    { code: 'course.announcement', label: 'Anuncios del curso', description: 'Novedades de tus cursos', mandatory: false, defaultMode: 'ALL' as NotificationMode, mode: 'ALL' as NotificationMode },
    { code: 'course.grade', label: 'Calificaciones', description: 'Cuando te califican', mandatory: false, defaultMode: 'ALL' as NotificationMode, mode: 'IN_APP' as NotificationMode },
    { code: 'account.security', label: 'Seguridad', description: 'Avisos de tu cuenta', mandatory: true, defaultMode: 'ALL' as NotificationMode, mode: 'ALL' as NotificationMode },
  ],
  courses: [{ courseId: 'c2', mode: 'NONE' as NotificationMode }],
};
const courses = [{ id: 'c1', name: 'Álgebra' }, { id: 'c2', name: 'Biología' }];

let calls: { url: string; method: string; body: unknown }[];
let failPut: boolean;

beforeEach(() => {
  vi.restoreAllMocks();
  calls = []; failPut = false;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    calls.push({ url: String(input), method: init?.method ?? 'GET', body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (failPut && init?.method === 'PUT') return new Response(JSON.stringify({ code: 'X', title: 'x', status: 500 }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
    return new Response(null, { status: 204 });
  });
});

const pick = async (name: string | RegExp, option: string) => {
  await userEvent.click(screen.getByRole('combobox', { name }));
  await userEvent.click(await screen.findByRole('option', { name: option }));
};

describe('PreferencesForm', () => {
  it('renders one row per type with its effective mode', () => {
    render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
    expect(screen.getByText('Novedades de tus cursos')).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Anuncios del curso' })).toHaveTextContent('Campana y correo');
    expect(screen.getByRole('combobox', { name: 'Calificaciones' })).toHaveTextContent('Solo campana');
  });

  it('shows mandatory types fixed as "Siempre" and disabled', () => {
    render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
    const fixed = screen.getByRole('combobox', { name: 'Seguridad' });
    expect(fixed).toBeDisabled();
    expect(fixed).toHaveTextContent('Siempre');
  });

  it('a change PUTs the type with { mode } and keeps the new value', async () => {
    render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
    await pick('Anuncios del curso', 'Nada');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/preferences/types/course.announcement', method: 'PUT', body: { mode: 'NONE' } }));
    expect(screen.getByRole('combobox', { name: 'Anuncios del curso' })).toHaveTextContent('Nada');
  });

  it('"Valor por defecto" sends { mode: null } and shows the default mode', async () => {
    render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
    await pick('Calificaciones', 'Valor por defecto');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/preferences/types/course.grade', method: 'PUT', body: { mode: null } }));
    expect(screen.getByRole('combobox', { name: 'Calificaciones' })).toHaveTextContent('Campana y correo');
  });

  it('reverts and shows an error when the request fails', async () => {
    failPut = true;
    render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
    await pick('Anuncios del curso', 'Nada');
    expect(await screen.findByText('No se pudo guardar el cambio.')).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Anuncios del curso' })).toHaveTextContent('Campana y correo');
  });

  describe('overlapping changes on the same row', () => {
    type Gate = { resolve: () => void; reject: () => void };
    let gates: Gate[];
    beforeEach(() => {
      gates = [];
      vi.spyOn(globalThis, 'fetch').mockImplementation((input, init) => new Promise<Response>((resolve) => {
        calls.push({ url: String(input), method: init?.method ?? 'GET', body: init?.body ? JSON.parse(String(init.body)) : undefined });
        gates.push({
          resolve: () => resolve(new Response(null, { status: 204 })),
          reject: () => resolve(new Response(JSON.stringify({ code: 'X', title: 'x', status: 500 }), { status: 500, headers: { 'content-type': 'application/problem+json' } })),
        });
      }));
    });
    const type = () => screen.getByRole('combobox', { name: 'Anuncios del curso' });

    it('disables the row while its request is pending, so changes cannot overlap', async () => {
      render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
      await pick('Anuncios del curso', 'Nada');
      await waitFor(() => expect(gates).toHaveLength(1));
      expect(type()).toBeDisabled();
      expect(screen.getByRole('combobox', { name: 'Calificaciones' })).toBeEnabled();
      await act(async () => { gates[0]!.resolve(); });
      expect(type()).toBeEnabled();
      expect(type()).toHaveTextContent('Nada');
    });

    it('a failure reverts the row and enables it again', async () => {
      render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
      await pick('Anuncios del curso', 'Nada');
      await waitFor(() => expect(gates).toHaveLength(1));
      await act(async () => { gates[0]!.reject(); });
      expect(await screen.findByText('No se pudo guardar el cambio.')).toBeInTheDocument();
      expect(type()).toBeEnabled();
      expect(type()).toHaveTextContent('Campana y correo');
    });
  });

  it('lists the courses by name; those without an exception inherit', async () => {
    render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
    expect(screen.getByRole('combobox', { name: 'Álgebra' })).toHaveTextContent('Heredar');
    expect(screen.getByRole('combobox', { name: 'Biología' })).toHaveTextContent('Nada');
    await pick('Álgebra', 'Solo campana');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/preferences/courses/c1', method: 'PUT', body: { mode: 'IN_APP' } }));
    await pick('Biología', 'Heredar');
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/preferences/courses/c2', method: 'PUT', body: { mode: null } }));
  });

  it('reverts a failed course change', async () => {
    failPut = true;
    render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
    await pick('Álgebra', 'Nada');
    expect(await screen.findByText('No se pudo guardar el cambio.')).toBeInTheDocument();
    expect(screen.getByRole('combobox', { name: 'Álgebra' })).toHaveTextContent('Heredar');
  });

  it('omits the courses section when the user has none', () => {
    render(<PreferencesForm initial={initial} courses={[]} canSendTest={false} />);
    expect(screen.queryByRole('heading', { name: 'Cursos' })).toBeNull();
  });

  it('shows the test button only to admins, posts and confirms', async () => {
    const { unmount } = render(<PreferencesForm initial={initial} courses={courses} canSendTest={false} />);
    expect(screen.queryByRole('button', { name: 'Enviar aviso de prueba' })).toBeNull();
    unmount();
    render(<PreferencesForm initial={initial} courses={courses} canSendTest />);
    await userEvent.click(screen.getByRole('button', { name: 'Enviar aviso de prueba' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/notifications/test', method: 'POST', body: undefined }));
    expect(await screen.findByText('Aviso de prueba enviado')).toBeInTheDocument();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<PreferencesForm initial={initial} courses={courses} canSendTest />);
    await expectNoA11yViolations(container);
    expect(within(container).getAllByRole('combobox')).toHaveLength(5);
  });
});

describe('notifications messages', () => {
  const keys = (o: Record<string, unknown>, prefix = ''): string[] => Object.entries(o).flatMap(([k, v]) => (v && typeof v === 'object' ? keys(v as Record<string, unknown>, `${prefix}${k}.`) : [`${prefix}${k}`]));
  it('es and en have identical key sets', () => {
    expect(keys(en.notifications).sort()).toEqual(keys(es.notifications).sort());
  });
});
