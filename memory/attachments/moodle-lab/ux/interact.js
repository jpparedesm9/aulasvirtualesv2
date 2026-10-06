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
  await pg.waitForTimeout(1500); log('exception_dialog_after_edit_on', await pg.evaluate(() => document.querySelector('.moodle-dialogue-exception')?.innerText?.slice(0, 300) || null));
  await pg.screenshot({ path: SHOT + '/104-docente-edicion-activada.jpg', type: 'jpeg', quality: 55 });
  // --- 2. selector de actividades
  const ch = [];
  for (let i = 0; i < 4; i++) {
    const before = calls.length; const t0 = Date.now();
    const ex = await pg.evaluate(() => document.querySelector('.moodle-dialogue-exception')?.innerText?.slice(0, 400) || null); if (ex) { log('exception_dialog_iter' + i, ex); break; }
    await pg.locator('button[data-action=open-addingcontent]:visible').first().click(); await pg.locator('.dropdown-menu.show [data-action=open-chooser]:visible').first().click();
    await pg.waitForSelector('.modal.show [data-region="chooser-container"], .modal.show .modal-body, .modal.show', { timeout: 20000 });
    await pg.waitForSelector('.modal.show [data-region=chooser-options-container] .optionname, .modal.show .optionname, .modal.show [data-region=chooser-option-container]', { timeout: 20000 }).catch(() => {});
    ch.push({ ms: Date.now() - t0, ajax: calls.slice(before).map(c => c.fn) });
    if (i === 0) await pg.screenshot({ path: SHOT + '/105-docente-selector-actividades.jpg', type: 'jpeg', quality: 55 });
    await pg.waitForTimeout(800); await pg.keyboard.press('Escape'); await pg.waitForSelector('.modal.show', { state: 'detached', timeout: 10000 }).catch(() => {}); await pg.waitForTimeout(300);
  }
  log('activity_chooser', { median_ms: med(ch.map(x => x.ms)), runs: ch });
  // --- 3. acciones reactivas: ocultar/mostrar y mover
  const cms = await pg.evaluate(() => [...document.querySelectorAll('li.activity[data-id]')].map(e => ({ id: e.dataset.id, name: (e.querySelector('.activityname')?.textContent || '').trim().slice(0, 30) })));
  log('cms', cms);
  const menu = async (id) => { const li = pg.locator(`li.activity[data-id="${id}"]`); await li.locator('a.dropdown-toggle[id^=action-menu-toggle]').first().click(); return li; };
  const state0 = await pg.evaluate(async () => { const m = await import(M.cfg.wwwroot + '/lib/amd/build/core/first.js').catch(() => null); return null; }).catch(() => null);
  const hide = [];
  const isHidden = (id) => pg.evaluate((id) => { const e = document.querySelector(`li.activity[data-id="${id}"]`); return e.classList.contains('dimmed') || !!e.querySelector('[data-for=cmHiddenBadge], .badge.bg-secondary') || /Hidden from students/i.test(e.innerText); }, id);
  for (let i = 0; i < 8; i++) {
      const id = cms[0].id; const li = await menu(id); await pg.waitForTimeout(250);
      const act = (await li.locator('[data-action=cmHide]:visible').count()) ? 'cmHide' : 'cmShow';
      const before = calls.length; const t0 = Date.now();
      await li.locator(`[data-action=${act}]:visible`).first().click();
      await pg.waitForFunction(([id, act]) => { const e = document.querySelector(`li.activity[data-id="${id}"]`); return act === 'cmHide' ? !!e.querySelector('[data-action=cmShow]') : !!e.querySelector('[data-action=cmHide]'); }, [id, act], { timeout: 20000 }).catch(() => {});
      const dt = Date.now() - t0; await pg.waitForTimeout(300);
      const c = calls.slice(before).find(x => /update_course/.test(x.fn)); hide.push({ act, ms: dt, fn: c && c.fn, wait: c && c.wait, dl: c && c.dl, res: c && c.resBytes, req: c && c.reqBytes, args: c && c.args });
  }
  log('hide_show', { median_ms: med(hide.map(x => x.ms)), median_server_wait: med(hide.map(x => x.wait).filter(x => x != null)), median_res_bytes: med(hide.map(x => x.res).filter(x => x != null)), runs: hide.slice(0, 4) });
  { const li = await menu(cms[0].id); if (await li.locator('[data-action=cmShow]:visible').count()) await li.locator('[data-action=cmShow]:visible').first().click(); else await pg.keyboard.press('Escape'); await pg.waitForTimeout(500); }
  // indent (move right/left)
  const ind = [];
  for (let i = 0; i < 2; i++) try {
    const id = '5'; const li = await menu(id); await pg.waitForTimeout(250); const act = (await li.locator('[data-action=cmMoveRight]:visible').count()) ? 'cmMoveRight' : 'cmMoveLeft'; const before = calls.length; const t0 = Date.now();
    await li.locator(`[data-action=${act}]:visible`).first().click({ timeout: 5000 });
    await pg.waitForResponse(r => /service\.php/.test(r.url()), { timeout: 8000 }).catch(() => {}); const dt = Date.now() - t0; await pg.waitForTimeout(250);
    const c = calls.slice(before).find(x => /update_course/.test(x.fn)); ind.push({ act, ms: dt, wait: c && c.wait, res: c && c.resBytes, req: c && c.reqBytes });
  } catch (e) { await pg.keyboard.press('Escape'); ind.push({ err: e.message.slice(0, 60) }); break; }
  log('indent', { median_ms: med(ind.map(x => x.ms)), median_res_bytes: med(ind.map(x => x.res).filter(x => x != null)), runs: ind.slice(0, 3) });
  // diff del estado de un cm_hide
  const lastc = calls.filter(x => /update_course/.test(x.fn)).slice(-1)[0]; if (lastc) { const j = JSON.parse(lastc.json); const d = j[0].data ? JSON.parse(j[0].data) : null; log('diff_sample', { raw_bytes: lastc.resBytes, items: d && d.length, summary: d && d.map(x => `${x.name}:${x.action}:${Object.keys(x.fields || {}).length}f`) , sample: lastc.json.slice(0, 900) }); }
  // mover: menú "Move" -> modal con árbol -> destino
  const mv = [];
  const orderOf = () => pg.evaluate(() => [...document.querySelectorAll('li.activity[data-id]')].map(e => e.dataset.id));
  const order0 = await orderOf(); log('order_before_move', order0);
  for (let i = 0; i < 4; i++) try {
    const id = '3'; const before = calls.length; const t0 = Date.now();
    const li = await menu(id); await pg.waitForTimeout(200); await li.locator('[data-action=moveCm]:visible').first().click();
    await pg.waitForSelector('.modal.show a[data-id]', { timeout: 15000 }); const topen = Date.now() - t0;
    if (i === 0) await pg.screenshot({ path: SHOT + '/106-docente-mover-actividad.jpg', type: 'jpeg', quality: 55 });
    const t1 = Date.now();
    const sel = i % 2 === 0 ? '.modal.show a.text-truncate[data-id="5"]' : '.modal.show a.collapse-list-link[data-id="1"]';
    await pg.locator(sel).first().click();
    await pg.waitForFunction(() => !document.querySelector('.modal.show'), null, { timeout: 15000 }).catch(() => {});
    const tclose = Date.now() - t1; await pg.waitForTimeout(300);
    const c = calls.slice(before).find(x => /update_course/.test(x.fn));
    mv.push({ dir: i % 2 === 0 ? 'after Forum' : 'to start of section', open_modal_ms: topen, click_to_modal_closed_ms: tclose, fn: c && c.fn, wait: c && c.wait, dl: c && c.dl, res: c && c.resBytes, req: c && c.reqBytes, args: c && c.args, ajax_in_window: calls.slice(before).map(x => x.fn) });
  } catch (e) { log('move_err_' + i, { e: e.message.slice(0, 80), modal: await pg.evaluate(() => document.querySelector('.modal.show')?.innerText.replace(/\s+/g, ' ').slice(0, 200)), calls: calls.slice(-3).map(x => x.fn + ' ' + x.args) }); await pg.screenshot({ path: 'move-err.png' }); await pg.keyboard.press('Escape'); break; }
  log('order_after_move', await orderOf());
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
