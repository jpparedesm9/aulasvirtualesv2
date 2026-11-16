import type { CourseDto } from '@/lib/api/types';
import { certificatesApi } from '@/lib/certificates/api';
import type { CertificateSettings, IssuedRef, ParticipantRow, ParticipantsView } from '@/lib/certificates/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { CertificatesView } from './certificates-view';

const course = (over: Partial<CourseDto> = {}): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });
const settings = (over: Partial<CertificateSettings> = {}): CertificateSettings => ({ participation: true, approval: true, minAttendancePercent: null, minGradePercent: 60, requireEndorsement: false, requiredItems: 3, requiredAssignments: 2, canConfigure: true, templateId: null, gradedItems: true, ...over });
const row = (id: string, name: string, over: Partial<ParticipantRow> = {}): ParticipantRow => ({
  userId: id, displayName: name, username: id, groups: [{ id: 'g1', name: 'Paralelo A' }], enrolmentStatus: 'ACTIVE', requiredDone: 2, requiredTotal: 3,
  attendance: { held: 4, attended: 3, percent: 75 }, grade: { percent: 82, ungraded: 0, awaitingSubmission: 0 }, endorsed: false, endorsedBy: null, endorsedAt: null,
  participation: 'QUALIFIED', approval: 'AWAITING_ENDORSEMENT', participationCertificate: null, approvalCertificate: null, ...over,
});
const ref = (id: string, code: string, status: IssuedRef['status'] = 'VALID'): IssuedRef => ({ id, code, status, issuedAt: '2026-11-01T10:00:00Z' });
const rows = [row('s1', 'Beto Estudiante'), row('s2', '=Carla Estudiante', { endorsed: true, endorsedBy: 'Ana Docente', approval: 'QUALIFIED', groups: [] })];
const templates = [{ id: 't1', name: 'Clásico azul', isDefault: true }, { id: 't2', name: 'Sobrio verde', isDefault: false }];
/** s1 sin nada emitido y s2 con participación vigente y aprobación revocada. */
const issuedRows = [rows[0]!, { ...rows[1]!, participationCertificate: ref('k1', 'K7P3QWXY'), approvalCertificate: ref('k2', 'M2N4RTUV', 'REVOKED') }];

interface Setup { settings?: CertificateSettings; view?: ParticipantsView; put?: () => Response; orderPolls?: Array<{ status: string; done: number; failed: number; total: number }>; issue?: () => Response; revoke?: () => Response }
let current = course();
const calls: Array<{ method: string; url: string; body: unknown }> = [];
let stored = settings();
function mockApi({ settings: initial = settings(), view = { restricted: false, rows }, put, orderPolls = [{ status: 'DONE', done: 2, failed: 0, total: 2 }], issue, revoke }: Setup = {}) {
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
    if (url.includes('/certificate-templates')) return Response.json(templates);
    if (url.endsWith('/certificate/issue')) return issue ? issue() : Response.json(ref('new1', 'NEWCODE1'), { status: 201 });
    if (url.endsWith('/regenerate')) return Response.json(ref('k1', 'K7P3QWXY'));
    if (url.endsWith('/certificate/orders')) return Response.json({ orderId: `o${calls.filter((c) => c.url.endsWith('/certificate/orders')).length}` }, { status: 202 });
    if (/\/certificate\/orders\/o\d+$/.test(url)) { const n = calls.filter((c) => /\/orders\/o\d+$/.test(c.url)).length; return Response.json(orderPolls[Math.min(n, orderPolls.length) - 1]); }
    if (url.endsWith('/revoke')) return revoke ? revoke() : new Response(null, { status: 204 });
    if (url.endsWith('/certificate/endorsements')) return Response.json({ changed: JSON.parse(String(init?.body)).userIds.length });
    return Response.json([]);
  });
}
const show = (over: { canIssue?: boolean; canManage?: boolean; course?: Partial<CourseDto> } = {}) => { current = course(over.course); return render(<CertificatesView courseId="c1" course={current} canIssue={over.canIssue ?? true} canManage={over.canManage ?? false} />); };
const lastParticipantsUrl = () => [...calls].reverse().find((c) => c.url.includes('/certificate/participants'))?.url;

describe('CertificatesView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('muestra la configuración y guarda', async () => {
    mockApi();
    show();
    expect(await screen.findByText('3 ítems obligatorios · 2 actividades calificables obligatorias')).toBeInTheDocument();
    const grade = screen.getByLabelText('Nota mínima (%)');
    expect(grade).toHaveValue(60);
    fireEvent.change(grade, { target: { value: '70' } });
    fireEvent.change(screen.getByLabelText('Asistencia mínima a sesiones en vivo (%)'), { target: { value: '80' } });
    await userEvent.click(screen.getByRole('checkbox', { name: 'Exigir visto bueno del instructor' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar configuración' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/certificate'))?.body).toEqual({
      participation: true, approval: true, minAttendancePercent: 80, minGradePercent: 70, requireEndorsement: true, templateId: null,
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
    expect(await screen.findByText('5 ítems obligatorios · 2 actividades calificables obligatorias')).toBeInTheDocument();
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
    expect(await screen.findByText(/no tiene nada que entre en la nota \(una tarea, un cuestionario o un ítem con puntos\)\. Añade/)).toBeInTheDocument();
  });

  it('sin canConfigure la configuración es de solo lectura', async () => {
    mockApi({ settings: settings({ canConfigure: false, minAttendancePercent: 80 }) });
    show();
    expect(await screen.findByText('3 ítems obligatorios · 2 actividades calificables obligatorias')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Guardar configuración' })).toBeNull();
    expect(screen.queryByLabelText('Nota mínima (%)')).toBeNull();
    expect(screen.getByText('Nota mínima (%)').closest('div')).toHaveTextContent('60');
    expect(screen.getByText('Asistencia mínima a sesiones en vivo (%)').closest('div')).toHaveTextContent('80');
  });

  it('con el periodo cerrado la configuración es de solo lectura y avisa', async () => {
    mockApi();
    show({ course: { readOnly: true } });
    expect(await screen.findByText('3 ítems obligatorios · 2 actividades calificables obligatorias')).toBeInTheDocument();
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

  it('aviso cuando el libro no tiene nada que entre en la nota y se activa aprobación', async () => {
    mockApi({ settings: settings({ approval: false, requiredAssignments: 0, gradedItems: false }) });
    show();
    await screen.findByText('3 ítems obligatorios · 0 actividades calificables obligatorias');
    expect(screen.queryByText(/no tiene nada que entre en la nota/)).toBeNull();
    await userEvent.click(screen.getByRole('checkbox', { name: 'Certificado de aprobación' }));
    expect(screen.getByText(/El libro de calificaciones no tiene nada que entre en la nota/)).toBeInTheDocument();
  });

  it('sin actividades obligatorias pero con ítems en el libro, la aprobación no avisa', async () => {
    mockApi({ settings: settings({ approval: false, requiredAssignments: 0, gradedItems: true }) });
    show();
    await screen.findByText('3 ítems obligatorios · 0 actividades calificables obligatorias');
    await userEvent.click(screen.getByRole('checkbox', { name: 'Certificado de aprobación' }));
    expect(screen.queryByText(/no tiene nada que entre en la nota/)).toBeNull();
  });

  it('sin canIssue no pide ni pinta la lista', async () => {
    mockApi();
    show({ canIssue: false });
    await screen.findByText('3 ítems obligatorios · 2 actividades calificables obligatorias');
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

describe('emisión desde el curso', () => {
  afterEach(() => vi.restoreAllMocks());
  const post = (suffix: string) => calls.find((c) => c.method === 'POST' && c.url.endsWith(suffix));

  it('el selector de plantilla guarda templateId y «Por defecto» lo deja nulo', async () => {
    mockApi({ settings: settings({ templateId: 't2' }) });
    show();
    const select = await screen.findByRole('combobox', { name: 'Plantilla' });
    await waitFor(() => expect(select).toHaveTextContent('Sobrio verde'));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar configuración' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/certificate'))?.body).toMatchObject({ templateId: 't2' }));
    await userEvent.click(select);
    await userEvent.click(await screen.findByRole('option', { name: 'Por defecto' }));
    await userEvent.click(screen.getByRole('button', { name: 'Guardar configuración' }));
    await waitFor(() => expect(calls.filter((c) => c.method === 'PUT' && c.url.endsWith('/certificate')).at(-1)?.body).toMatchObject({ templateId: null }));
    expect(calls.some((c) => c.url.includes('/certificate-templates?courseId=c1'))).toBe(true);
  });

  it('si la plantilla guardada ya no existe muestra «Por defecto» con aviso y guarda null', async () => {
    mockApi({ settings: settings({ templateId: 'borrada' }) });
    show();
    const select = await screen.findByRole('combobox', { name: 'Plantilla' });
    await waitFor(() => expect(select).toHaveTextContent('Por defecto'));
    expect(await screen.findByText(/La plantilla anterior ya no está disponible/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar configuración' }));
    await waitFor(() => expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/certificate'))?.body).toMatchObject({ templateId: null }));
  });

  it('muestra lo emitido y las acciones por fila según permisos', async () => {
    mockApi({ view: { restricted: false, rows: issuedRows } });
    show({ canManage: false });
    await screen.findByText('Beto Estudiante');
    expect(screen.getByText('Emitido K7P3QWXY')).toBeInTheDocument();
    expect(screen.getByText('Revocado')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ver PDF de K7P3QWXY' })).toHaveAttribute('href', '/bff/tenant/certificates/k1/pdf');
    expect(screen.getByRole('button', { name: 'Regenerar K7P3QWXY' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Regenerar M2N4RTUV' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Emitir a mano a Beto Estudiante' })).toBeInTheDocument();
    // Sin certificate:manage no hay «Revocar».
    expect(screen.queryByRole('button', { name: /Revocar/ })).toBeNull();
  });

  it('con certificate:manage aparece «Revocar» solo en lo vigente', async () => {
    mockApi({ view: { restricted: false, rows: issuedRows } });
    show({ canManage: true });
    await screen.findByText('Beto Estudiante');
    expect(screen.getByRole('button', { name: 'Revocar K7P3QWXY' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Revocar M2N4RTUV' })).toBeNull();
  });

  it('emitir a mano envía tipo y nota y avisa si no cumple', async () => {
    mockApi();
    show();
    await screen.findByText('Beto Estudiante');
    await userEvent.click(screen.getByRole('button', { name: 'Emitir a mano a Beto Estudiante' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).queryByText(/aún no cumple/)).toBeNull();
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Tipo de certificado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Aprobación' }));
    expect(within(dialog).getByText(/aún no cumple/)).toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText('Nota (opcional)'), 'Caso excepcional');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Emitir' }));
    await waitFor(() => expect(post('/certificate/issue')?.body).toEqual({ userId: 's1', type: 'APPROVAL', note: 'Caso excepcional' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('emitir a mano sin nota no la envía y muestra el error del servidor', async () => {
    mockApi({ issue: () => Response.json({ status: 409, code: 'CERTIFICATE_ALREADY_ISSUED', title: 'x' }, { status: 409, headers: { 'content-type': 'application/problem+json' } }) });
    show();
    await screen.findByText('Beto Estudiante');
    await userEvent.click(screen.getByRole('button', { name: 'Emitir a mano a Beto Estudiante' }));
    await userEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Emitir' }));
    await waitFor(() => expect(post('/certificate/issue')?.body).toEqual({ userId: 's1', type: 'PARTICIPATION' }));
    expect(await screen.findByText('Esa persona ya tiene un certificado vigente de ese tipo.')).toBeInTheDocument();
  });

  it('regenerar llama al endpoint del certificado', async () => {
    mockApi({ view: { restricted: false, rows: issuedRows } });
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Regenerar K7P3QWXY' }));
    await waitFor(() => expect(post('/certificate/certificates/k1/regenerate')).toBeTruthy());
  });

  it('revocar exige motivo', async () => {
    mockApi({ view: { restricted: false, rows: issuedRows } });
    show({ canManage: true });
    await userEvent.click(await screen.findByRole('button', { name: 'Revocar K7P3QWXY' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Revocar' }));
    expect(await within(dialog).findByText('Escribe el motivo de la revocación.')).toBeInTheDocument();
    expect(post('/certificates/k1/revoke')).toBeUndefined();
    await userEvent.type(within(dialog).getByLabelText(/Motivo/), 'Error de nombre');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Revocar' }));
    await waitFor(() => expect(post('/certificates/k1/revoke')?.body).toEqual({ reason: 'Error de nombre' }));
  });

  it('«Emitir a todos los que cumplen (N)» crea la orden y muestra el progreso hasta «Terminada»', async () => {
    mockApi({ orderPolls: [{ status: 'RUNNING', done: 1, failed: 0, total: 2 }, { status: 'DONE', done: 2, failed: 0, total: 2 }] });
    show();
    await screen.findByText('Beto Estudiante');
    // s1 cumple participación y s2 las dos: 2 personas sin certificado.
    await userEvent.click(screen.getByRole('button', { name: 'Emitir a todos los que cumplen (2)' }));
    await waitFor(() => expect(post('/certificate/orders')?.body).toEqual({ kind: 'ISSUE_QUALIFIED', userIds: ['s1', 's2'] }));
    expect(await screen.findByText('Procesando certificados: 1 de 2…')).toBeInTheDocument();
    expect(await screen.findByText('Terminada: 2 de 2.', {}, { timeout: 5000 })).toBeInTheDocument();
  }, 10_000);

  it('«Regenerar seleccionados» solo envía a quienes tienen certificado vigente', async () => {
    mockApi({ view: { restricted: false, rows: issuedRows }, orderPolls: [{ status: 'DONE', done: 1, failed: 1, total: 2 }] });
    show();
    await screen.findByText('Beto Estudiante');
    const regenerate = screen.getByRole('button', { name: 'Regenerar seleccionados' });
    expect(regenerate).toBeDisabled();
    await userEvent.click(screen.getByRole('checkbox', { name: 'Seleccionar todos' }));
    await userEvent.click(regenerate);
    await waitFor(() => expect(post('/certificate/orders')?.body).toEqual({ kind: 'REGENERATE', userIds: ['s2'] }));
    expect(await screen.findByText('Terminada: 1 de 2; 1 con error.', {}, { timeout: 5000 })).toBeInTheDocument();
  }, 10_000);

  it('sin nadie que cumpla sin certificado el botón masivo queda deshabilitado', async () => {
    mockApi({ view: { restricted: false, rows: [row('s9', 'Dina', { participation: 'IN_PROGRESS', approval: 'NOT_ENABLED' })] } });
    show();
    await screen.findByText('Dina');
    expect(screen.getByRole('button', { name: 'Emitir a todos los que cumplen (0)' })).toBeDisabled();
  });

  it('quien cumple pero tiene un certificado revocado no cuenta en «Emitir a todos» (el trabajo lo omite)', async () => {
    mockApi({ view: { restricted: false, rows: [
      row('s8', 'Rita', { participation: 'QUALIFIED', approval: 'NOT_ENABLED', participationCertificate: ref('k8', 'R8R8R8R8', 'REVOKED') }),
      row('s9', 'Dina', { participation: 'QUALIFIED', approval: 'NOT_ENABLED' }),
    ] } });
    show();
    await screen.findByText('Rita');
    expect(screen.getByRole('button', { name: 'Emitir a todos los que cumplen (1)' })).toBeEnabled();
    // A mano sí se puede volver a emitir a quien tiene uno revocado.
    expect(screen.getByRole('button', { name: 'Emitir a mano a Rita' })).toBeInTheDocument();
  });

  it('con lo emitido y los diálogos no hay violaciones de axe', async () => {
    mockApi({ view: { restricted: false, rows: issuedRows } });
    const { container } = show({ canManage: true });
    await screen.findByText('Emitido K7P3QWXY');
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Emitir a mano a Beto Estudiante' }));
    await screen.findByRole('dialog');
    await expectNoA11yViolations(document.body);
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
