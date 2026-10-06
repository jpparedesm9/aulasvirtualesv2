// Capturas y métricas responsive: 375x812 (móvil, táctil) y 768x1024 (tablet) en 6 páginas + estados de drawers.
const { chromium } = require('/opt/node-tools/node_modules/playwright');
const fs = require('fs');
const BASE = 'http://localhost:8080', OUT = process.env.OUT || __dirname;
const SHOT = '/home/user/aulasvirtualesv2/memory/attachments/moodle-ui';
const login = async (b, u, p) => {
  const c = await b.newContext({ viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
  for (let i = 0; i < 6; i++) { await pg.goto(BASE + '/login/index.php'); await pg.fill('#username', u); await pg.fill('#password', p); await Promise.all([pg.waitForNavigation(), pg.click('#loginbtn')]); if (!/login\/index/.test(pg.url())) break; await pg.waitForTimeout(1500); }
  const st = await c.storageState(); await c.close(); return st;
};
const metrics = () => {
  const vis = e => { const r = e.getBoundingClientRect(); const s = getComputedStyle(e); return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none' && r.bottom > 0 && r.right > 0 && r.left < innerWidth; };
  const inter = [...document.querySelectorAll('a[href],button,input:not([type=hidden]),select,textarea,[role=button]')].filter(vis);
  const small = inter.filter(e => { const r = e.getBoundingClientRect(); return r.width < 44 || r.height < 44; });
  const small24 = inter.filter(e => { const r = e.getBoundingClientRect(); return r.width < 24 || r.height < 24; });
  const fs = [...document.querySelectorAll('p,li,td,a,span,label,button')].filter(vis).map(e => parseFloat(getComputedStyle(e).fontSize)).filter(Boolean);
  const meta = document.querySelector('meta[name=viewport]')?.content;
  const navToggler = [...document.querySelectorAll('button')].filter(vis).map(b => (b.getAttribute('aria-label') || b.innerText || '').trim().slice(0, 30)).filter(Boolean).slice(0, 8);
  const primary = [...document.querySelectorAll('nav.navbar .primary-navigation a, nav.moremenu a, nav[aria-label="Site navigation"] a')].filter(vis).map(a => a.innerText.trim()).slice(0, 8);
  return { sw: document.documentElement.scrollWidth, cw: document.documentElement.clientWidth, interactive: inter.length, below44: small.length, below24: small24.length, minFont: Math.min(...fs), medFont: fs.sort((a, b) => a - b)[Math.floor(fs.length / 2)], viewportMeta: meta, visibleButtons: navToggler, primaryVisible: primary,
    drawers: { courseindex: !!document.querySelector('#theme_boost-drawers-courseindex'), blocks: !!document.querySelector('#theme_boost-drawers-blocks'), courseindexOpen: document.querySelector('#theme_boost-drawers-courseindex')?.classList.contains('show') || false },
    bodyScrollH: document.body.scrollHeight };
};
(async () => {
  const b = await chromium.launch({ args: ['--no-sandbox'] });
  const S = await login(b, 'student1', 'Pass1234!x'), T = await login(b, 'teacher1', 'Pass1234!x');
  const sc = await b.newContext({ storageState: S }); const sp = await sc.newPage(); await sp.goto(BASE + '/mod/quiz/view.php?id=6');
  await sp.getByRole('button', { name: /attempt quiz|re-attempt|continue/i }).first().click(); await sp.waitForSelector('.que'); const quizUrl = sp.url().replace(BASE, ''); await sc.close();
  const tc = await b.newContext({ storageState: T }); const tp = await tc.newPage(); await tp.goto(BASE + '/course/view.php?id=2'); const sk = await tp.evaluate(() => M.cfg.sesskey);
  await tp.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sk); const TE = await tc.storageState(); await tp.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sk); const T2 = await tc.storageState(); await tc.close();
  const PAGES = [['dashboard', S, '/my/'], ['curso-alumno', S, '/course/view.php?id=2'], ['quiz', S, quizUrl], ['foro', S, '/mod/forum/view.php?id=5'], ['curso-docente-edicion', TE, '/course/view.php?id=2'], ['calificador', T2, '/grade/report/grader/index.php?id=2&perpage=20']];
  const VPS = [['movil-375', { width: 375, height: 812 }, { isMobile: true, hasTouch: true, deviceScaleFactor: 2, userAgent: 'Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36' }], ['tablet-768', { width: 768, height: 1024 }, { isMobile: true, hasTouch: true, deviceScaleFactor: 1 }]];
  const res = [];
  for (const [vn, vp, opt] of VPS) for (const [n, st, p] of PAGES) {
    const c = await b.newContext({ storageState: st, viewport: vp, ...opt }); const pg = await c.newPage();
    if (n.includes('edicion')) { await pg.goto(BASE + '/course/view.php?id=2'); const sk = await pg.evaluate(() => M.cfg.sesskey); await pg.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sk, { waitUntil: 'networkidle' }); }
    else await pg.goto(BASE + p, { waitUntil: 'networkidle', timeout: 90000 }).catch(() => {});
    await pg.waitForTimeout(800);
    const m = await pg.evaluate(metrics); m.page = n; m.vp = vn; res.push(m);
    await pg.screenshot({ path: `${SHOT}/${vn === 'movil-375' ? '107' : '108'}-${vn}-${n}.jpg`, type: 'jpeg', quality: 50 });
    console.log(vn, n.padEnd(22), 'overflow', m.sw > m.cw + 1 ? m.sw : 'no', 'interact', m.interactive, '<44px', m.below44, '<24px', m.below24, 'minFont', m.minFont, 'drawers', JSON.stringify(m.drawers), m.visibleButtons.slice(0, 4));
    if (vn === 'movil-375' && ['curso-alumno', 'dashboard', 'quiz'].includes(n)) {
      // abrir drawers
      const states = {};
      for (const [lab, name] of [['menu-principal', /side panel/i], ['indice', /open course index/i], ['bloques', /open block drawer/i], ['usuario', /user menu/i]]) {
        const el = pg.getByRole('button', { name }).first(); const el2 = lab === 'usuario' ? pg.locator('#user-menu-toggle') : el;
        if (!(await el2.count()) || !(await el2.isVisible().catch(() => false))) { states[lab] = 'no visible'; continue; }
        await el2.click().catch(() => {}); await pg.waitForTimeout(1000);
        await pg.screenshot({ path: `${SHOT}/109-movil-375-${n}-${lab}.jpg`, type: 'jpeg', quality: 50 });
        states[lab] = await pg.evaluate(() => ({ drawerShown: [...document.querySelectorAll('.drawer.show, .drawer.drawer-open, [data-region=right-hand-drawer].show')].map(d => d.id || d.className.slice(0, 30)), primaryOpen: !!document.querySelector('.navbar-collapse.show, .primary-navigation .show'), sw: document.documentElement.scrollWidth, backdrop: !!document.querySelector('.drawer-backdrop, .modal-backdrop') }));
        await pg.keyboard.press('Escape'); await pg.waitForTimeout(500); states[lab].escapeClosed = await pg.evaluate(() => !document.querySelector('.drawer.show, .drawer.drawer-open')); if (!states[lab].escapeClosed) { await pg.locator('.drawer.show [data-action=closedrawer], .drawer.drawer-open [data-action=closedrawer]').first().click().catch(() => {}); await pg.waitForTimeout(500); }
      }
      m.drawerStates = states; console.log('  drawers', n, JSON.stringify(states).slice(0, 300));
    }
    if (n.includes('edicion')) { const sk2 = await pg.evaluate(() => M.cfg.sesskey).catch(() => ''); if (sk2) await pg.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sk2).catch(() => {}); }
    await c.close();
  }
  fs.writeFileSync(OUT + '/responsive.json', JSON.stringify(res, null, 1));
  await b.close();
})();
