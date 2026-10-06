// Auditoría de accesibilidad con axe-core 4.14 (npm) + comprobaciones manuales automatizadas (Playwright).
// Requiere: npm i axe-core (4.14.0) y AXE=/ruta/node_modules/axe-core/axe.min.js (por defecto ./node_modules/axe-core/axe.min.js)
// Uso: node a11y.js   -> a11y-results.json
const { chromium } = require('/opt/node-tools/node_modules/playwright');
const fs = require('fs'), path = require('path');
const AXE = fs.readFileSync(process.env.AXE || path.join(__dirname, 'node_modules/axe-core/axe.min.js'), 'utf8');
const BASE = 'http://localhost:8080';
const OUT = process.env.OUT || __dirname;
const login = async (b, u, p) => {
  const c = await b.newContext({ viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
  for (let i = 0; i < 6; i++) {
    await pg.goto(BASE + '/login/index.php'); await pg.fill('#username', u); await pg.fill('#password', p);
    await Promise.all([pg.waitForNavigation(), pg.click('#loginbtn')]);
    if (!/login\/index/.test(pg.url())) break; await pg.waitForTimeout(1500);
  }
  const st = await c.storageState(); await c.close(); return st;
};
// ---- funciones que se ejecutan en la página ----
const inPage = {
  structure: () => {
    const vis = e => { const r = e.getBoundingClientRect(); const s = getComputedStyle(e); return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none'; };
    const lm = [...document.querySelectorAll('header,nav,main,aside,footer,section[aria-label],form[aria-label],[role=banner],[role=navigation],[role=main],[role=complementary],[role=contentinfo],[role=region],[role=search]')].filter(vis)
      .map(e => (e.getAttribute('role') || e.tagName.toLowerCase()) + (e.getAttribute('aria-label') ? `[${e.getAttribute('aria-label').slice(0, 30)}]` : (e.getAttribute('aria-labelledby') ? '[labelledby]' : '')));
    const hs = [...document.querySelectorAll('h1,h2,h3,h4,h5,h6,[role=heading]')].filter(vis).map(h => +(h.tagName[1] || h.getAttribute('aria-level') || 2));
    let jumps = 0; for (let i = 1; i < hs.length; i++) if (hs[i] - hs[i - 1] > 1) jumps++;
    const imgs = [...document.images].filter(vis); const noalt = imgs.filter(i => !i.hasAttribute('alt'));
    const emptyalt = imgs.filter(i => i.getAttribute('alt') === '').length;
    const name = e => (e.getAttribute('aria-label') || (e.getAttribute('aria-labelledby') && document.getElementById(e.getAttribute('aria-labelledby').split(' ')[0])?.textContent) || e.textContent || e.title || e.value || e.querySelector('img[alt]')?.alt || '').trim();
    const btnNoName = [...document.querySelectorAll('button,[role=button],a[href]')].filter(vis).filter(e => !name(e)).length;
    const ctrls = [...document.querySelectorAll('input:not([type=hidden]):not([type=submit]):not([type=button]),select,textarea')].filter(vis);
    const noLabel = ctrls.filter(c => !(c.labels && c.labels.length) && !c.getAttribute('aria-label') && !c.getAttribute('aria-labelledby') && !c.title).length;
    const live = [...document.querySelectorAll('[aria-live],[role=alert],[role=status],[role=log]')].map(e => (e.getAttribute('role') || '') + '/' + (e.getAttribute('aria-live') || ''));
    const aria = {}; document.querySelectorAll('[role]').forEach(e => aria[e.getAttribute('role')] = (aria[e.getAttribute('role')] || 0) + 1);
    const skip = document.querySelector('a[href^="#"]');
    return { lang: document.documentElement.lang, title: document.title, landmarks: lm, h1count: hs.filter(x => x === 1).length, headings: hs.length, headingSeq: hs.slice(0, 40).join(''), headingJumps: jumps,
      imgs: imgs.length, imgNoAlt: noalt.length, imgEmptyAlt: emptyalt, nameless: btnNoName, controls: ctrls.length, noLabel, live, roles: aria, firstAnchor: skip ? (skip.textContent || '').trim().slice(0, 40) + ' -> ' + skip.getAttribute('href') : null,
      tabindexPos: document.querySelectorAll('[tabindex]:not([tabindex="0"]):not([tabindex="-1"])').length, domNodes: document.getElementsByTagName('*').length };
  },
  contrast: () => {
    const lum = ([r, g, b]) => { const f = v => { v /= 255; return v <= .03928 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4); }; return .2126 * f(r) + .7152 * f(g) + .0722 * f(b); };
    const parse = c => { const m = c.match(/rgba?\(([^)]+)\)/); if (!m) return null; const p = m[1].split(/[ ,\/]+/).filter(Boolean).map(Number); return { r: p[0], g: p[1], b: p[2], a: p.length > 3 ? p[3] : 1 }; };
    const bgOf = e => { let c = { r: 255, g: 255, b: 255 }; const stack = []; for (let n = e; n; n = n.parentElement) { const p = parse(getComputedStyle(n).backgroundColor); if (p && p.a > 0) { stack.push(p); if (p.a >= 1) break; } } for (const p of stack.reverse()) c = { r: c.r * (1 - p.a) + p.r * p.a, g: c.g * (1 - p.a) + p.g * p.a, b: c.b * (1 - p.a) + p.b * p.a }; return c; };
    const sels = ['a', 'button', '.text-muted', 'h1', 'h2', 'h3', 'label', 'footer a', '.nav-link', '.breadcrumb a', 'small', '.badge', '.btn-primary', '.btn-secondary', '.dimmed_text', '.activity-description', 'th', '.form-text', 'input::placeholder'];
    const out = [];
    for (const s of sels) {
      const els = [...document.querySelectorAll(s.replace('::placeholder', ''))].filter(e => { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0 && (e.textContent || e.placeholder || '').trim(); }).slice(0, 4);
      for (const e of els) {
        const st = getComputedStyle(e); const ph = s.includes('placeholder'); const fg = parse(ph ? getComputedStyle(e, '::placeholder').color : st.color); if (!fg) continue; const bg = bgOf(e);
        const a = fg.a; const f = { r: fg.r * a + bg.r * (1 - a), g: fg.g * a + bg.g * (1 - a), b: fg.b * a + bg.b * (1 - a) };
        const l1 = lum([f.r, f.g, f.b]), l2 = lum([bg.r, bg.g, bg.b]); const ratio = (Math.max(l1, l2) + .05) / (Math.min(l1, l2) + .05);
        const size = parseFloat(st.fontSize), bold = +st.fontWeight >= 700; const large = size >= 24 || (size >= 18.66 && bold);
        out.push({ sel: s, text: (e.textContent || e.placeholder).trim().slice(0, 25), ratio: +ratio.toFixed(2), size: +size.toFixed(1), need: large ? 3 : 4.5, pass: ratio >= (large ? 3 : 4.5) });
      }
    }
    return out;
  },
  overflow: () => ({ sw: document.documentElement.scrollWidth, cw: document.documentElement.clientWidth, wide: [...document.querySelectorAll('body *')].filter(e => { const r = e.getBoundingClientRect(); return r.right > innerWidth + 2 && r.width > 0 && getComputedStyle(e).position !== 'fixed'; }).slice(0, 5).map(e => e.tagName + '.' + (e.className || '').toString().split(' ')[0]) }),
};
async function focusAudit(pg, n = 14) {
  await pg.evaluate(() => { document.activeElement && document.activeElement.blur(); window.scrollTo(0, 0); });
  const rows = [];
  for (let i = 0; i < n; i++) {
    await pg.keyboard.press('Tab');
    rows.push(await pg.evaluate(() => { const e = document.activeElement; if (!e || e === document.body) return null; const s = getComputedStyle(e); const r = e.getBoundingClientRect();
      return { tag: e.tagName.toLowerCase(), txt: (e.getAttribute('aria-label') || e.textContent || e.value || '').trim().slice(0, 28), outline: s.outlineStyle !== 'none' && parseFloat(s.outlineWidth) > 0, shadow: s.boxShadow !== 'none', vis: r.width > 0 && r.height > 0 }; }));
  }
  return rows;
}
async function axeRun(pg, tags) {
  await pg.evaluate(AXE);
  return pg.evaluate(async (tags) => { const r = await axe.run(document, { runOnly: { type: 'tag', values: tags }, resultTypes: ['violations', 'incomplete'] });
    const f = v => ({ id: v.id, impact: v.impact, help: v.help, nodes: v.nodes.length, wcag: v.tags.filter(t => /^wcag\d+$|^wcag2\d?a+$|^wcag\d{3}$/.test(t) || /^wcag\d+(a|aa)$/.test(t)).join(','), ex: v.nodes.slice(0, 2).map(n => n.target.join(' ').slice(0, 90)) });
    return { v: r.violations.map(f), inc: r.incomplete.map(f), passes: r.passes.length, ver: axe.version }; }, tags);
}
(async () => {
  const b = await chromium.launch({ args: ['--no-sandbox'] });
  const st = { admin: await login(b, 'admin', 'Admin123!'), teacher: await login(b, 'teacher1', 'Pass1234!x'), student: await login(b, 'student1', 'Pass1234!x') };
  // intento de quiz en curso (alumno)
  const sc = await b.newContext({ storageState: st.student }); const sp = await sc.newPage();
  await sp.goto(BASE + '/mod/quiz/view.php?id=6'); await sp.getByRole('button', { name: /attempt quiz|re-attempt|continue/i }).first().click();
  await sp.waitForSelector('.que', { timeout: 30000 }); const quizUrl = sp.url(); await sc.close();
  const tc0 = await b.newContext({ storageState: st.teacher }); const tp0 = await tc0.newPage(); await tp0.goto(BASE + '/course/view.php?id=2');
  const sesskey = await tp0.evaluate(() => M.cfg.sesskey); await tp0.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sesskey); st.teacherEdit = await tc0.storageState();
  await tp0.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sesskey); st.teacher = await tc0.storageState(); await tc0.close();
  const PAGES = [
    ['login', null, '/login/index.php'], ['dashboard-alumno', 'student', '/my/'], ['curso-alumno', 'student', '/course/view.php?id=2'],
    ['quiz-intento', 'student', quizUrl.replace(BASE, '')], ['foro', 'student', '/mod/forum/view.php?id=5'], ['tarea-alumno', 'student', '/mod/assign/view.php?id=1'],
    ['curso-docente-edicion', 'teacherEdit', '/course/view.php?id=2'], ['calificador', 'teacher', '/grade/report/grader/index.php?id=2&perpage=20'],
    ['participantes', 'teacher', '/user/index.php?id=2&perpage=20'], ['admin-plugins', 'admin', '/admin/plugins.php'], ['admin-ajustes', 'admin', '/admin/settings.php?section=themesettingsboost'],
    ['perfil-preferencias', 'student', '/user/preferences.php'],
  ];
  const res = [];
  for (const [name, role, p] of PAGES) {
    const ctx = await b.newContext({ storageState: role ? st[role] : undefined, viewport: { width: 1366, height: 850 } }); const pg = await ctx.newPage();
    try {
      if (name.includes('edicion')) { await pg.goto(BASE + '/course/view.php?id=2'); const sk = await pg.evaluate(() => M.cfg.sesskey); await pg.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sk, { waitUntil: 'networkidle' }); }
      else await pg.goto(BASE + p, { waitUntil: 'networkidle', timeout: 90000 }).catch(() => {});
      await pg.waitForTimeout(600);
      const r = { page: name, url: p };
      r.structure = await pg.evaluate(inPage.structure);
      r.axe = await axeRun(pg, ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']);
      r.axeBP = (await axeRun(pg, ['best-practice'])).v;
      r.contrast = await pg.evaluate(inPage.contrast);
      r.focus = await focusAudit(pg, 12);
      // 200 % zoom (1366/2 = 683 CSS px) y reflow 320
      await pg.setViewportSize({ width: 683, height: 425 }); await pg.waitForTimeout(400); r.zoom200 = await pg.evaluate(inPage.overflow);
      await pg.setViewportSize({ width: 320, height: 640 }); await pg.waitForTimeout(500); r.reflow320 = await pg.evaluate(inPage.overflow);
      r.reflowAxe = (await axeRun(pg, ['wcag21aa'])).v.filter(v => /reflow|target|scrollable/.test(v.id)).map(v => v.id);
      res.push(r);
      const v = r.axe.v; const c = { critical: 0, serious: 0, moderate: 0, minor: 0 }; v.forEach(x => c[x.impact] += x.nodes);
      console.log(name.padEnd(22), 'axe', JSON.stringify(c), v.map(x => x.id).join(','), '| h-jumps', r.structure.headingJumps, 'noLabel', r.structure.noLabel, 'nameless', r.structure.nameless, '| 200%', r.zoom200.sw > r.zoom200.cw + 2 ? 'OVERFLOW' : 'ok', '320', r.reflow320.sw > r.reflow320.cw + 2 ? 'OVERFLOW ' + r.reflow320.sw : 'ok');
      if (name.includes('edicion')) { const sk2 = await pg.evaluate(() => M.cfg.sesskey).catch(() => ''); if (sk2) await pg.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sk2).catch(() => {}); }
    } catch (e) { console.log('ERR', name, e.message.slice(0, 120)); }
    await ctx.close();
  }
  // Snapshot de árbol de accesibilidad (dashboard alumno) y modo oscuro / movimiento reducido
  {
    const ctx = await b.newContext({ storageState: st.student, viewport: { width: 1366, height: 850 } }); const pg = await ctx.newPage();
    await pg.goto(BASE + '/my/', { waitUntil: 'networkidle' });
    const snap = await pg.locator('body').ariaSnapshot().catch(e => 'ERR ' + e.message); fs.writeFileSync(OUT + '/a11y-tree-dashboard.txt', snap);
    const bg = async () => pg.evaluate(() => getComputedStyle(document.body).backgroundColor + ' / ' + getComputedStyle(document.body).color);
    const base = await bg(); await pg.emulateMedia({ colorScheme: 'dark' }); await pg.waitForTimeout(300); const dark = await bg();
    await pg.emulateMedia({ colorScheme: 'light', reducedMotion: 'reduce' });
    const css = await pg.evaluate(async () => { const t = await (await fetch([...document.styleSheets].map(s => s.href).find(h => /styles\.php/.test(h)))).text(); return { dark: (t.match(/prefers-color-scheme/g) || []).length, reduce: (t.match(/prefers-reduced-motion/g) || []).length, size: t.length, forced: (t.match(/forced-colors/g) || []).length, focusvisible: (t.match(/:focus-visible/g) || []).length }; });
    const prefs = await pg.evaluate(() => [...document.querySelectorAll('a')].map(a => a.href).filter(h => /preferences|theme|accessib/i.test(h)).slice(0, 12));
    res.push({ page: '_misc', base, dark, css, prefs, treeLines: snap.split('\n').length }); console.log('misc', base, '| dark', dark, css); await ctx.close();
  }
  fs.writeFileSync(OUT + '/a11y-results.json', JSON.stringify(res, null, 1));
  await b.close();
})();
