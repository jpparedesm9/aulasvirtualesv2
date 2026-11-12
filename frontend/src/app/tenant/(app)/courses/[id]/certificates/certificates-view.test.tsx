import type { CourseDto } from '@/lib/api/types';
import { certificatesApi } from '@/lib/certificates/api';
import type { CertificateSettings, ParticipantRow, ParticipantsView } from '@/lib/certificates/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { CertificatesView } from './certificates-view';

const course = (over: Partial<CourseDto> = {}): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });
const settings = (over: Partial<CertificateSettings> = {}): CertificateSettings => ({ participation: true, approval: true, minAttendancePercent: null, minGradePercent: 60, requireEndorsement: false, requiredItems: 3, requiredAssignments: 2, canConfigure: true, ...over });
const row = (id: string, name: string, over: Partial<ParticipantRow> = {}): ParticipantRow => ({
  userId: id, displayName: name, username: id, groups: [{ id: 'g1', name: 'Paralelo A' }], enrolmentStatus: 'ACTIVE', requiredDone: 2, requiredTotal: 3,
  attendance: { held: 4, attended: 3, percent: 75 }, grade: { percent: 82, ungraded: 0, awaitingSubmission: 0 }, endorsed: false, endorsedBy: null, endorsedAt: null,
  participation: 'QUALIFIED', approval: 'AWAITING_ENDORSEMENT', ...over,
});
const rows = [row('s1', 'Beto Estudiante'), row('s2', '=Carla Estudiante', { endorsed: true, endorsedBy: 'Ana Docente', approval: 'QUALIFIED', groups: [] })];

interface Setup { settings?: CertificateSettings; view?: ParticipantsView; put?: () => Response }
let current = course();
const calls: Array<{ method: string; url: string; body: unknown }> = [];
let stored = settings();
function mockApi({ settings: initial = settings(), view = { restricted: false, rows }, put }: Setup = {}) {
  calls.length = 0;
  stored = initial;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = String(init?.method ?? 'GET');
    calls.push({ method, url, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (/\/courses\/c1$/.test(url)) return Response.json(current);
    if (url.endsWith('/groups')) return Response.json([{ id: 'g1', name: 'Paralelo A', idNumber: null, description: '', students: 2, teachers: 0 }]);
    if (url.endsWith('/certificate') && method === 'PUT') { if (put) return put(); stored = { ...stored, ...JSON.parse(String(init?.body)) }; return Response.json(stored); }
    if (url.endsWith('/certificate')) return Response.json(stored);
    if (url.includes('/certificate/participants')) return Response.json(view);
    if (url.endsWith('/certificate/endorsements')) return Response.json({ changed: JSON.parse(String(init?.body)).userIds.length });
    return Response.json([]);
  });
}
const show = (over: { canIssue?: boolean; course?: Partial<CourseDto> } = {}) => { current = course(over.course); return render(<CertificatesView courseId="c1" course={current} canIssue={over.canIssue ?? true} />); };
const lastParticipantsUrl = () => [...calls].reverse().find((c) => c.url.includes('/certificate/participants'))?.url;

describe('CertificatesView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('muestra la configuración y guarda', async () => {
    mockApi();
    show();
    expect(await screen.findByText('3 ítems obligatorios · 2 tareas obligatorias')).toBeInTheDocument();
    const grade = screen.getByLabelText('Nota mínima (%)');
    expect(grade).toHaveValue(60);
    fireEvent.change(grade, { target: { value: '70' } });
    fireEvent.change(screen.getByLabelText('Asistencia mínima a sesiones en vivo (%)'), { target: { value: '80' } });
    await userEvent.click(screen.getByRole('checkbox', { name: 'Exigir visto bueno del instructor' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar configuración' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/certificate'))?.body).toEqual({
      participation: true, approval: true, minAttendancePercent: 80, minGradePercent: 70, requireEndorsement: true,
    }));
    expect(await screen.findByText('Configuración guardada.')).toBeInTheDocument();
  });

  it('una recarga en segundo plano no borra lo que se está editando', async () => {
    mockApi();
    show();
    const grade = await screen.findByLabelText('Nota mínima (%)');
    fireEvent.change(grade, { target: { value: '75' } });
    stored = { ...stored, requiredItems: 5 };
    window.dispatchEvent(new Event('visibilitychange'));
    expect(await screen.findByText('5 ítems obligatorios · 2 tareas obligatorias')).toBeInTheDocument();
    expect(screen.getByLabelText('Nota mínima (%)')).toHaveValue(75);
  });

  it('vacío en asistencia envía null', async () => {
    mockApi({ settings: settings({ minAttendancePercent: 50 }) });
    show();
    const att = await screen.findByLabelText('Asistencia mínima a sesiones en vivo (%)');
    expect(att).toHaveValue(50);
    fireEvent.change(att, { target: { value: '' } });
    await userEvent.click(screen.getByRole('button', { name: 'Guardar configuración' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/certificate'))?.body).toMatchObject({ minAttendancePercent: null }));
  });

  it('muestra el error del servidor al guardar', async () => {
    mockApi({ put: () => Response.json({ status: 422, code: 'CERTIFICATE_NO_GRADED_ITEMS', title: 'x' }, { status: 422, headers: { 'content-type': 'application/problem+json' } }) });
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Guardar configuración' }));
    expect(await screen.findByText(/no tiene tareas obligatorias calificadas/)).toBeInTheDocument();
  });

  it('sin canConfigure la configuración es de solo lectura', async () => {
    mockApi({ settings: settings({ canConfigure: false, minAttendancePercent: 80 }) });
    show();
    expect(await screen.findByText('3 ítems obligatorios · 2 tareas obligatorias')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Guardar configuración' })).toBeNull();
    expect(screen.queryByLabelText('Nota mínima (%)')).toBeNull();
    expect(screen.getByText('Nota mínima (%)').closest('div')).toHaveTextContent('60');
    expect(screen.getByText('Asistencia mínima a sesiones en vivo (%)').closest('div')).toHaveTextContent('80');
  });

  it('con el periodo cerrado la configuración es de solo lectura y avisa', async () => {
    mockApi();
    show({ course: { readOnly: true } });
    expect(await screen.findByText('3 ítems obligatorios · 2 tareas obligatorias')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Guardar configuración' })).toBeNull();
    expect(screen.getByText(/periodo/i)).toBeInTheDocument();
  });

  it('filtra por estado y paralelo', async () => {
    mockApi();
    show();
    expect(await screen.findByText('Beto Estudiante')).toBeInTheDocument();
    expect(lastParticipantsUrl()).toMatch(/\/certificate\/participants$/);
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Falta visto bueno' }));
    await waitFor(() => expect(lastParticipantsUrl()).toContain('state=awaiting-endorsement'));
    await userEvent.click(await screen.findByRole('combobox', { name: 'Paralelo' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Paralelo A' }));
    await waitFor(() => expect(lastParticipantsUrl()).toMatch(/group=g1/));
    expect(lastParticipantsUrl()).toContain('state=awaiting-endorsement');
  });

  it('da visto bueno a los seleccionados y refresca', async () => {
    mockApi();
    show();
    await screen.findByText('Beto Estudiante');
    expect(screen.getByRole('button', { name: 'Dar visto bueno' })).toBeDisabled();
    await userEvent.click(screen.getByRole('checkbox', { name: 'Seleccionar a Beto Estudiante' }));
    expect(screen.getByText('1 seleccionado')).toBeInTheDocument();
    const before = calls.filter((c) => c.url.includes('/certificate/participants')).length;
    await userEvent.click(screen.getByRole('button', { name: 'Dar visto bueno' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/endorsements'))?.body).toEqual({ userIds: ['s1'], endorsed: true }));
    await waitFor(() => expect(calls.filter((c) => c.url.includes('/certificate/participants')).length).toBeGreaterThan(before));
    expect(await screen.findByText('Visto bueno actualizado a 1 estudiante.')).toBeInTheDocument();
    expect(screen.queryByText('1 seleccionado')).toBeNull();
  });

  it('el aviso del visto bueno sigue a la vista cuando la lista filtrada se queda vacía', async () => {
    const view: ParticipantsView = { restricted: false, rows: [row('s1', 'Beto Estudiante')] };
    mockApi({ view });
    show();
    await screen.findByText('Beto Estudiante');
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Falta visto bueno' }));
    await userEvent.click(await screen.findByRole('checkbox', { name: 'Seleccionar a Beto Estudiante' }));
    // El servidor, tras dar el visto bueno, ya no devuelve a nadie en ese filtro.
    view.rows = [];
    await userEvent.click(screen.getByRole('button', { name: 'Dar visto bueno' }));
    expect(await screen.findByText('Ningún estudiante coincide con los filtros.')).toBeInTheDocument();
    expect(await screen.findByText('Visto bueno actualizado a 1 estudiante.')).toBeInTheDocument();
  });

  it('«Seleccionar todos» y quitar visto bueno', async () => {
    mockApi();
    show();
    await screen.findByText('Beto Estudiante');
    await userEvent.click(screen.getByRole('checkbox', { name: 'Seleccionar todos' }));
    expect(screen.getByText('2 seleccionados')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar visto bueno' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/endorsements'))?.body).toEqual({ userIds: ['s1', 's2'], endorsed: false }));
  });

  it('exporta CSV con BOM y punto y coma', async () => {
    mockApi();
    let blob: Blob | undefined;
    const saved = vi.spyOn(URL, 'createObjectURL').mockImplementation((b) => { blob = b as Blob; return 'blob:x'; });
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {});
    show();
    await screen.findByText('Beto Estudiante');
    await userEvent.click(screen.getByRole('button', { name: 'Exportar CSV' }));
    expect(saved).toHaveBeenCalled();
    const text = new TextDecoder('utf-8', { ignoreBOM: true }).decode(await blob!.arrayBuffer());
    expect(text.charCodeAt(0)).toBe(0xfeff);
    const lines = text.slice(1).trimEnd().split('\r\n');
    expect(lines[0]).toBe('nombre;usuario;paralelo;matricula;obligatorios;asistencia;nota;visto_bueno;participacion;aprobacion');
    expect(lines[1]).toBe('Beto Estudiante;s1;Paralelo A;Activa;2/3;75;82;no;QUALIFIED;AWAITING_ENDORSEMENT');
    expect(lines[2]).toBe("'=Carla Estudiante;s2;;Activa;2/3;75;82;si;QUALIFIED;QUALIFIED");
  });

  it('docente restringido ve el aviso', async () => {
    mockApi({ view: { restricted: true, rows } });
    show();
    expect(await screen.findByText('Ves solo a los estudiantes de tus paralelos.')).toBeInTheDocument();
  });

  it('aviso cuando no hay tareas obligatorias y se activa aprobación', async () => {
    mockApi({ settings: settings({ approval: false, requiredAssignments: 0 }) });
    show();
    await screen.findByText('3 ítems obligatorios · 0 tareas obligatorias');
    expect(screen.queryByText(/no tiene tareas obligatorias: sin ellas/)).toBeNull();
    await userEvent.click(screen.getByRole('checkbox', { name: 'Certificado de aprobación' }));
    expect(screen.getByText(/El curso no tiene tareas obligatorias: sin ellas/)).toBeInTheDocument();
  });

  it('sin canIssue no pide ni pinta la lista', async () => {
    mockApi();
    show({ canIssue: false });
    await screen.findByText('3 ítems obligatorios · 2 tareas obligatorias');
    expect(screen.queryByRole('heading', { name: 'Participantes' })).toBeNull();
    expect(calls.some((c) => c.url.includes('/participants'))).toBe(false);
  });

  it('estados con texto y sin violaciones de axe', async () => {
    mockApi();
    const { container } = show();
    await screen.findByText('Beto Estudiante');
    expect(screen.getAllByText('Cumple').length).toBeGreaterThan(0);
    expect(screen.getByText('Falta visto bueno', { selector: 'span' })).toBeInTheDocument();
    expect(screen.getByText('Por Ana Docente')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('etiquetas apiladas', async () => {
    mockApi();
    show();
    await screen.findByText('Beto Estudiante');
    expectStackedLabels(screen.getByRole('table'));
    expect(within(screen.getByRole('table')).getAllByRole('columnheader').length).toBeGreaterThan(5);
  });

  it('lista vacía', async () => {
    mockApi({ view: { restricted: false, rows: [] } });
    show();
    expect(await screen.findByText('Aún no hay estudiantes en el curso.')).toBeInTheDocument();
  });
});

describe('certificatesApi.endorse', () => {
  afterEach(() => vi.restoreAllMocks());
  it('parte la selección en bloques de 500', async () => {
    const sizes: number[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { const ids = JSON.parse(String(init?.body)).userIds as string[]; sizes.push(ids.length); return Response.json({ changed: ids.length }); });
    const res = await certificatesApi.endorse('c1', Array.from({ length: 1100 }, (_, i) => `u${i}`), true);
    expect(sizes).toEqual([500, 500, 100]);
    expect(res.changed).toBe(1100);
  });
});
