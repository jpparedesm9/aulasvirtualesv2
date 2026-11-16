import type { Browser, Page } from '@playwright/test';
import { expectAccessible, expectNoHorizontalOverflow } from './a11y';
import { expect, hasStorage, login, NO_STORAGE_REASON, test } from './fixtures';
import { addSections, assignPeriod, buildCourseFixture, createPeriod, createQuestion, createQuiz, createScorm, setPeriodStatus, type SectionsFixture } from './support/course-fixtures';
import { FAKE_OIDC_PORT, OIDC_APPS, startFakeOidc, type FakeOidc } from './support/fake-oidc';
import { clearSsoApps, configureSsoApps } from './support/platform-api';
import { call, hydrated, hydratedControl, loginAs, unique, USER_PASSWORD } from './support/site-helpers';

/**
 * Reflow (WCAG 1.4.10): a 320 px de ancho ninguna pantalla se desplaza en horizontal y axe (WCAG 2.0/2.1/2.2 A y AA) no encuentra violaciones.
 * Las rutas que necesitan almacenamiento S3 o credenciales de plataforma no se cubren aquí (no hay archivos subidos ni consola de plataforma).
 */
/** Gancho de la exclusión escrita (spec §4.1): una ruta que no pueda medirse se lista aquí con su motivo. Hoy ninguna lo necesita. */
const REFLOW_EXCLUIDAS: string[] = [];

const platformEmail = process.env.E2E_PLATFORM_EMAIL;
const platformPassword = process.env.E2E_PLATFORM_PASSWORD;
const ACCESIBILIDAD = '/accesibilidad';

/**
 * La declaración de accesibilidad solo existe con un contacto configurado, y ese contacto es un ajuste de plataforma: se fija (y se borra al
 * terminar) por la API de la consola con las credenciales E2E_PLATFORM_*. Sin ellas esa ruta se omite.
 */
async function conContactoDePlataforma(browser: Browser, accion: () => Promise<void>): Promise<void> {
  const ctx = await browser.newContext({ viewport: { width: 1280, height: 800 } });
  const platform = await ctx.newPage();
  try {
    await platform.goto('/login');
    await platform.getByLabel(/Correo o usuario/).fill(platformEmail ?? '');
    await platform.getByLabel(/^Contraseña/).fill(platformPassword ?? '');
    await platform.getByRole('button', { name: 'Entrar' }).click();
    await platform.waitForURL(/\/console\/tenants/);
    await call(platform, 'PUT', 'platform/settings/accessibility', { contactEmail: 'accesibilidad@ejemplo.test' });
    await accion();
  } finally {
    await call(platform, 'PUT', 'platform/settings/accessibility', { contactEmail: '' }).catch(() => undefined);
    await ctx.close();
  }
}

test.use({ viewport: { width: 320, height: 640 } });

let fixture: SectionsFixture;
/** Un cuestionario publicado (sin preguntas) en la unidad del fixture: el panel del personal y la vista de la estudiante en el aula. */
let quizId: string;
/** Otro cuestionario publicado, con límite de tiempo y tres preguntas (opción única, emparejar y ordenar): la pantalla del intento y su revisión. */
let quizIntentoId: string;
/** Un periodo cerrado con un curso propio (el del fixture sigue escribible para el resto de rutas), y otro activo para que la tabla de periodos pinte varios estados. */
let periodos: { closedName: string; activeName: string; closedCourseId: string };
/** Una cuenta que nunca entra con un usuario de 64 caracteres (el máximo, como los que deriva la carga masiva) y un correo largo. */
let largo: { username: string; email: string; displayName: string };
/** Un certificado emitido a mano a la estudiante del paralelo A (la emisión de una persona es inmediata): da datos reales a las pantallas de certificados. */
let emitido: { code: string };
/**
 * Una actividad SCORM publicada (`dos-modulos-2004`) en la unidad del fixture, con un intento en curso de la estudiante A: el panel del
 * personal (configuración, paquete y resultados), la vista de la estudiante y el reproductor. Necesita almacén: sin él, `null` y esas
 * pruebas se omiten.
 */
let scormId: string | null = null;
const SCORM_TITULO = 'Paquete SCORM de dos módulos con un título largo para probar el ajuste';
/** El libro del curso del fixture: un trimestre de nombre largo (de la plantilla de la institución) con una nota manual publicada y calificada a la estudiante A. */
const TRIMESTRE = 'Primer trimestre del año lectivo con un nombre largo';
const NOTA_MANUAL = 'Exposición oral con un nombre bastante largo';

test.beforeAll(async ({ browser, tenant }) => {
  test.setTimeout(180_000);
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  await login(page, tenant);
  // Dos paralelos con miembros y el modo «Separados»: la tabla apilada, los radios del modo y el aviso de docentes sin paralelo se pintan de verdad.
  fixture = await addSections(page, browser, tenant, await buildCourseFixture(page, browser, tenant, 'MOV320'), 'MOV320');
  await call(page, 'PUT', `tenant/courses/${fixture.courseId}/groups/mode`, { mode: 'SEPARATE' });
  quizId = await createQuiz(page, fixture.courseId, fixture.sectionId, { title: 'Prueba de la unidad con un título largo para probar el ajuste', publish: true });
  // Una tras otra: la primera lectura del banco crea «General» y dos a la vez competirían por crearla.
  const preguntas: string[] = [];
  for (const [type, name, data] of [
    ['SINGLE_CHOICE', 'Capital', { type: 'choice', shuffle: false, options: [
      { id: 'a', text: 'Quito, la capital con un nombre de opción bastante largo', fraction: 1, feedbackMd: null },
      { id: 'b', text: 'Guayaquil', fraction: 0, feedbackMd: null },
    ] }],
    ['MATCHING', 'Colores', { type: 'matching', distractors: ['Azul'], pairs: [
      { id: 'a', prompt: 'Plátano maduro de la costa', answer: 'Amarillo intenso' }, { id: 'b', prompt: 'Fresa', answer: 'Rojo' },
    ] }],
    ['ORDERING', 'Números', { type: 'ordering', items: [{ id: 'a', text: 'Uno' }, { id: 'b', text: 'Dos' }, { id: 'c', text: 'Tres, con un texto largo' }] }],
  ] as const) preguntas.push(await createQuestion(page, fixture.courseId, type, name, data));
  quizIntentoId = await createQuiz(page, fixture.courseId, fixture.sectionId, {
    title: 'Cuestionario con preguntas y un título largo para probar el ajuste', settings: { timeLimitMinutes: 30 },
    slots: preguntas.map((questionId) => ({ questionId, points: 1, page: 1 })), publish: true,
  });
  // Certificado de participación con visto bueno: la pantalla de certificados y el recuadro de la estudiante se pintan con datos.
  await call(page, 'PUT', `tenant/courses/${fixture.courseId}/certificate`, { participation: true, approval: false, minAttendancePercent: null, minGradePercent: 70, requireEndorsement: true });
  const issued = await call<{ code: string }>(page, 'POST', `tenant/courses/${fixture.courseId}/certificate/issue`, { userId: fixture.studentAId, type: 'PARTICIPATION' });
  emitido = { code: issued.code };
  const tag = unique('P320').toUpperCase();
  const closed = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: `CER${tag}`, fullName: `Curso cerrado ${tag} con un nombre bastante largo para probar el ajuste` });
  const section = await call<{ id: string }>(page, 'POST', `tenant/courses/${closed.id}/sections`, { title: 'Unidad del periodo cerrado con un título largo' });
  await call(page, 'PUT', `tenant/sections/${section.id}/publication`, { status: 'PUBLISHED' });
  periodos = { closedName: `Semestre cerrado ${tag} con un nombre largo`, activeName: `Año lectivo ${tag}`, closedCourseId: closed.id };
  const closedId = await createPeriod(page, periodos.closedName);
  await assignPeriod(page, closed.id, closedId);
  await setPeriodStatus(page, closedId, 'CLOSED');
  const activeId = await createPeriod(page, periodos.activeName);
  await assignPeriod(page, fixture.courseId, activeId);
  await setPeriodStatus(page, activeId, 'ACTIVE');
  const tagLargo = unique('ul');
  largo = {
    username: `${tagLargo}.${'n'.repeat(63 - tagLargo.length)}`,
    email: `correo.de.una.persona.con.un.nombre.muy.largo.${tagLargo}@una-institucion-con-un-dominio-bastante-largo.edu.ec`,
    displayName: `Persona con usuario largo ${tagLargo}`,
  };
  await call(page, 'POST', 'tenant/users', { ...largo, password: USER_PASSWORD, locale: 'es', sendWelcome: false });
  // Calificador: la plantilla de la institución (un trimestre con dos categorías) aplicada al curso del fixture, una nota manual publicada
  // en el trimestre y calificada a la estudiante A, y dos equivalencias: la cuadrícula, la estructura, «Mis notas» y «Calificación» con datos.
  const hoy = Date.now();
  const dia = (d: number) => new Date(hoy + d * 86_400_000).toISOString().slice(0, 10);
  await call(page, 'PUT', 'tenant/grading/scheme', { scale: 10, passing: null, courseMayOverride: true, bands: [
    { from: 0, to: 6.99, label: 'Próximo a alcanzar los aprendizajes' }, { from: 7, to: 10, label: 'Domina los aprendizajes requeridos' },
  ] });
  await call(page, 'PUT', 'tenant/grading/template', { editable: true, nodes: [{
    id: null, kind: 'BLOCK', name: TRIMESTRE, method: 'PERCENT', weight: 100, startsOn: dia(-30), endsOn: dia(60), children: [
      { id: null, kind: 'CATEGORY', name: 'Evaluación formativa', method: 'SUM', weight: 70, startsOn: null, endsOn: null, children: [] },
      { id: null, kind: 'CATEGORY', name: 'Evaluación sumativa', method: 'SUM', weight: 30, startsOn: null, endsOn: null, children: [] },
    ],
  }] });
  const libro = await call<{ root: { categories: { name: string; categories: { id: string; name: string; items: { id: string | null; name: string }[] }[] }[] } }>(
    page, 'POST', `tenant/courses/${fixture.courseId}/gradebook/structure/template/apply`);
  const formativa = libro.root.categories[0]!.categories.find((c) => c.name === 'Evaluación formativa')!;
  const conItem = await call<typeof libro>(page, 'POST', `tenant/courses/${fixture.courseId}/gradebook/structure/items`, { categoryId: formativa.id, source: 'MANUAL', name: NOTA_MANUAL, maxPoints: 10 });
  const itemId = conItem.root.categories[0]!.categories.find((c) => c.id === formativa.id)!.items.find((i) => i.name === NOTA_MANUAL)!.id!;
  await call(page, 'PUT', `tenant/courses/${fixture.courseId}/gradebook/structure/items/${itemId}/publication`, { published: true });
  await call(page, 'PUT', `tenant/courses/${fixture.courseId}/gradebook/cells`, { itemId, userId: fixture.studentAId, points: 8.5, version: 0 });
  if (hasStorage) {
    scormId = await createScorm(page, fixture.courseId, fixture.sectionId, 'dos-modulos-2004', { title: SCORM_TITULO, publish: true });
    // La estudiante A lo abre una vez (el lanzamiento crea su intento): «Resultados» tiene una fila «En curso» y ella ve «Continuar».
    const studentCtx = await browser.newContext();
    try {
      const student = await studentCtx.newPage();
      await loginAs(student, tenant, fixture.studentUsername);
      await student.waitForURL(`http://${tenant.host}/`);
      await call(student, 'POST', `tenant/courses/${fixture.courseId}/scorm/${scormId}/launch`, {});
    } finally {
      await studentCtx.close();
    }
  }
  await ctx.close();
});

/** Las pantallas de la lista: cada una se abre con la sesión del administrador y se comprueba el reflow y la accesibilidad. */
/** Qué esperar, además de `main`, antes de medir una ruta cuyos datos llegan por una consulta del cliente (mientras, se pinta un esqueleto). */
type Listo = (page: Page) => Promise<void>;

/** Pantalla de paralelos con datos reales: la fila del paralelo A y, si gestiona, el modo y el aviso de docentes sin paralelo; si está restringido, el aviso de restricción. */
const paralelosListos = (nombreA: () => string, modo: 'gestion' | 'restringido'): Listo => async (page) => {
  await expect(page.getByRole('row', { name: new RegExp(nombreA()) })).toBeVisible();
  if (modo === 'gestion') {
    await expect(page.getByRole('radio', { name: /^Separados/ })).toBeChecked();
    await expect(page.getByText('Docentes sin paralelo asignado ven todos los paralelos')).toBeVisible();
  } else {
    await expect(page.getByText(/^Ves solo tus paralelos/)).toBeVisible();
  }
};

/** Tabla de periodos con datos reales: las dos filas sembradas, una con «Reabrir» (cerrado) y otra con «Cerrar» (activo). */
const periodosListos: Listo = async (page) => {
  await expect(page.getByRole('button', { name: `Reabrir ${periodos.closedName}` })).toBeVisible();
  await expect(page.getByRole('button', { name: `Cerrar ${periodos.activeName}` })).toBeVisible();
};

/** Ficha de un curso de un periodo cerrado: el aviso de solo lectura bajo la cabecera. */
const cursoCerradoListo: Listo = async (page) => {
  await expect(page.getByText('Periodo cerrado: este curso es de solo lectura').first()).toBeVisible();
};

/**
 * Lista de usuarios con el filtro «Nunca han entrado»: la casilla marcada, la docente sin edición del fixture (nunca entra en esta suite) y la
 * cuenta de usuario de 64 caracteres y correo largo, cuyas celdas tienen que partirse para caber en 320 px.
 */
const nuncaHanEntradoListos = (c: () => SectionsFixture): Listo => async (page) => {
  await expect(page.getByRole('checkbox', { name: 'Nunca han entrado' })).toBeChecked();
  await expect(page.getByRole('link', { name: new RegExp(`Persona ${c().assistantUsername}`) })).toBeVisible();
  await expect(page.getByRole('link', { name: new RegExp(largo.displayName) })).toBeVisible();
  await expect(page.getByText(largo.username, { exact: true })).toBeVisible();
  await expect(page.getByText(largo.email, { exact: true })).toBeVisible();
};

/** Certificados del curso con datos reales: la configuración y la tabla apilada con la estudiante del paralelo A. */
const certificadosListos: Listo = async (page) => {
  await expect(page.getByRole('checkbox', { name: 'Certificado de participación' })).toBeVisible();
  await expect(page.getByRole('table', { name: 'Participantes' })).toBeVisible();
};

/** Administración de certificados con datos reales: la plantilla implícita no está guardada (lista vacía) y el administrador ve la pestaña «Emitidos» con el certificado emitido. */
const certificadosAdminListos: Listo = async (page) => {
  await expect(page.getByRole('heading', { name: 'Certificados', level: 1 })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Nueva plantilla' })).toBeVisible();
};

/** «Calificación» de la institución con datos: el esquema con sus equivalencias y la plantilla con el trimestre y sus dos categorías. */
const calificacionLista: Listo = async (page) => {
  await expect(page.getByRole('group', { name: 'Rango 2' })).toBeVisible();
  await expect(page.getByRole('list', { name: `Categorías de ${TRIMESTRE}` }).getByRole('listitem')).toHaveCount(2);
};

/** Cuadrícula del curso con datos: la nota manual de la estudiante A y el grupo del trimestre en la cabecera. */
const cuadriculaLista: Listo = async (page) => {
  const grid = page.getByRole('grid', { name: 'Calificaciones' });
  await expect(grid.getByRole('columnheader', { name: new RegExp(`^${TRIMESTRE}`) }).first()).toBeVisible();
  await expect(grid.getByRole('row', { name: new RegExp(`Persona ${fixture.studentUsername}`) })).toContainText('8,50');
};

/** El cuestionario en el aula para el personal: sus tres pestañas, con «Configuración» abierta. */
const cuestionarioPersonalListo: Listo = async (page) => {
  await expect(page.getByRole('tab', { name: 'Configuración', selected: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Vista previa' })).toBeVisible();
};

/** El cuestionario con preguntas para el personal, con «Resultados» abierta (se abre aquí): intentos, acierto por pregunta y excepciones. */
const resultadosListos: Listo = async (page) => {
  const tab = page.getByRole('tab', { name: 'Resultados' });
  await hydratedControl(tab);
  await tab.click();
  await expect(page.getByRole('button', { name: 'Calificar ensayos' })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Acierto por pregunta' })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Excepciones por estudiante' })).toBeVisible();
};

/** El cuestionario en el aula para la estudiante: abierto, con «Comenzar». */
const cuestionarioEstudianteListo: Listo = async (page) => {
  await expect(page.getByRole('button', { name: 'Comenzar' })).toBeVisible();
};

/** El cuestionario con preguntas para el personal, con «Preguntas» abierta (se abre aquí): la estructura con sus tres casillas. */
const preguntasListas: Listo = async (page) => {
  const tab = page.getByRole('tab', { name: 'Preguntas' });
  await hydratedControl(tab);
  await tab.click();
  await expect(page.getByText('3 preguntas · 3 puntos')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Quitar la pregunta 3' }).or(page.getByText(/^La estructura está bloqueada/))).toBeVisible();
};

/** La actividad SCORM para el personal: «Configuración» abierta y «Vista previa» (el paquete está listo). */
const scormPersonalListo: Listo = async (page) => {
  await expect(page.getByRole('tab', { name: 'Configuración', selected: true })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Vista previa' })).toBeVisible();
};

/** La pestaña «Paquete» (se abre aquí): el paquete listo, SCORM 2004 y el árbol con sus dos módulos de títulos largos. */
const scormPaqueteListo: Listo = async (page) => {
  const tab = page.getByRole('tab', { name: 'Paquete' });
  await hydratedControl(tab);
  await tab.click();
  await expect(page.getByText('SCORM 2004', { exact: true })).toBeVisible();
  await expect(page.getByRole('list', { name: 'Módulos del paquete' }).getByRole('listitem')).toHaveCount(2);
};

/** La pestaña «Resultados» (se abre aquí): la tabla apilada con la fila «En curso» de la estudiante A. */
const scormResultadosListos: Listo = async (page) => {
  const tab = page.getByRole('tab', { name: 'Resultados' });
  await hydratedControl(tab);
  await tab.click();
  await expect(page.getByRole('table', { name: 'Resultados de la actividad SCORM' }).getByRole('row', { name: new RegExp(`Persona ${fixture.studentUsername}`) })).toContainText('En curso');
};

/** El reproductor a 320 px: el aviso de pantalla pequeña, el índice arriba y plegado, y el contenido cargado. */
const reproductorListo: Listo = async (page) => {
  await expect(page.getByRole('heading', { level: 1, name: SCORM_TITULO })).toBeVisible();
  await expect(page.getByText('Este contenido es de un tercero; si algo no se ve bien, prueba en pantalla completa o en una computadora')).toBeVisible();
  const toc = page.getByRole('navigation', { name: 'Índice del contenido' });
  await expect(toc.getByRole('button', { name: 'Índice' })).toHaveAttribute('aria-expanded', 'false');
  await expect(page.frameLocator(`iframe[title="${SCORM_TITULO}"]`).frameLocator('iframe[title="Contenido"]').getByRole('heading', { name: 'Módulo 1' })).toBeVisible();
};

/** Banco de preguntas: la categoría «General» (se crea al abrirlo) y, sin preguntas aún, su estado vacío. */
const bancoListo: Listo = async (page) => {
  await expect(page.getByRole('navigation', { name: 'Categorías' }).getByRole('button', { name: /^General/ })).toBeVisible();
  await expect(page.getByRole('heading', { level: 1, name: 'Banco de preguntas' })).toBeVisible();
};

/** Pestaña «Estructura» del libro: el árbol con el trimestre, sus categorías y la nota manual (la pestaña se abre aquí). */
const estructuraLista: Listo = async (page) => {
  const tab = page.getByRole('tab', { name: 'Estructura' });
  await hydratedControl(tab);
  await tab.click();
  await expect(page.getByRole('list', { name: 'Contenido de «Evaluación formativa»' }).getByText(NOTA_MANUAL)).toBeVisible();
};

/** «Mis notas» de la estudiante A en el curso: la nota publicada y su equivalencia. */
const misNotasListas: Listo = async (page) => {
  await expect(page.getByRole('heading', { level: 1, name: 'Mis notas' })).toBeVisible();
  await expect(page.getByRole('rowheader', { name: new RegExp(NOTA_MANUAL) })).toBeVisible();
};

/** axe sin el reproductor de YouTube: su marcado es de un tercero (`aria-prohibited-attr` en `#movie_player`) y falla a veces. */
const SIN_IFRAME = { exclude: ['iframe'] };

const rutas = (c: () => SectionsFixture): [string, () => string, Listo?, { exclude?: string[] }?][] => [
  ['inicio', () => '/'],
  ['catálogo de cursos', () => '/courses'],
  ['ficha: Unidades', () => `/courses/${c().courseId}`],
  ['ficha: Comunidad', () => `/courses/${c().courseId}?tab=community`],
  ['ficha: Calendario', () => `/courses/${c().courseId}?tab=calendar`],
  ['ficha: Participantes', () => `/courses/${c().courseId}?tab=participants`],
  ['ficha: Acerca de', () => `/courses/${c().courseId}?tab=overview`],
  ['ficha: Métodos de matrícula', () => `/courses/${c().courseId}?tab=methods`],
  ['paralelos del curso', () => `/courses/${c().courseId}/groups`, paralelosListos(() => c().groupAName, 'gestion')],
  ['certificados del curso', () => `/courses/${c().courseId}/certificates`, certificadosListos],
  ['ficha: Ajustes', () => `/courses/${c().courseId}?tab=settings`],
  ['admin: certificados', () => '/admin/certificates', certificadosAdminListos],
  ['admin: calificación', () => '/admin/grading', calificacionLista],
  ['página de unidad', () => `/courses/${c().courseId}/units/${c().sectionId}`],
  ['aula: enlace', () => `/courses/${c().courseId}/learn?item=${c().linkId}`],
  ['aula: vídeo', () => `/courses/${c().courseId}/learn?item=${c().videoId}`, undefined, SIN_IFRAME],
  ['aula: tarea', () => `/courses/${c().courseId}/learn?item=${c().assignmentId}`],
  ['aula: cuestionario', () => `/courses/${c().courseId}/learn?item=${quizId}`, cuestionarioPersonalListo],
  ['aula: resultados del cuestionario', () => `/courses/${c().courseId}/learn?item=${quizIntentoId}`, resultadosListos],
  ['panel de entregas', () => `/courses/${c().courseId}/assignments/${c().assignmentId}`],
  ['calendario (agenda)', () => '/calendar'],
  ['calendario (mes)', () => '/calendar?vista=mes'],
  ['perfil', () => '/profile'],
  ['admin: usuarios', () => '/admin/users'],
  ['admin: usuarios que nunca han entrado', () => '/admin/users?neverLoggedIn=true', nuncaHanEntradoListos(c)],
  ['admin: cohortes', () => '/admin/cohorts'],
  ['admin: categorías', () => '/admin/categories'],
  ['admin: periodos', () => '/admin/periods', periodosListos],
  ['ficha de un curso de un periodo cerrado', () => `/courses/${periodos.closedCourseId}`, cursoCerradoListo],
  ['admin: respaldos', () => '/admin/backups'],
  ['admin: plan y pagos', () => '/admin/billing'],
  ['admin: ingresos', () => '/admin/income'],
  ['admin: tema', () => '/admin/theme'],
  ['admin: página principal', () => '/admin/site'],
  ['declaración de accesibilidad', () => ACCESIBILIDAD],
];

test('/login a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
  await page.goto(`http://${tenant.host}/login`);
  await page.getByRole('button', { name: 'Entrar' }).waitFor();
  await expectNoHorizontalOverflow(page);
  await expectAccessible(page);
});

test('la vista de la estudiante (rejilla, unidad y aula) cabe en 320 px', async ({ page, tenant }) => {
  await loginAs(page, tenant, fixture.studentUsername);
  await page.waitForURL(`http://${tenant.host}/`);
  await page.goto(`http://${tenant.host}/courses/${fixture.courseId}`);
  // Rejilla → página de la unidad → fila del ítem → aula; ninguna desborda ni tiene violaciones.
  await expect(page.getByRole('heading', { name: 'Mis unidades de estudio' })).toBeVisible();
  // El recuadro «Tu certificado» (carga diferida) también tiene que caber y ser accesible.
  await expect(page.getByRole('region', { name: 'Tu certificado' }).getByText(/^Te falta completar:/)).toBeVisible();
  await expectNoHorizontalOverflow(page);
  await expectAccessible(page);
  await page.getByRole('link', { name: /Unidad 1 con un título largo/ }).click();
  await page.waitForURL(new RegExp(`/courses/${fixture.courseId}/units/[^/?]+`));
  await expect(page.getByRole('heading', { level: 1, name: /Unidad 1 con un título largo/ })).toBeVisible();
  await expectNoHorizontalOverflow(page);
  await expectAccessible(page);
  await page.getByRole('region', { name: 'Recursos de aprendizaje' }).getByRole('button', { name: /Lectura/ }).click();
  await expect(page.getByRole('link', { name: /Abrir enlace/ })).toBeVisible();
  await expectNoHorizontalOverflow(page);
  await expectAccessible(page);
});

test('el cuestionario de la estudiante a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
  await loginAs(page, tenant, fixture.studentUsername);
  await page.waitForURL(`http://${tenant.host}/`);
  await comprobar(page, tenant.host, `/courses/${fixture.courseId}/learn?item=${quizId}`, cuestionarioEstudianteListo);
});

test('el intento de un cuestionario y su revisión a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
  await loginAs(page, tenant, fixture.studentUsername);
  await page.waitForURL(`http://${tenant.host}/`);
  const base = `tenant/courses/${fixture.courseId}/quizzes/${quizIntentoId}`;
  const { attemptId } = await call<{ attemptId: string }>(page, 'POST', `${base}/attempts`, {});
  const ruta = `/courses/${fixture.courseId}/quizzes/${quizIntentoId}/attempt/${attemptId}`;
  // En curso: el contador fijo arriba, el panel plegado y las tres preguntas.
  await comprobar(page, tenant.host, ruta, async (p) => {
    await expect(p.getByRole('heading', { level: 1, name: 'Intento 1' })).toBeVisible();
    await expect(p.getByRole('timer')).toBeVisible();
    await expect(p.getByRole('button', { name: /^Preguntas: 0 de 3 respondidas/ })).toBeVisible();
    // El orden llega barajado: «Uno» tiene «Subir», «Bajar» o los dos (en medio); basta con ver uno.
    await expect(p.getByRole('button', { name: 'Bajar «Uno»' }).or(p.getByRole('button', { name: 'Subir «Uno»' })).first()).toBeVisible();
  });
  await call(page, 'POST', `${base}/attempts/${attemptId}/submit`);
  await comprobar(page, tenant.host, ruta, async (p) => {
    await expect(p.getByRole('heading', { level: 1, name: 'Revisión del intento 1' })).toBeVisible();
  });
});

test('la actividad SCORM de la estudiante y el reproductor a 320 px: sin desbordamiento y accesibles', async ({ page, tenant }) => {
  test.skip(!hasStorage, NO_STORAGE_REASON);
  await loginAs(page, tenant, fixture.studentUsername);
  await page.waitForURL(`http://${tenant.host}/`);
  await comprobar(page, tenant.host, `/courses/${fixture.courseId}/learn?item=${scormId}`, async (p) => {
    await expect(p.getByRole('link', { name: 'Continuar' })).toBeVisible();
  });
  // El reproductor: el contenido del paquete es de un tercero y axe no lo mira.
  await comprobar(page, tenant.host, `/courses/${fixture.courseId}/scorm/${scormId}`, reproductorListo, { exclude: ['iframe'] });
  // Desplegado, el índice sigue cabiendo (títulos largos de los módulos).
  await page.getByRole('navigation', { name: 'Índice del contenido' }).getByRole('button', { name: 'Índice' }).click();
  await expect(page.getByRole('button', { name: /^Módulo 2: práctica final/ })).toBeVisible();
  await expect(() => expectNoHorizontalOverflow(page)).toPass({ timeout: 5_000, intervals: [100, 250, 500] });
  await expectAccessible(page, { exclude: ['iframe'] });
});

test('«Mis certificados» de la estudiante a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
  await loginAs(page, tenant, fixture.studentUsername);
  await page.waitForURL(`http://${tenant.host}/`);
  await comprobar(page, tenant.host, '/profile/certificates', async (p) => {
    await expect(p.getByText(emitido.code)).toBeVisible();
    await expect(p.getByRole('link', { name: /^Descargar PDF de/ })).toBeVisible();
  });
});

test('«Mis notas» de la estudiante (del curso y de todos sus cursos) a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
  await loginAs(page, tenant, fixture.studentUsername);
  await page.waitForURL(`http://${tenant.host}/`);
  await comprobar(page, tenant.host, `/courses/${fixture.courseId}/grades`, misNotasListas);
  await comprobar(page, tenant.host, '/profile/grades', async (p) => {
    await expect(p.getByRole('heading', { level: 1, name: 'Mis notas' })).toBeVisible();
    await expect(p.getByText('8,50').first()).toBeVisible();
  });
});

test('la verificación pública de un certificado a 320 px (visitante): sin desbordamiento y accesible', async ({ browser, tenant }) => {
  const ctx = await browser.newContext({ viewport: { width: 320, height: 640 } });
  try {
    const page = await ctx.newPage();
    await comprobar(page, tenant.host, `/verificar/${emitido.code}`, async (p) => { await expect(p.getByText('Certificado válido')).toBeVisible(); });
    await comprobar(page, tenant.host, '/verificar', async (p) => { await expect(p.getByRole('button', { name: 'Verificar' })).toBeVisible(); });
  } finally { await ctx.close(); }
});

test('el editor de plantillas y la pestaña «Emitidos» a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/certificates`);
  await hydrated(page);
  const nueva = page.getByRole('button', { name: 'Nueva plantilla' });
  await hydratedControl(nueva);
  await nueva.click();
  await expect(page.getByRole('heading', { name: 'Nueva plantilla', level: 2 })).toBeVisible();
  await page.getByRole('button', { name: 'Añadir firma' }).click();
  await expect(() => expectNoHorizontalOverflow(page)).toPass({ timeout: 5_000, intervals: [100, 250, 500] });
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Volver a las plantillas' }).click();
  await page.getByRole('tab', { name: 'Emitidos' }).click();
  await expect(page.getByText(emitido.code, { exact: true })).toBeVisible();
  await expect(() => expectNoHorizontalOverflow(page)).toPass({ timeout: 5_000, intervals: [100, 250, 500] });
  await expectAccessible(page);
});

test.describe('con la sesión del profesor', () => {
  // Lo que cambia en su vista respecto de la del administrador y la estudiante: gestión de la ficha, aula con el material completo y panel de calificación.
  const rutasProfesor: [string, () => string, Listo?][] = [
    ['ficha: Unidades', () => `/courses/${fixture.courseId}`],
    ['ficha: Participantes', () => `/courses/${fixture.courseId}?tab=participants`],
    ['ficha: Métodos de matrícula', () => `/courses/${fixture.courseId}?tab=methods`],
    ['paralelos del curso', () => `/courses/${fixture.courseId}/groups`, paralelosListos(() => fixture.groupAName, 'gestion')],
    ['certificados del curso', () => `/courses/${fixture.courseId}/certificates`, certificadosListos],
    ['aula: tarea', () => `/courses/${fixture.courseId}/learn?item=${fixture.assignmentId}`],
    ['panel de entregas', () => `/courses/${fixture.courseId}/assignments/${fixture.assignmentId}`],
    ['calificaciones: cuadrícula', () => `/courses/${fixture.courseId}/grades`, cuadriculaLista],
    ['calificaciones: estructura', () => `/courses/${fixture.courseId}/grades`, estructuraLista],
    ['banco de preguntas', () => `/courses/${fixture.courseId}/questions`, bancoListo],
    ['aula: cuestionario', () => `/courses/${fixture.courseId}/learn?item=${quizId}`, cuestionarioPersonalListo],
    ['aula: preguntas del cuestionario', () => `/courses/${fixture.courseId}/learn?item=${quizIntentoId}`, preguntasListas],
  ];
  test.beforeEach(async ({ page, tenant }) => {
    await loginAs(page, tenant, fixture.teacherUsername);
    await page.waitForURL(`http://${tenant.host}/`);
  });
  for (const [nombre, ruta, listo] of rutasProfesor) {
    test(`${nombre} a 320 px: sin desbordamiento y accesible`, async ({ page, tenant }) => {
      await comprobar(page, tenant.host, ruta(), listo);
    });
  }
  test('paralelos del curso con la selección de un paralelo y sus miembros a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
    await page.goto(`http://${tenant.host}/courses/${fixture.courseId}/groups`);
    await hydrated(page);
    await paralelosListos(() => fixture.groupAName, 'gestion')(page);
    await page.getByRole('button', { name: fixture.groupAName, exact: true }).click();
    await expect(page.getByRole('heading', { name: `Miembros de ${fixture.groupAName}` })).toBeVisible();
    await expect(page.getByRole('list', { name: 'Estudiantes' }).getByText(`Persona ${fixture.studentUsername}`)).toBeVisible();
    await expectNoHorizontalOverflow(page);
    await expectAccessible(page);
  });
  test('el editor de preguntas (emparejar) a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
    await page.goto(`http://${tenant.host}/courses/${fixture.courseId}/questions`);
    await hydrated(page);
    await bancoListo(page);
    const nueva = page.getByRole('button', { name: 'Nueva pregunta' });
    await hydratedControl(nueva);
    await nueva.click();
    await page.getByRole('menuitem', { name: 'Emparejar' }).click();
    const editor = page.getByRole('dialog', { name: 'Nueva pregunta: Emparejar' });
    await expect(editor.getByRole('textbox', { name: 'Pregunta del par 1' })).toBeVisible();
    await page.evaluate(() => Promise.race([
      Promise.all(document.getAnimations().filter((a) => a.effect?.getComputedTiming().iterations !== Infinity).map((a) => a.finished.catch(() => undefined))),
      new Promise((resolve) => setTimeout(resolve, 2000)),
    ]));
    await expectNoHorizontalOverflow(page);
    await expectAccessible(page);
  });
  test.describe('actividad SCORM', () => {
    test.skip(!hasStorage, NO_STORAGE_REASON);
    const rutasScorm: [string, Listo][] = [
      ['aula: actividad SCORM (configuración)', scormPersonalListo],
      ['aula: paquete de la actividad SCORM', scormPaqueteListo],
      ['aula: resultados de la actividad SCORM', scormResultadosListos],
    ];
    for (const [nombre, listo] of rutasScorm) {
      test(`${nombre} a 320 px: sin desbordamiento y accesible`, async ({ page, tenant }) => {
        await comprobar(page, tenant.host, `/courses/${fixture.courseId}/learn?item=${scormId}`, listo);
      });
    }
    test('el diálogo «Paquete SCORM» del editor a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
      await page.goto(`http://${tenant.host}/courses/${fixture.courseId}`);
      await hydrated(page);
      const editar = page.getByRole('button', { name: 'Editar contenido' });
      await hydratedControl(editar);
      await editar.click();
      await page.getByRole('button', { name: 'Agregar a «Recursos de aprendizaje» de «Unidad 1 con un título largo para probar el ajuste de línea»' }).click();
      await page.getByRole('menuitem', { name: 'Paquete SCORM' }).click();
      const dialog = page.getByRole('dialog', { name: 'Paquete SCORM' });
      await expect(dialog.getByText(/^Máximo .+\. Solo archivos \.zip\.$/)).toBeVisible();
      await page.evaluate(() => Promise.race([
        Promise.all(document.getAnimations().filter((a) => a.effect?.getComputedTiming().iterations !== Infinity).map((a) => a.finished.catch(() => undefined))),
        new Promise((resolve) => setTimeout(resolve, 2000)),
      ]));
      await expect(() => expectNoHorizontalOverflow(page)).toPass({ timeout: 5_000, intervals: [100, 250, 500] });
      await expectAccessible(page);
    });
  });
  test('el editor de contenido de la unidad a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
    await page.goto(`http://${tenant.host}/courses/${fixture.courseId}`);
    await page.getByRole('button', { name: 'Editar contenido' }).click();
    await expect(page.getByRole('button', { name: 'Nueva unidad' })).toBeVisible();
    await expectNoHorizontalOverflow(page);
    await expectAccessible(page);
  });
});

test.describe('con la sesión de un docente restringido a su paralelo', () => {
  // Variante de solo lectura de la pantalla de paralelos: aviso, sin radios ni botones de gestión.
  test('paralelos del curso (solo lectura) a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
    await loginAs(page, tenant, fixture.editingTeacherUsername);
    await page.waitForURL(`http://${tenant.host}/`);
    await comprobar(page, tenant.host, `/courses/${fixture.courseId}/groups`, paralelosListos(() => fixture.groupAName, 'restringido'));
    await expect(page.getByRole('radio')).toHaveCount(0);
  });
});

test.describe('con la sesión del administrador', () => {
  test.beforeEach(async ({ page, tenant }) => {
    await login(page, tenant);
  });

  for (const [nombre, ruta, listo, axe] of rutas(() => fixture)) {
    test(`${nombre} a 320 px: sin desbordamiento y accesible`, async ({ page, tenant, browser }) => {
      const path = ruta();
      test.skip(REFLOW_EXCLUIDAS.includes(path), 'Excluida del reflow: ver el comentario de REFLOW_EXCLUIDAS');
      test.skip(path === ACCESIBILIDAD && (!platformEmail || !platformPassword), 'E2E_PLATFORM_EMAIL / E2E_PLATFORM_PASSWORD no definidas: sin ellas no se puede configurar el contacto y la declaración responde 404');
      if (path === ACCESIBILIDAD) return conContactoDePlataforma(browser, () => comprobar(page, tenant.host, path));
      await comprobar(page, tenant.host, path, listo, axe);
    });
  }

  test('el diálogo «Importar usuarios» con una vista previa cargada a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
    await page.goto(`http://${tenant.host}/admin/users`);
    await hydrated(page);
    const abrir = page.getByRole('button', { name: 'Importar usuarios' });
    await hydratedControl(abrir);
    await abrir.click();
    const dialog = page.getByRole('dialog', { name: 'Importar usuarios' });
    // Una fila de cada resultado (nueva con paralelo, existente y con error) y correos largos: la tabla apilada debe partirlos. La vista previa no escribe nada.
    const csv = [
      'correo;nombre;usuario;rol;cohorte;curso;rol_curso;paralelo;idioma',
      `una.persona.con.un.correo.muy.largo.para.probar.el.ajuste@institucion-de-ejemplo.test;Persona nueva con un nombre largo;;;;MOV320;student;${fixture.groupAName};`,
      `${fixture.studentUsername}@${tenant.slug}.test;;;;;MOV320;;;`,
      'otra.persona@institucion-de-ejemplo.test;Otra persona;;;;CURSO-QUE-NO-EXISTE;;;',
    ].join('\r\n');
    await dialog.getByLabel('Archivo CSV').setInputFiles({ name: 'alumnos.csv', mimeType: 'text/csv', buffer: Buffer.from(csv, 'utf8') });
    await dialog.getByRole('button', { name: 'Vista previa' }).click();
    const filas = dialog.getByRole('region', { name: 'Filas del archivo' });
    await expect(filas.getByText('No existe ese curso.')).toBeVisible();
    await expect(filas.getByText('Existente')).toBeVisible();
    await expect(() => expectNoHorizontalOverflow(page)).toPass({ timeout: 5_000, intervals: [100, 250, 500] });
    await expectAccessible(page);
  });
});

test.describe('con el ahorro de datos activo', () => {
  test('la marca de la cabecera no desborda a 320 px y el menú de usuario queda dentro de la pantalla', async ({ page, tenant }) => {
    await login(page, tenant);
    await page.context().addCookies([{ name: 'av_ds', value: 'on', url: `http://${tenant.host}` }]);
    for (const path of ['/courses', '/']) {
      await comprobar(page, tenant.host, path);
      // La marca existe para lectores de pantalla (texto sr-only) y el disparador del menú de usuario no queda fuera del viewport.
      await expect(page.getByText('Ahorro de datos activo')).toHaveCount(1);
      const caja = await page.locator('[data-app-topbar] [aria-haspopup="menu"]').last().boundingBox();
      expect(caja, `disparador del menú de usuario en ${path}`).not.toBeNull();
      expect(caja!.x + caja!.width, `borde derecho del menú de usuario en ${path}`).toBeLessThanOrEqual(320);
    }
  });

  test('la cabecera del aula lleva la marca y cabe en 320 px', async ({ page, tenant }) => {
    await login(page, tenant);
    await page.context().addCookies([{ name: 'av_ds', value: 'on', url: `http://${tenant.host}` }]);
    await comprobar(page, tenant.host, `/courses/${fixture.courseId}/learn?item=${fixture.linkId}`);
    await expect(page.locator('header').first().getByText('Ahorro de datos activo')).toHaveCount(1);
  });
});

test.describe('inicio de sesión con Google y Microsoft', () => {
  // Los ajustes de plataforma y el puerto del proveedor simulado son únicos: sso.spec.ts (otro proyecto, a la vez) los usa igual, y el puerto hace de cerrojo.
  test.skip(!platformEmail || !platformPassword, 'E2E_PLATFORM_EMAIL / E2E_PLATFORM_PASSWORD no definidas: sin ellas no se pueden guardar las credenciales de prueba');
  let oidc: FakeOidc;
  /** Correo de 60+ caracteres de la persona que entra con Google: la fila de «Cuentas vinculadas» tiene que partirlo. */
  const correoLargo = `una.persona.con.un.correo.muy.largo.${unique('sso')}@una-institucion-con-un-dominio-bastante-largo.edu.ec`;

  test.beforeAll(async ({ browser, tenant }) => {
    test.setTimeout(240_000);
    oidc = await startFakeOidc(FAKE_OIDC_PORT, 180_000);
    await configureSsoApps(OIDC_APPS);
    const ctx = await browser.newContext();
    try {
      const page = await ctx.newPage();
      await login(page, tenant);
      await call(page, 'PUT', 'tenant/sign-in/google', { enabled: true, signup: 'ANYONE', domains: [] });
      // Microsoft cerrado a dominios largos: la lista de dominios del formulario se pinta con datos reales.
      await call(page, 'PUT', 'tenant/sign-in/microsoft', { enabled: true, signup: 'DOMAINS', domains: ['un-dominio-de-ejemplo-bastante-largo-para-probar.edu.ec', 'otro.edu.ec'] });
    } finally { await ctx.close(); }
  });

  test.afterAll(async () => {
    try { await clearSsoApps(); } finally { await oidc?.close(); }
  });

  test('/login con los botones y el aviso de error a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
    await comprobar(page, tenant.host, '/login?sso_error=cancelled', async (p) => {
      await expect(p.getByRole('link', { name: 'Entrar con Google' })).toBeVisible();
      await expect(p.getByRole('link', { name: 'Entrar con Microsoft' })).toBeVisible();
      await expect(p.locator('[role=alert][data-tone]')).toContainText('Cancelaste el ingreso');
    });
  });

  test('/admin/sign-in a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
    await login(page, tenant);
    await comprobar(page, tenant.host, '/admin/sign-in', async (p) => {
      await expect(p.getByRole('heading', { name: 'Inicio de sesión', level: 1 })).toBeVisible();
      await expect(p.getByText('un-dominio-de-ejemplo-bastante-largo-para-probar.edu.ec')).toHaveCount(0);   // el dominio está en un campo de texto, no en texto suelto
      await expect(p.getByRole('textbox', { name: 'Dominio 1' })).toHaveValue('un-dominio-de-ejemplo-bastante-largo-para-probar.edu.ec');
    });
  });

  test('«Cuentas vinculadas» del perfil con un correo largo a 320 px: sin desbordamiento y accesible', async ({ page, tenant }) => {
    oidc.choose({ email: correoLargo, email_verified: true, name: 'Persona con un correo muy largo' });
    await page.goto(`http://${tenant.host}/login`);
    await page.getByRole('link', { name: 'Entrar con Google' }).click();
    await page.waitForURL(`http://${tenant.host}/`);
    await comprobar(page, tenant.host, '/profile', async (p) => {
      await expect(p.getByRole('heading', { name: 'Cuentas vinculadas', level: 2 })).toBeVisible();
      await expect(p.getByRole('listitem').filter({ hasText: correoLargo })).toBeVisible();
    });
  });

  test('la política de privacidad y los términos (dominio principal) a 320 px: sin desbordamiento y accesibles', async ({ page }) => {
    for (const path of ['/privacidad', '/terminos']) {
      await page.goto(path);
      await page.getByRole('main').first().waitFor();
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
      await expect(() => expectNoHorizontalOverflow(page)).toPass({ timeout: 5_000, intervals: [100, 250, 500] });
      await expectAccessible(page);
    }
  });
});

/** `axe.exclude`: lo que axe no mira (el `iframe` de un paquete SCORM, que es de un tercero). */
async function comprobar(page: Page, host: string, path: string, listo?: Listo, axe: { exclude?: string[] } = {}): Promise<void> {
  await page.goto(`http://${host}${path}`);
  await page.getByRole('main').first().waitFor();
  await hydrated(page);
  await listo?.(page);
  // axe mide el contraste con el color ya compuesto: espera a que terminen los fundidos de entrada.
  await page.evaluate(() => Promise.race([
    Promise.all(document.getAnimations().filter((a) => a.effect?.getComputedTiming().iterations !== Infinity).map((a) => a.finished.catch(() => undefined))),
    new Promise((resolve) => setTimeout(resolve, 2000)),
  ]));
  // El reflow se mide con la página asentada: la vista previa del editor de la portada se escala en cuanto el navegador mide su caja (un cuadro después de pintar).
  await expect(() => expectNoHorizontalOverflow(page)).toPass({ timeout: 5_000, intervals: [100, 250, 500] });
  await expectAccessible(page, axe);
}
