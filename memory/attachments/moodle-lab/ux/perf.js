// Rendimiento frontend con Chromium real. Uso: node perf.js <etiqueta> [--runs N]
// Perfiles: cold, warm, cold-4g-cpu4, warm-4g-cpu4, cold-slow4g-cpu4
const { chromium } = require('/opt/node-tools/node_modules/playwright');
const fs = require('fs');
const BASE = 'http://localhost:8080';
const OUT = process.env.OUT || __dirname;
const label = process.argv[2] || 'run';
const ri = process.argv.indexOf('--runs'); const runs = ri > 0 ? +process.argv[ri + 1] : 1;
const only = process.env.PROFILES ? process.env.PROFILES.split(',') : null;
const PROFILES = {
  'cold':             { warm: false },
  'warm':             { warm: true },
  'cold-4g-cpu4':     { warm: false, net: { latency: 85, down: 9e6 / 8, up: 9e6 / 8 }, cpu: 4 },
  'warm-4g-cpu4':     { warm: true,  net: { latency: 85, down: 9e6 / 8, up: 9e6 / 8 }, cpu: 4 },
  'cold-slow4g-cpu4': { warm: false, net: { latency: 150, down: 1.6e6 / 8, up: 750e3 / 8 }, cpu: 4 },
};
const login = async (b, u, p) => {
  const c = await b.newContext(); const pg = await c.newPage();
  for (let i = 0; i < 6; i++) {
    await pg.goto(BASE + '/login/index.php'); await pg.fill('#username', u); await pg.fill('#password', p);
    await Promise.all([pg.waitForNavigation(), pg.click('#loginbtn')]);
    if (!/login\/index/.test(pg.url())) break; console.error('login retry', u, i); await pg.waitForTimeout(1500);
  }
  const st = await c.storageState(); await c.close(); return st;
};
async function measure(b, state, url, prof, edit) {
  const ctx = await b.newContext({ storageState: state, viewport: { width: 1366, height: 850 }, extraHTTPHeaders: process.env.IDENTITY ? { 'Accept-Encoding': 'identity' } : {} });
  await ctx.addInitScript(() => {
    window.__m = { lcp: 0, fcp: 0, cls: 0 };
    new PerformanceObserver(l => { for (const e of l.getEntries()) window.__m.lcp = e.startTime; }).observe({ type: 'largest-contentful-paint', buffered: true });
    new PerformanceObserver(l => { for (const e of l.getEntries()) if (e.name === 'first-contentful-paint') window.__m.fcp = e.startTime; }).observe({ type: 'paint', buffered: true });
    new PerformanceObserver(l => { for (const e of l.getEntries()) if (!e.hadRecentInput) window.__m.cls += e.value; }).observe({ type: 'layout-shift', buffered: true });
  });
  const pg = await ctx.newPage();
  const cdp = await ctx.newCDPSession(pg);
  await cdp.send('Network.enable');
  const go = async (u) => {
    const R = new Map();
    const on = (ev, f) => cdp.on(ev, f);
    const h = {
      'Network.requestWillBeSent': e => R.set(e.requestId, { url: e.request.url, type: e.type, post: e.request.postData, enc: 0, dec: 0, status: 0, cache: false, ce: '' }),
      'Network.responseReceived': e => { const r = R.get(e.requestId); if (r) { r.status = e.response.status; r.cache = !!e.response.fromDiskCache || !!e.response.fromServiceWorker; r.ce = e.response.headers['content-encoding'] || e.response.headers['Content-Encoding'] || ''; r.mime = e.response.mimeType; r.cc = e.response.headers['cache-control'] || e.response.headers['Cache-Control'] || ''; } },
      'Network.dataReceived': e => { const r = R.get(e.requestId); if (r) r.dec += e.dataLength; },
      'Network.loadingFinished': e => { const r = R.get(e.requestId); if (r) r.enc = e.encodedDataLength; },
    };
    for (const k in h) cdp.on(k, h[k]);
    const t0 = Date.now();
    await pg.goto(u, { waitUntil: 'load', timeout: 120000 }).catch(e => console.error('goto', e.message.slice(0, 80)));
    await pg.waitForLoadState('networkidle', { timeout: 120000 }).catch(() => {});
    await pg.waitForTimeout(700);
    const idle = Date.now() - t0;
    for (const k in h) cdp.off(k, h[k]);
    const nav = await pg.evaluate(() => { const n = performance.getEntriesByType('navigation')[0]; return { ttfb: n.responseStart, dcl: n.domContentLoadedEventEnd, load: n.loadEventEnd, ...window.__m, dom: document.getElementsByTagName('*').length }; });
    return { R: [...R.values()], nav, idle };
  };
  if (prof.warm) await go(url);       // calienta la caché HTTP (no se mide)
  if (prof.net || prof.cpu) {
    if (prof.net) await cdp.send('Network.emulateNetworkConditions', { offline: false, latency: prof.net.latency, downloadThroughput: prof.net.down, uploadThroughput: prof.net.up });
    if (prof.cpu) await cdp.send('Emulation.setCPUThrottlingRate', { rate: prof.cpu });
  }
  const { R, nav, idle } = await go(url);
  await ctx.close();
  const cat = t => ({ Script: 'js', Stylesheet: 'css', Font: 'font', Image: 'img', Document: 'doc', XHR: 'xhr', Fetch: 'xhr' }[t] || 'other');
  const agg = {}; let ajax = [];
  for (const r of R) {
    const c = cat(r.type); const a = agg[c] || (agg[c] = { n: 0, enc: 0, dec: 0, cached: 0, uncompressed: 0 });
    a.n++; a.enc += r.enc; a.dec += r.dec; if (r.cache) a.cached++;
    if (!r.ce && !r.cache && r.dec > 1024 && /text|javascript|json|svg|xml/.test(r.mime || '')) a.uncompressed += r.dec;
    if (/lib\/ajax\/service\.php/.test(r.url) && r.post) { try { JSON.parse(r.post).forEach(x => ajax.push(x.methodname)); } catch {} }
  }
  const tot = { n: R.length, enc: R.reduce((s, r) => s + r.enc, 0), dec: R.reduce((s, r) => s + r.dec, 0), cached: R.filter(r => r.cache).length };
  return { nav, idle, tot, agg, ajax, ajaxReqs: R.filter(r => /service\.php/.test(r.url)).length,
    top: R.filter(r => r.dec > 0).sort((a, b) => b.dec - a.dec).slice(0, 6).map(r => ({ u: r.url.replace(BASE, '').slice(0, 90), enc: r.enc, dec: r.dec, ce: r.ce })) };
}
(async () => {
  const b = await chromium.launch({ args: ['--no-sandbox'] });
  const st = { admin: await login(b, 'admin', 'Admin123!'), teacher: await login(b, 'teacher1', 'Pass1234!x'), student: await login(b, 'student1', 'Pass1234!x') };
  // intento de quiz en curso para el alumno
  const sc = await b.newContext({ storageState: st.student }); const sp = await sc.newPage();
  await sp.goto(BASE + '/mod/quiz/view.php?id=6');
  await sp.getByRole('button', { name: /attempt quiz|re-attempt|continue/i }).first().click();
  await sp.waitForSelector('.que', { timeout: 30000 }).catch(() => {});
  const quizUrl = sp.url(); await sc.close();
  const PAGES = [
    ['login', null, '/login/index.php'],
    ['dashboard-alumno', 'student', '/my/'],
    ['curso-alumno', 'student', '/course/view.php?id=2'],
    ['quiz-intento', 'student', quizUrl.replace(BASE, '')],
    ['foro', 'student', '/mod/forum/view.php?id=5'],
    ['dashboard-docente', 'teacher', '/my/'],
    ['curso-docente', 'teacher', '/course/view.php?id=2'],
    ['curso-docente-edicion', 'teacher', '/course/view.php?id=2&__EDIT__'],
    ['calificador', 'teacher', '/grade/report/grader/index.php?id=2'],
    ['participantes', 'teacher', '/user/index.php?id=2'],
    ['admin-plugins', 'admin', '/admin/plugins.php'],
    ['admin-busqueda', 'admin', '/admin/search.php'],
    ['admin-usuarios', 'admin', '/admin/user.php'],
  ];
  // edit mode: activar vía sesskey en el contexto docente
  const tc = await b.newContext({ storageState: st.teacher }); const tp = await tc.newPage();
  await tp.goto(BASE + '/course/view.php?id=2');
  const sesskey = await tp.evaluate(() => M.cfg.sesskey);
  await tp.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sesskey);
  st.teacher = await tc.storageState(); // conserva editmode=on en sesión; se desactiva al final
  const res = [];
  for (const [name, role, path] of PAGES) {
    for (const pn of Object.keys(PROFILES)) {
      if (only && !only.includes(pn)) continue;
      const arr = [];
      for (let i = 0; i < (pn === 'cold' ? runs : 1); i++) {
        let state = role ? st[role] : undefined;
        let url = BASE + path.replace('&__EDIT__', name.includes('edicion') ? '' : '');
        if (name === 'curso-docente') { // desactivar edición para esta página
          const c = await b.newContext({ storageState: st.teacher }); const p = await c.newPage();
          await p.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sesskey); state = await c.storageState(); await c.close();
        }
        if (name === 'curso-docente-edicion') { const c = await b.newContext({ storageState: st.teacher }); const p = await c.newPage(); await p.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sesskey); state = await c.storageState(); await c.close(); }
        arr.push(await measure(b, state, url, PROFILES[pn]));
      }
      arr.sort((a, c) => a.nav.load - c.nav.load);
      const m = arr[Math.floor(arr.length / 2)];
      res.push({ page: name, profile: pn, ...m });
      console.log(name.padEnd(22), pn.padEnd(17), 'TTFB', m.nav.ttfb | 0, 'FCP', m.nav.fcp | 0, 'LCP', m.nav.lcp | 0, 'DCL', m.nav.dcl | 0, 'load', m.nav.load | 0, 'req', m.tot.n, 'enc', (m.tot.enc / 1024) | 0, 'KB dec', (m.tot.dec / 1024) | 0, 'KB ajax', m.ajaxReqs);
    }
  }
  // cerrar edición
  await tp.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sesskey); await tc.close();
  fs.writeFileSync(`${OUT}/perf-${label}.json`, JSON.stringify(res, null, 1));
  await b.close();
})();
