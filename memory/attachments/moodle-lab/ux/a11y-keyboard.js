// Navegación solo con teclado: skip link, dashboard, curso (menú ⋮, selector de actividades, mover) y quiz (responder y enviar).
const { chromium } = require('/opt/node-tools/node_modules/playwright');
const fs = require('fs');
const BASE = 'http://localhost:8080', OUT = process.env.OUT || __dirname;
const login = async (b, u, p) => {
  const c = await b.newContext({ viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
  for (let i = 0; i < 6; i++) { await pg.goto(BASE + '/login/index.php'); await pg.fill('#username', u); await pg.fill('#password', p); await Promise.all([pg.waitForNavigation(), pg.click('#loginbtn')]); if (!/login\/index/.test(pg.url())) break; await pg.waitForTimeout(1500); }
  const st = await c.storageState(); await c.close(); return st;
};
const desc = () => { const e = document.activeElement; if (!e) return null; return { tag: e.tagName.toLowerCase(), id: e.id || '', role: e.getAttribute('role') || '', txt: (e.getAttribute('aria-label') || e.textContent || e.value || '').trim().replace(/\s+/g, ' ').slice(0, 40), type: e.type || '', inModal: !!e.closest('.modal.show'), inMenu: !!e.closest('.dropdown-menu.show'), expanded: e.getAttribute('aria-expanded') }; };
const R = {}; const log = (k, v) => { R[k] = v; console.log(k, JSON.stringify(v)); };
async function tabUntil(pg, pred, max = 120) { for (let i = 1; i <= max; i++) { await pg.keyboard.press('Tab'); const d = await pg.evaluate(desc); if (d && await pg.evaluate(pred, d).catch(() => false)) return { tabs: i, d }; } return { tabs: -1 }; }
(async () => {
  const b = await chromium.launch({ args: ['--no-sandbox'] });
  const S = await login(b, 'student1', 'Pass1234!x'), T = await login(b, 'teacher1', 'Pass1234!x');
  // ---- A. skip link y primer Tab en varias páginas
  const pgs = ['/login/index.php', '/my/', '/course/view.php?id=2', '/mod/forum/view.php?id=5', '/mod/assign/view.php?id=1', '/mod/page/view.php?id=2'];
  const skip = [];
  for (const p of pgs) {
    const c = await b.newContext({ storageState: p.includes('login') ? undefined : S, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + p, { waitUntil: 'networkidle' }); await pg.waitForTimeout(500);
    await pg.keyboard.press('Tab'); const first = await pg.evaluate(desc);
    const vis = await pg.evaluate(() => { const e = document.activeElement; const r = e.getBoundingClientRect(); return r.width > 1 && r.height > 1 && r.top >= 0; });
    let after = null;
    if (/skip/i.test(first.txt)) { await pg.keyboard.press('Enter'); await pg.waitForTimeout(300); after = await pg.evaluate(() => { const e = document.activeElement; return { id: e.id, tag: e.tagName, inMain: !!e.closest('main,#maincontent'), hash: location.hash }; }); }
    skip.push({ p, first, visibleOnFocus: vis, afterEnter: after });
    await c.close();
  }
  log('skip_link', skip);
  // ---- B. dashboard: tab stops y menús
  {
    const c = await b.newContext({ storageState: S, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + '/my/', { waitUntil: 'networkidle' }); await pg.waitForTimeout(500);
    const mainTabs = await tabUntil(pg, () => !!document.activeElement.closest('main,#maincontent,[role=main]'), 80); log('dashboard_tabs_to_main', mainTabs);
    // recorrido completo: nº total de paradas de tabulación
    await pg.goto(BASE + '/my/', { waitUntil: 'networkidle' }); const seen = []; let loop = 0;
    for (let i = 0; i < 200; i++) { await pg.keyboard.press('Tab'); const d = await pg.evaluate(desc); if (!d) break; const k = d.tag + d.id + d.txt; if (seen.includes(k) && seen.indexOf(k) < 3 && i > 5) { loop = i; break; } seen.push(k); }
    log('dashboard_tab_stops_total', { stops: loop || seen.length, wrapped: !!loop, first8: seen.slice(0, 8) });
    // menú de usuario
    await pg.goto(BASE + '/my/', { waitUntil: 'networkidle' });
    await pg.focus('#user-menu-toggle'); await pg.keyboard.press('Enter'); await pg.waitForTimeout(300);
    const m1 = await pg.evaluate(desc); const open = await pg.evaluate(() => document.querySelector('#user-menu-toggle').getAttribute('aria-expanded'));
    await pg.keyboard.press('ArrowDown'); const m2 = await pg.evaluate(desc); await pg.keyboard.press('Escape'); await pg.waitForTimeout(200); const m3 = await pg.evaluate(desc);
    log('usermenu_keyboard', { expandedAfterEnter: open, focusAfterEnter: m1, afterArrowDown: m2, afterEscape: m3 });
    // drawer de mensajes
    await pg.keyboard.press('Escape');
    await pg.focus('[data-region=popover-region-messages] [data-toggle], button[aria-label*="messaging" i], button.drawer-toggler, [data-action=toggle-drawer][data-target=message]' ).catch(() => {});
    const msgBtn = await pg.evaluate(desc); await pg.keyboard.press('Enter'); await pg.waitForTimeout(800);
    const dr = await pg.evaluate(() => ({ open: !!document.querySelector('[data-region=right-hand-drawer].show, .drawer.show[data-region=right-hand-drawer]'), active: (document.activeElement.getAttribute('aria-label') || document.activeElement.textContent || '').trim().slice(0, 40), inDrawer: !!document.activeElement.closest('[data-region=right-hand-drawer]') }));
    await pg.keyboard.press('Escape'); await pg.waitForTimeout(300); const dr2 = await pg.evaluate(() => ({ open: !!document.querySelector('[data-region=right-hand-drawer].show'), inDrawer: !!document.activeElement.closest('[data-region=right-hand-drawer]') }));
    log('messaging_drawer_keyboard', { btn: msgBtn, afterEnter: dr, afterEscape: dr2 });
    await c.close();
  }
  // ---- C. curso docente en edición: menú ⋮, selector, mover
  {
    const c = await b.newContext({ storageState: T, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + '/course/view.php?id=2', { waitUntil: 'networkidle' }); const sk = await pg.evaluate(() => M.cfg.sesskey);
    await pg.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sk, { waitUntil: 'networkidle' }); await pg.waitForTimeout(800);
    const toTog = await tabUntil(pg, () => !!document.activeElement.closest('li.activity') && /dropdown/.test(document.activeElement.className + document.activeElement.getAttribute('data-bs-toggle')), 150); log('course_tabs_to_first_activity_menu', toTog);
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(400);
    const o = await pg.evaluate(desc); await pg.keyboard.press('ArrowDown'); const a1 = await pg.evaluate(desc); await pg.keyboard.press('ArrowDown'); const a2 = await pg.evaluate(desc);
    await pg.keyboard.press('Escape'); await pg.waitForTimeout(300); const a3 = await pg.evaluate(desc);
    log('activity_menu_keyboard', { afterEnter: o, arrow1: a1, arrow2: a2, afterEscape: a3 });
    // mover con teclado: abrir menú, ir a "Move", Enter
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(300);
    let found = null; for (let i = 0; i < 12; i++) { await pg.keyboard.press('ArrowDown'); const d = await pg.evaluate(() => ({ ...(() => { const e = document.activeElement; return { txt: (e.textContent || '').trim(), act: e.getAttribute('data-action') }; })() })); if (d.act === 'moveCm') { found = d; break; } }
    log('move_item_reachable_by_keyboard', found);
    if (found) { await pg.keyboard.press('Enter'); await pg.waitForTimeout(1200);
      const mv = await pg.evaluate(() => ({ inModalOrSidebar: !!document.activeElement.closest('.modal.show, [data-region=sidebar-end]'), txt: (document.activeElement.textContent || '').trim().slice(0, 40), role: document.activeElement.getAttribute('role') }));
      await pg.keyboard.press('ArrowDown'); await pg.keyboard.press('ArrowDown'); const mv2 = await pg.evaluate(desc); await pg.keyboard.press('Escape'); await pg.waitForTimeout(500); const mv3 = await pg.evaluate(() => ({ modalOpen: !!document.querySelector('.modal.show'), active: (document.activeElement.getAttribute('aria-label') || document.activeElement.textContent || '').trim().slice(0, 40), focusInMenu: !!document.activeElement.closest('li.activity') }));
      log('move_modal_keyboard', { open: mv, afterArrows: mv2, afterEscape: mv3 }); }
    // selector de actividades
    await pg.goto(BASE + '/course/view.php?id=2', { waitUntil: 'networkidle' });
    const toCh = await tabUntil(pg, () => document.activeElement.getAttribute('data-action') === 'open-chooser', 200); log('course_tabs_to_activity_chooser', toCh);
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(1200);
    const ch = await pg.evaluate(() => ({ modal: !!document.querySelector('.modal.show'), inModal: !!document.activeElement.closest('.modal.show'), txt: (document.activeElement.getAttribute('aria-label') || document.activeElement.textContent || '').trim().slice(0, 40), role: document.querySelector('.modal.show')?.getAttribute('role'), labelled: document.querySelector('.modal.show')?.getAttribute('aria-labelledby') }));
    // dentro del modal: ¿se queda el foco (trap) tras 25 Tabs?
    let escaped = 0; for (let i = 0; i < 25; i++) { await pg.keyboard.press('Tab'); if (!(await pg.evaluate(() => !!document.activeElement.closest('.modal.show')))) escaped++; }
    await pg.keyboard.press('Escape'); await pg.waitForTimeout(500); const back = await pg.evaluate(() => ({ modal: !!document.querySelector('.modal.show'), active: document.activeElement.getAttribute('data-action') || document.activeElement.tagName }));
    log('activity_chooser_keyboard', { opened: ch, tabsEscapedModalOf25: escaped, afterEscape: back });
    await pg.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sk); await c.close();
  }
  // ---- D. quiz: responder y enviar solo con teclado
  {
    const c = await b.newContext({ storageState: S, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + '/mod/quiz/view.php?id=6', { waitUntil: 'networkidle' });
    const st = await tabUntil(pg, () => /attempt|continue/i.test(document.activeElement.textContent || document.activeElement.value || ''), 80); log('quiz_tabs_to_start_button', st);
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(1200);
    // posible modal de confirmación
    if (await pg.locator('.modal.show').count()) { log('quiz_start_modal', await pg.evaluate(desc)); const t = await tabUntil(pg, () => /start attempt/i.test(document.activeElement.textContent || ''), 10); await pg.keyboard.press('Enter'); await pg.waitForTimeout(1500); }
    await pg.waitForSelector('.que', { timeout: 30000 }); log('quiz_url', pg.url());
    const toRadio = await tabUntil(pg, () => document.activeElement.type === 'radio' || document.activeElement.type === 'checkbox' || /^(input|select|textarea)$/.test(document.activeElement.tagName.toLowerCase()) && document.activeElement.closest('.que'), 120); log('quiz_tabs_to_first_answer_control', toRadio);
    const ans = [];
    for (let q = 0; q < 2; q++) {
      const d0 = await pg.evaluate(() => { const e = document.activeElement; return { type: e.type, q: e.closest('.que')?.id, tag: e.tagName }; });
      if (d0.type === 'radio') { await pg.keyboard.press('Space'); await pg.keyboard.press('ArrowDown'); } else if (d0.type === 'text') { await pg.keyboard.type('42'); } else if (d0.tag === 'SELECT') { await pg.keyboard.press('ArrowDown'); }
      const chk = await pg.evaluate(() => { const q = document.activeElement.closest('.que'); return q ? { id: q.id, checked: [...q.querySelectorAll('input:checked')].length, text: [...q.querySelectorAll('input[type=text]')].map(i => i.value).join(',') } : null; });
      ans.push({ first: d0, after: chk });
      const nxt = await tabUntil(pg, (d) => !!document.activeElement.closest('.que') && document.activeElement.closest('.que').id !== (window.__q || ''), 12).catch(() => null);
    }
    log('quiz_answers_keyboard', ans);
    const toFinish = await tabUntil(pg, () => /finish attempt/i.test(document.activeElement.textContent || ''), 150); log('quiz_tabs_to_finish_link', toFinish);
    await pg.keyboard.press('Enter'); await pg.waitForLoadState('networkidle'); await pg.waitForTimeout(500);
    const sum = await pg.evaluate(() => ({ url: location.pathname, answered: [...document.querySelectorAll('table.quizsummaryofattempt tbody tr')].map(r => r.innerText.replace(/\s+/g, ' ').slice(0, 40)) })); log('quiz_summary_page', sum);
    const toSubmit = await tabUntil(pg, () => /submit all and finish/i.test(document.activeElement.textContent || document.activeElement.value || ''), 80); log('quiz_tabs_to_submit', toSubmit);
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(1000);
    const md = await pg.evaluate(() => ({ modal: !!document.querySelector('.modal.show'), inModal: !!document.activeElement.closest('.modal.show'), txt: (document.activeElement.textContent || document.activeElement.value || '').trim().slice(0, 40) })); log('quiz_confirm_modal', md);
    const conf = await tabUntil(pg, () => !!document.activeElement.closest('.modal.show') && /submit all and finish/i.test(document.activeElement.textContent || document.activeElement.value || ''), 10); log('quiz_tabs_to_confirm', conf);
    await pg.keyboard.press('Enter'); await pg.waitForLoadState('networkidle').catch(() => {}); await pg.waitForTimeout(1500);
    log('quiz_final_url', await pg.evaluate(() => ({ path: location.pathname + location.search.slice(0, 40), state: document.querySelector('.que .state')?.textContent || null, h: document.querySelector('h1')?.textContent })));
    await c.close();
  }
  fs.writeFileSync(OUT + '/a11y-keyboard.json', JSON.stringify(R, null, 1));
  await b.close();
})();
