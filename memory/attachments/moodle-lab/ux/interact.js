// Tiempos de interacción reales del editor reactivo (docente, curso 2). Mide round trip de core_courseformat_update_course y tamaño del diff.
const { chromium } = require('/opt/node-tools/node_modules/playwright');
const fs = require('fs');
const BASE = 'http://localhost:8080', OUT = process.env.OUT || __dirname;
const SHOT = '/home/user/aulasvirtualesv2/memory/attachments/moodle-ui';
const THROTTLE = process.env.THROTTLE; // '4g'
const med = a => { const s = [...a].sort((x, y) => x - y); return s.length ? s[Math.floor(s.length / 2)] : null; };
(async () => {
  const b = await chromium.launch({ args: ['--no-sandbox'] });
  const ctx = await b.newContext({ viewport: { width: 1366, height: 850 } }); const pg = await ctx.newPage();
  for (let i = 0; i < 6; i++) { await pg.goto(BASE + '/login/index.php'); await pg.fill('#username', 'teacher1'); await pg.fill('#password', 'Pass1234!x'); await Promise.all([pg.waitForNavigation(), pg.click('#loginbtn')]); if (!/login\/index/.test(pg.url())) break; await pg.waitForTimeout(1500); }
  const cdp = await ctx.newCDPSession(pg);
  if (THROTTLE) { await cdp.send('Network.emulateNetworkConditions', { offline: false, latency: 85, downloadThroughput: 9e6 / 8, uploadThroughput: 9e6 / 8 }); await cdp.send('Emulation.setCPUThrottlingRate', { rate: 4 }); }
  const calls = [];
  pg.on('response', async r => {
    if (!/lib\/ajax\/service\.php/.test(r.url())) return;
    try { const post = JSON.parse(r.request().postData() || '[]'); const body = await r.body(); const t = r.request().timing();
      calls.push({ t: Date.now(), fn: post.map(x => x.methodname).join('+'), args: JSON.stringify(post[0] && post[0].args).slice(0, 140), reqBytes: (r.request().postData() || '').length, resBytes: body.length, wait: +(t.responseStart - t.requestStart).toFixed(0), dl: +(t.responseEnd - t.responseStart).toFixed(0), json: body.toString() }); } catch (e) {}
  });
  const R = {};
  const log = (k, v) => { R[k] = v; console.log(k, JSON.stringify(v)); };
  // --- 1. Edit mode on/off: clic en el interruptor
  await pg.goto(BASE + '/course/view.php?id=2', { waitUntil: 'networkidle' });
  const sesskey = await pg.evaluate(() => M.cfg.sesskey);
  await pg.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sesskey, { waitUntil: 'networkidle' });
  const sw = pg.locator('input[name=setmode], #editingswitch').first();
  const e = [];
  for (let i = 0; i < 4; i++) {
    const before = calls.length; const t0 = Date.now();
    await sw.click(); await pg.waitForSelector('body.editing', { timeout: 30000 }); await pg.waitForLoadState('networkidle'); const t1 = Date.now() - t0;
    const t2 = Date.now(); await pg.locator('input[name=setmode], #editingswitch').first().click(); await pg.waitForFunction(() => !document.body.classList.contains('editing'), null, { timeout: 30000 }); await pg.waitForLoadState('networkidle'); e.push({ on: t1, off: Date.now() - t2 });
  }
  log('editmode_toggle_ms', { on_median: med(e.map(x => x.on)), off_median: med(e.map(x => x.off)), runs: e });
  // activar edición para el resto
  await pg.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sesskey, { waitUntil: 'networkidle' });
  await pg.screenshot({ path: SHOT + '/104-docente-edicion-activada.jpg', type: 'jpeg', quality: 55 });
  // --- 2. selector de actividades
  const ch = [];
  for (let i = 0; i < 4; i++) {
    const before = calls.length; const t0 = Date.now();
    await pg.locator('[data-action=open-chooser]').first().click();
    await pg.waitForSelector('.modal.show [data-region="chooser-container"], .modal.show .modal-body, .modal.show', { timeout: 20000 });
    await pg.waitForSelector('.modal.show [data-region=chooser-options-container] .optionname, .modal.show .optionname, .modal.show [data-region=chooser-option-container]', { timeout: 20000 }).catch(() => {});
    ch.push({ ms: Date.now() - t0, ajax: calls.slice(before).map(c => c.fn) });
    if (i === 0) await pg.screenshot({ path: SHOT + '/105-docente-selector-actividades.jpg', type: 'jpeg', quality: 55 });
    await pg.keyboard.press('Escape'); await pg.waitForSelector('.modal.show', { state: 'detached', timeout: 10000 }).catch(() => {}); await pg.waitForTimeout(300);
  }
  log('activity_chooser', { median_ms: med(ch.map(x => x.ms)), runs: ch });
  // --- 3. acciones reactivas: ocultar/mostrar y mover
  const cms = await pg.evaluate(() => [...document.querySelectorAll('li.activity[data-id]')].map(e => ({ id: e.dataset.id, name: (e.querySelector('.activityname')?.textContent || '').trim().slice(0, 30) })));
  log('cms', cms);
  const menu = async (id) => { const li = pg.locator(`li.activity[data-id="${id}"]`); await li.locator('.action-menu .dropdown-toggle, [data-bs-toggle=dropdown]').first().click(); return li; };
  const state0 = await pg.evaluate(async () => { const m = await import(M.cfg.wwwroot + '/lib/amd/build/core/first.js').catch(() => null); return null; }).catch(() => null);
  const hide = [];
  for (let i = 0; i < 5; i++) {
    for (const act of ['cmHide', 'cmShow']) {
      const id = cms[0].id; const before = calls.length; const t0 = Date.now();
      const li = await menu(id); await li.locator(`[data-action=${act}]`).first().click();
      await pg.waitForFunction(([id, act]) => { const e = document.querySelector(`li.activity[data-id="${id}"]`); const h = e.classList.contains('dimmed') || !!e.querySelector('.badge-hidden, [data-for=cmHiddenBadge], .badge[data-for=hiddenfromstudents]') || e.querySelector('[data-action=cmShow]') !== null; return act === 'cmHide' ? h : e.querySelector('[data-action=cmHide]') !== null; }, [id, act], { timeout: 20000 }).catch(() => {});
      const dt = Date.now() - t0; await pg.waitForTimeout(150);
      const c = calls.slice(before).find(x => /update_course/.test(x.fn)); hide.push({ act, ms: dt, fn: c && c.fn, wait: c && c.wait, dl: c && c.dl, res: c && c.resBytes, req: c && c.reqBytes, args: c && c.args });
    }
  }
  log('hide_show', { median_ms: med(hide.map(x => x.ms)), median_server_wait: med(hide.map(x => x.wait).filter(x => x != null)), median_res_bytes: med(hide.map(x => x.res).filter(x => x != null)), runs: hide.slice(0, 4) });
  // diff del estado de un cm_hide
  const lastc = calls.filter(x => /update_course/.test(x.fn)).slice(-1)[0]; if (lastc) { const j = JSON.parse(lastc.json); const d = j[0].data ? JSON.parse(j[0].data) : null; log('diff_sample', { raw_bytes: lastc.resBytes, items: d && d.length, summary: d && d.map(x => `${x.name}:${x.action}:${Object.keys(x.fields || {}).length}f`) , sample: lastc.json.slice(0, 900) }); }
  // mover: menú "Move" -> destino
  const mv = [];
  const names = await pg.evaluate(() => [...document.querySelectorAll('li.activity[data-id]')].map(e => e.dataset.id));
  for (let i = 0; i < 4; i++) {
    const id = names[0]; const before = calls.length; const t0 = Date.now();
    const li = await menu(id); await li.locator('[data-action=moveCm]').first().click();
    await pg.waitForSelector('[data-region=sidebar-end]:visible, .modal.show, .course-move-modal, [data-for="sectionnav"], [data-region=move-modal]', { timeout: 15000 }).catch(() => {});
    const topen = Date.now() - t0;
    if (i === 0) await pg.screenshot({ path: SHOT + '/106-docente-mover-actividad.jpg', type: 'jpeg', quality: 55 });
    // el modal/sidebar lista destinos: elegir la última actividad (mover tras ella)
    const items = pg.locator('.modal.show [data-for="cmitem"], [data-region=sidebar-end] .movemodal li a, .modal.show .movemodal li a, [data-region=movemodal] a');
    const cnt = await items.count();
    const target = pg.locator('.modal.show .tree-item a, .modal.show [role=treeitem] a, .modal.show a[data-id], .modal.show li[data-id] a, [data-region=sidebar-end] a[data-id]').last();
    const t1 = Date.now();
    await target.click().catch(async () => { await pg.keyboard.press('ArrowDown'); await pg.keyboard.press('Enter'); });
    await pg.waitForFunction(() => !document.querySelector('.modal.show'), null, { timeout: 15000 }).catch(() => {}); await pg.waitForTimeout(200);
    const c = calls.slice(before).find(x => /update_course/.test(x.fn));
    mv.push({ open_ms: topen, total_ms: Date.now() - t0, click_to_done_ms: Date.now() - t1, items: cnt, fn: c && c.fn, wait: c && c.wait, dl: c && c.dl, res: c && c.resBytes, req: c && c.reqBytes, args: c && c.args });
    const order = await pg.evaluate(() => [...document.querySelectorAll('li.activity[data-id]')].map(e => e.dataset.id)); names.splice(0, names.length, ...order);
  }
  log('move_cm', mv);
  const lm = calls.filter(x => /update_course/.test(x.fn)).slice(-1)[0]; if (lm) log('move_diff_sample', { raw_bytes: lm.resBytes, args: lm.args, sample: lm.json.slice(0, 1200) });
  // tamaño del estado completo
  const gs = await pg.evaluate(async (sk) => { const t0 = performance.now(); const r = await fetch(M.cfg.wwwroot + '/lib/ajax/service.php?sesskey=' + sk + '&info=core_courseformat_get_state', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify([{ index: 0, methodname: 'core_courseformat_get_state', args: { courseid: 2 } }]) }); const t = await r.text(); return { ms: Math.round(performance.now() - t0), bytes: t.length, enc: r.headers.get('content-encoding') }; }, sesskey);
  log('get_state_full', gs);
  // fallbacks: llamadas AJAX vistas
  const all = {}; calls.forEach(c => all[c.fn] = (all[c.fn] || 0) + 1); log('ajax_calls_seen', all);
  // restaurar y salir de edición
  await pg.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sesskey);
  fs.writeFileSync(`${OUT}/interact${THROTTLE ? '-' + THROTTLE : ''}.json`, JSON.stringify(R, null, 1));
  await b.close();
})();
