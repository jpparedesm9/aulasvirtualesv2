import { readFile } from 'node:fs/promises';
import type { Download, Locator, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login } from './fixtures';
import { call, createUser, hydrated, hydratedControl, siteTest as test, unique } from './support/site-helpers';

/**
 * Carga masiva de usuarios por CSV, de punta a punta (spec §9 punto 4 a escala de prueba): plantilla, vista previa con sus contadores y
 * el error filtrable, carga con bienvenida, informe y lo que quedó en la institución (cuentas sin contraseña, cohorte, cursos, paralelo
 * y cola de bienvenidas); después, la lista de usuarios con «Nunca han entrado» y «Enviar bienvenida».
 *
 * El trabajo lo procesa el planificador del backend (perfil dev: `app.scheduling.enabled` no se desactiva, una pasada cada 10 s) y las
 * bienvenidas salen por la cola persistida (una pasada por minuto) hacia el proveedor `log` del perfil dev: nada sale a la red. La prueba
 * espera a que la cola las entregue todas al servicio de correo (no solo a que estén en cola): es lo que dice la pantalla.
 * Institución propia (`siteTest`): la lista «Nunca han entrado» y los cupos no dependen de lo que otras pruebas creen.
 */

interface Job {
  id: string; status: string; sendWelcome: boolean; totalPeople: number; processedPeople: number; createdCount: number; existingCount: number;
  errorRows: number; welcomesQueued: number; welcomesDelivered: number; welcomesFailed: number;
}
interface Account { id: string; username: string; email: string; displayName: string; status: string; lastLoginAt: string | null; hasPassword: boolean }
interface Participant { user: { email: string }; roleCode: string; groups: { id: string; name: string }[] }

/** El contenido de una descarga del navegador (la plantilla y el informe se generan como blob y se guardan con `<a download>`). */
async function texto(download: Download): Promise<string> {
  return readFile(await download.path(), 'utf8');
}

/** Pulsa el control y devuelve la descarga que provoca. */
async function descargar(page: Page, control: Locator): Promise<Download> {
  const [download] = await Promise.all([page.waitForEvent('download'), control.click()]);
  return download;
}

/** Un contador de la vista previa o del avance: la tarjeta con su etiqueta y su número. */
const contador = (lista: Locator, etiqueta: string, valor: number | string) =>
  expect(lista.getByRole('listitem').filter({ hasText: etiqueta })).toHaveText(new RegExp(`^${etiqueta}\\s*${valor}$`));

test('un administrador importa usuarios por CSV con vista previa, informe y bienvenidas, y las reenvía desde la lista', async ({ page, tenant }) => {
  test.setTimeout(240_000);
  await login(page, tenant);
  const tag = unique('c');
  const TAG = tag.toUpperCase();

  // Lo que el CSV referencia, preparado por la API: dos cursos, un paralelo en el primero, una cohorte con código y una cuenta que ya existe.
  const mat = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: `MAT${TAG}`, fullName: `Matemática ${TAG}` });
  const len = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: `LEN${TAG}`, fullName: `Lengua ${TAG}` });
  const paralelo = `Paralelo A ${TAG}`;
  const grupo = await call<{ id: string }>(page, 'POST', `tenant/courses/${mat.id}/groups`, { name: paralelo });
  const cohorte = await call<{ id: string }>(page, 'POST', 'tenant/cohorts', { name: `Primero BGU ${TAG}`, idNumber: `COH-${TAG}` });
  const existente = `exist-${tag}`;
  await createUser(page, tenant, existente);
  const correo = (local: string) => `${local}.${tag}@carga.test`;

  await page.goto(`http://${tenant.host}/admin/users`);
  await hydrated(page);
  const abrir = page.getByRole('button', { name: 'Importar usuarios' });
  await hydratedControl(abrir);
  await abrir.click();
  const dialog = page.getByRole('dialog', { name: 'Importar usuarios' });
  await expect(dialog).toBeVisible();

  // La plantilla: cabeceras en el idioma de la interfaz, «;» y BOM para Excel. El CSV de la prueba se escribe sobre su cabecera.
  const plantilla = await descargar(page, dialog.getByRole('button', { name: 'Descargar plantilla' }));
  expect(plantilla.suggestedFilename()).toBe('plantilla-usuarios.csv');
  const [cabecera, ejemplo] = (await texto(plantilla)).split('\r\n');
  expect(cabecera).toBe('﻿correo;nombre;usuario;rol;cohorte;curso;rol_curso;paralelo;idioma;cedula');
  expect(ejemplo).toContain('ana.perez@ejemplo.edu');

  // Columnas: correo;nombre;usuario;rol;cohorte;curso;rol_curso;paralelo;idioma;cedula. Líneas 2…11 del archivo.
  const filas = [
    `${correo('ana')};Ana Importada;;;COH-${TAG};MAT${TAG};student;${paralelo};es`, // 2: nueva, cohorte + curso + paralelo
    `${correo('ana')};Ana Importada;;;;LEN${TAG};;;`, // 3: la misma persona, segundo curso
    `${correo('beto')};Beto Importado;;;COH-${TAG};MAT${TAG};;;`, // 4
    `${existente}@${tenant.slug}.test;;;;;LEN${TAG};;;`, // 5: cuenta que ya existe, solo se matricula
    `${correo('carla')};Carla Importada;;;COH-${TAG};;;;`, // 6: solo cohorte
    `${correo('dario')};Darío Importado;;;;;;;`, // 7: solo la cuenta (con tilde: UTF-8)
    `${correo('elena')};Elena Importada;;;;MAT${TAG};teacher;;`, // 8: docente del curso
    `${correo('fabian')};Fabián Importado;;;;LEN${TAG};;;`, // 9
    `${correo('gus')};Gus Importado;;;;NOEXISTE${TAG};;;`, // 10: error, el curso no existe
    'correo-invalido;Hugo Importado;;;;;;;', // 11: error, correo no válido
  ];
  const csv = `${cabecera}\r\n${filas.join('\r\n')}\r\n`;
  await dialog.getByLabel('Archivo CSV').setInputFiles({ name: 'alumnos.csv', mimeType: 'text/csv', buffer: Buffer.from(csv, 'utf8') });

  // Vista previa: contadores, usuario propuesto y motivo de cada error; «Solo errores» deja únicamente las dos filas con error.
  await dialog.getByRole('button', { name: 'Vista previa' }).click();
  await expect(dialog.getByRole('heading', { name: 'Resultado de la vista previa' })).toBeVisible();
  const resumen = dialog.getByRole('list', { name: 'Resumen de la vista previa' });
  await contador(resumen, 'Cuentas nuevas', 6);
  await contador(resumen, 'Cuentas existentes', 1);
  await contador(resumen, 'Asignaciones', 9);
  await contador(resumen, 'Filas con error', 2);
  const tabla = dialog.getByRole('region', { name: 'Filas del archivo' });
  const fila = (email: string) => tabla.getByRole('row').filter({ hasText: email });
  await expect(fila(correo('ana')).first()).toContainText(`ana.${tag}`);
  await expect(fila(correo('ana')).first()).toContainText('Nueva');
  await expect(fila(`${existente}@${tenant.slug}.test`)).toContainText('Existente');
  await expect(fila(correo('gus'))).toContainText('No existe ese curso.');
  await expect(fila('correo-invalido')).toContainText('El correo no es válido.');
  await expectAccessible(page);
  await dialog.getByRole('checkbox', { name: 'Solo errores' }).check();
  await expect(fila(correo('ana'))).toHaveCount(0);
  await expect(tabla.getByRole('row').filter({ hasText: 'Error' })).toHaveCount(2);
  await dialog.getByRole('checkbox', { name: 'Solo errores' }).uncheck();
  await expect(fila(correo('ana'))).toHaveCount(2);

  // Importar con bienvenida (marcada por defecto) y esperar a que el planificador termine el trabajo.
  await expect(dialog.getByRole('checkbox', { name: 'Enviar correo de bienvenida' })).toBeChecked();
  await dialog.getByRole('button', { name: 'Importar', exact: true }).click();
  await expect(dialog.getByRole('heading', { name: 'Avance de la carga' })).toBeVisible();
  await expect(dialog.getByRole('status').filter({ hasText: 'Terminada' })).toBeVisible({ timeout: 90_000 });
  await expect(dialog.getByText('7 de 7 personas procesadas')).toBeVisible();

  const [job] = await call<Job[]>(page, 'GET', 'tenant/user-imports');
  if (!job) throw new Error('sin importación');
  expect(job).toMatchObject({ status: 'COMPLETED', sendWelcome: true, totalPeople: 7, processedPeople: 7, createdCount: 6, existingCount: 1, errorRows: 2 });

  // El informe: BOM, «;», en el idioma de quien lanzó la carga, una fila por línea del archivo con el usuario que quedó.
  const informe = await descargar(page, dialog.getByRole('button', { name: 'Descargar informe' }));
  expect(informe.suggestedFilename()).toMatch(/^importacion-\d{4}-\d{2}-\d{2}\.csv$/);
  const lineas = (await texto(informe)).split('\r\n').filter(Boolean);
  expect(lineas[0]).toBe('﻿linea;correo;usuario;resultado;motivo');
  expect(lineas).toHaveLength(11);
  expect(lineas).toContain(`2;${correo('ana')};ana.${tag};CREADA;`);
  expect(lineas).toContain(`5;${existente}@${tenant.slug}.test;${existente};EXISTENTE;`);
  expect(lineas).toContain(`7;${correo('dario')};dario.${tag};CREADA;`);
  expect(lineas.find((l) => l.startsWith('10;'))).toMatch(/;ERROR;No existe ese curso\.$/);
  expect(lineas.find((l) => l.startsWith('11;'))).toMatch(/^11;correo-invalido;;ERROR;El correo no es válido\.$/);

  // Por la API: las cuentas nuevas existen, activas, sin contraseña y sin haber entrado; la que ya existía conserva la suya.
  const cuentas = (await call<{ content: Account[] }>(page, 'GET', `tenant/users?query=${tag}&size=50`)).content;
  const nuevas = ['ana', 'beto', 'carla', 'dario', 'elena', 'fabian'].map((l) => cuentas.find((c) => c.email === correo(l)));
  for (const c of nuevas) expect(c, 'cuenta creada por la carga').toMatchObject({ status: 'ACTIVE', hasPassword: false, lastLoginAt: null });
  expect(nuevas.map((c) => c!.username)).toEqual(['ana', 'beto', 'carla', 'dario', 'elena', 'fabian'].map((l) => `${l}.${tag}`));
  expect(cuentas.find((c) => c.username === existente)).toMatchObject({ hasPassword: true });
  expect(cuentas.some((c) => c.email === correo('gus'))).toBe(false);

  // Cohorte, cursos y paralelo.
  const miembros = await call<{ email: string }[]>(page, 'GET', `tenant/cohorts/${cohorte.id}/members`);
  expect(miembros.map((m) => m.email).sort()).toEqual([correo('ana'), correo('beto'), correo('carla')].sort());
  const participantes = async (courseId: string) => (await call<{ content: Participant[] }>(page, 'GET', `tenant/courses/${courseId}/participants?size=50`)).content;
  const enMat = await participantes(mat.id);
  expect(enMat.map((p) => p.user.email).sort()).toEqual([correo('ana'), correo('beto'), correo('elena')].sort());
  expect(enMat.find((p) => p.user.email === correo('ana'))!.groups).toEqual([{ id: grupo.id, name: paralelo }]);
  expect(enMat.find((p) => p.user.email === correo('elena'))!.roleCode).toBe('teacher');
  const enLen = await participantes(len.id);
  expect(enLen.map((p) => p.user.email).sort()).toEqual([correo('ana'), `${existente}@${tenant.slug}.test`, correo('fabian')].sort());

  // La cola: una bienvenida por cuenta nueva (la existente no recibe), entregadas al servicio de correo a su ritmo (una pasada por minuto).
  await expect.poll(async () => {
    const j = await call<Job>(page, 'GET', `tenant/user-imports/${job.id}`);
    return [j.welcomesQueued, j.welcomesDelivered, j.welcomesFailed];
  }, { timeout: 100_000, intervals: [2_000, 5_000] }).toEqual([6, 6, 0]);
  // El diálogo sigue leyendo mientras quedan bienvenidas (cada 15 s) y nunca dice «recibidas».
  await expect(dialog.getByText('Bienvenidas entregadas al servicio de correo: 6 de 6')).toBeVisible({ timeout: 30_000 });
  await dialog.getByRole('button', { name: 'Cerrar' }).first().click();
  await expect(dialog).toHaveCount(0);

  // Cerrado el diálogo, la carga terminada no se pierde: al reabrirlo, su resumen y su informe están encima del selector de archivo.
  await abrir.click();
  await expect(dialog).toBeVisible();
  const ultima = dialog.getByRole('region', { name: 'Última carga' });
  await expect(ultima).toBeVisible();
  await expect(ultima.getByText('Terminada')).toBeVisible();
  const totales = ultima.getByRole('list');
  await contador(totales, 'Creadas', 6);
  await contador(totales, 'Existentes', 1);
  await contador(totales, 'Filas con error', 2);
  await expect(ultima.getByText('Bienvenidas entregadas al servicio de correo: 6 de 6')).toBeVisible();
  await expect(dialog.getByLabel('Archivo CSV')).toBeVisible();
  await expectAccessible(page);
  const deNuevo = await descargar(page, ultima.getByRole('button', { name: 'Descargar informe' }));
  expect(deNuevo.suggestedFilename()).toBe(informe.suggestedFilename());
  expect((await texto(deNuevo)).split('\r\n').filter(Boolean)).toEqual(lineas);
  await dialog.getByRole('button', { name: 'Cancelar' }).click();
  await expect(dialog).toHaveCount(0);

  // Lista de usuarios con «Nunca han entrado»: salen las importadas y la existente (nunca entró); no el administrador.
  const filtro = page.getByRole('checkbox', { name: 'Nunca han entrado' });
  await hydratedControl(filtro);
  // La casilla refleja la URL: se marca cuando llega la navegación, no al hacer clic (por eso no `check()`).
  await filtro.click();
  await page.waitForURL(/neverLoggedIn=true/);
  await expect(filtro).toBeChecked();
  await expect(page.getByRole('link', { name: /Ana Importada/ })).toBeVisible();
  await expect(page.getByRole('link', { name: /Fabián Importado/ })).toBeVisible();
  await expect(page.getByRole('link', { name: /Admin E2E/ })).toHaveCount(0);

  // «Enviar bienvenida» a dos personas seleccionadas: ambas vuelven a la cola.
  await page.getByRole('checkbox', { name: 'Seleccionar a Ana Importada' }).check();
  await page.getByRole('checkbox', { name: 'Seleccionar a Beto Importado' }).check();
  await expect(page.getByText('2 seleccionadas')).toBeVisible();
  await page.getByRole('button', { name: 'Enviar bienvenida' }).click();
  // El aviso (el anuncio para el lector de pantalla repite el texto con otro prefijo: se busca el visible, exacto).
  await expect(page.getByText('2 en cola; 0 ya habían entrado o no están activas', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Enviar bienvenida' })).toHaveCount(0);

  // Quien ya entró se salta: el administrador.
  const admin = cuentasDe(await call<{ content: Account[] }>(page, 'GET', `tenant/users?query=${encodeURIComponent(tenant.adminEmail)}`));
  expect(await call(page, 'POST', 'tenant/users/welcome', { userIds: [admin.id] })).toEqual({ queued: 0, skipped: 1 });
  await expectAccessible(page);
});

/** La única cuenta de una búsqueda exacta. */
function cuentasDe(page: { content: Account[] }): Account {
  expect(page.content).toHaveLength(1);
  return page.content[0]!;
}
