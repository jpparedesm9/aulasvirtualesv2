const { chromium } = require('/opt/node-tools/node_modules/playwright');
const fs = require('fs');
const OUT = '/home/user/aulasvirtualesv2/memory/attachments/moodle-ui';
const BASE = 'http://localhost:8080';
const roles = {
  admin: { u: 'admin', p: 'Admin123!', pages: [
    ['01-admin-dashboard', '/my/'],
    ['02-admin-panel-busqueda', '/admin/search.php'],
    ['03-admin-plugins', '/admin/plugins.php'],
    ['04-admin-usuarios', '/admin/user.php'],
    ['05-admin-roles', '/admin/roles/manage.php'],
    ['06-admin-rol-editingteacher', '/admin/roles/define.php?action=view&roleid=3'],
    ['07-admin-gestion-cursos', '/course/management.php'],
    ['08-admin-webservices', '/admin/settings.php?section=webservicesoverview'],
    ['09-admin-tareas-programadas', '/admin/tool/task/scheduledtasks.php'],
    ['10-admin-reportbuilder', '/reportbuilder/index.php'],
    ['11-admin-ia-proveedores', '/admin/settings.php?section=aiprovider'],
    ['12-admin-mfa', '/admin/settings.php?section=managemfa'],
    ['13-admin-cohortes', '/cohort/index.php'],
    ['14-admin-insignias', '/badges/index.php?type=1'],
  ]},
  teacher1: { u: 'teacher1', p: 'Pass1234!x', pages: [
    ['20-docente-dashboard', '/my/'],
    ['21-docente-curso', '/course/view.php?id=2'],
    ['22-docente-resumen-curso', '/course/overview.php?id=2'],
    ['23-docente-participantes', '/user/index.php?id=2'],
    ['24-docente-metodos-matricula', '/enrol/instances.php?id=2'],
    ['25-docente-calificador', '/grade/report/grader/index.php?id=2'],
    ['26-docente-config-curso', '/course/edit.php?id=2'],
    ['27-docente-banco-preguntas', '/question/edit.php?courseid=2'],
    ['28-docente-finalizacion', '/course/completion.php?id=2'],
    ['29-docente-grupos', '/group/index.php?id=2'],
    ['30-docente-permisos-curso', '/admin/roles/permissions.php?contextid=__CTX__'],
    ['31-docente-copia-seguridad', '/backup/backup.php?id=2'],
  ]},
  student1: { u: 'student1', p: 'Pass1234!x', pages: [
    ['40-estudiante-dashboard', '/my/'],
    ['41-estudiante-curso', '/course/view.php?id=2'],
    ['42-estudiante-calificaciones', '/grade/report/user/index.php?id=2'],
    ['43-estudiante-mensajes', '/message/index.php'],
    ['44-estudiante-calendario', '/calendar/view.php?view=month'],
    ['45-estudiante-perfil', '/user/profile.php'],
  ]},
};
(async () => {
  const browser = await chromium.launch({ executablePath: '/opt/pw-browsers/chromium-1194/chrome-linux/chrome', args: ['--no-sandbox'] }).catch(async () => chromium.launch({ args: ['--no-sandbox'] }));
  const metrics = [];
  for (const [name, r] of Object.entries(roles)) {
    const ctx = await browser.newContext({ viewport: { width: 1366, height: 850 } });
    const page = await ctx.newPage();
    await page.goto(BASE + '/login/index.php');
    await page.fill('#username', r.u); await page.fill('#password', r.p);
    await Promise.all([page.waitForNavigation({ waitUntil: 'load' }), page.click('#loginbtn')]);
    for (let [file, path] of r.pages) {
      if (path.includes('__CTX__')) { path = path.replace('__CTX__', process.env.CTXID || '1'); }
      let reqs = 0, bytes = 0;
      const onResp = async (resp) => { reqs++; try { const h = resp.headers()['content-length']; if (h) bytes += +h; } catch {} };
      page.on('response', onResp);
      const t0 = Date.now();
      let status = 0, title = '';
      try {
        const resp = await page.goto(BASE + path, { waitUntil: 'networkidle', timeout: 60000 });
        status = resp ? resp.status() : 0;
        title = await page.title();
      } catch (e) { title = 'ERR ' + e.message.slice(0, 80); }
      const ms = Date.now() - t0;
      page.off('response', onResp);
      const dom = await page.evaluate(() => document.getElementsByTagName('*').length).catch(() => 0);
      await page.screenshot({ path: `${OUT}/${file}.jpg`, type: 'jpeg', quality: 55 }).catch(() => {});
      metrics.push({ role: name, file, path, status, title, ms, reqs, dom });
      console.log(name, file, status, ms + 'ms', reqs + 'req', dom + 'dom', '|', title);
    }
    await ctx.close();
  }
  fs.writeFileSync('/tmp/claude-0/-home-user-aulasvirtualesv2/0778e5aa-2760-55b3-91c5-0a5a13f90930/scratchpad/metrics.json', JSON.stringify(metrics, null, 1));
  await browser.close();
})();
