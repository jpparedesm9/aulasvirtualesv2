// Segunda pasada (correcciones): skip link + Tab, drawer de mensajes, selector de actividades, quiz completo con teclado.
const { chromium } = require('/opt/node-tools/node_modules/playwright');
const fs = require('fs');
const BASE = 'http://localhost:8080', OUT = process.env.OUT || __dirname;
const login = async (b, u, p) => {
  const c = await b.newContext({ viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
  for (let i = 0; i < 6; i++) { await pg.goto(BASE + '/login/index.php'); await pg.fill('#username', u); await pg.fill('#password', p); await Promise.all([pg.waitForNavigation(), pg.click('#loginbtn')]); if (!/login\/index/.test(pg.url())) break; await pg.waitForTimeout(1500); }
  const st = await c.storageState(); await c.close(); return st;
};
const desc = () => { const e = document.activeElement; if (!e || e === document.body) return { tag: 'BODY' }; return { tag: e.tagName.toLowerCase(), id: e.id || '', role: e.getAttribute('role') || '', act: e.getAttribute('data-action') || '', txt: (e.getAttribute('aria-label') || e.innerText || e.value || '').trim().replace(/\s+/g, ' ').slice(0, 40), type: e.type || '', inModal: !!e.closest('.modal.show'), inMain: !!e.closest('main,#maincontent,[role=main]'), q: e.closest('.que')?.id || '' }; };
const R = {}; const log = (k, v) => { R[k] = v; console.log(k, JSON.stringify(v)); };
const tab = async (pg, n = 1) => { for (let i = 0; i < n; i++) await pg.keyboard.press('Tab'); return pg.evaluate(desc); };
(async () => {
  const b = await chromium.launch({ args: ['--no-sandbox'] });
  const S = await login(b, 'student1', 'Pass1234!x'), T = await login(b, 'teacher1', 'Pass1234!x');
  // A. skip link + Tab siguiente
  const out = [];
  for (const p of ['/my/', '/course/view.php?id=2', '/mod/forum/view.php?id=5']) {
    const c = await b.newContext({ storageState: S, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + p, { waitUntil: 'networkidle' }); await pg.keyboard.press('Tab'); await pg.keyboard.press('Enter'); await pg.waitForTimeout(200);
    const n = await tab(pg); out.push({ p, nextFocusAfterSkip: n }); await c.close();
  }
  log('skip_then_tab', out);
  // B. drawer de mensajes
  {
    const c = await b.newContext({ storageState: S, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + '/my/', { waitUntil: 'networkidle' }); await pg.waitForTimeout(500);
    await pg.focus('a[id^="message-drawer-toggle"]'); await pg.keyboard.press('Enter'); await pg.waitForTimeout(1500);
    const a = await pg.evaluate(() => ({ drawerShown: !!document.querySelector('[data-region=right-hand-drawer].show'), ariaHidden: document.querySelector('[data-region=right-hand-drawer]')?.getAttribute('aria-hidden'), focus: (document.activeElement.getAttribute('aria-label') || document.activeElement.innerText || document.activeElement.tagName).trim().slice(0, 50), inDrawer: !!document.activeElement.closest('[data-region=right-hand-drawer]') }));
    await pg.keyboard.press('Escape'); await pg.waitForTimeout(500);
    const e = await pg.evaluate(() => ({ drawerShown: !!document.querySelector('[data-region=right-hand-drawer].show'), focusInDrawer: !!document.activeElement.closest('[data-region=right-hand-drawer]'), active: (document.activeElement.id || document.activeElement.tagName) }));
    log('messaging_drawer', { afterEnter: a, afterEscape: e }); await c.close();
  }
  // C. selector de actividades (docente, edición)
  {
    const c = await b.newContext({ storageState: T, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + '/course/view.php?id=2', { waitUntil: 'networkidle' }); const sk = await pg.evaluate(() => M.cfg.sesskey);
    await pg.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sk, { waitUntil: 'networkidle' }); await pg.waitForTimeout(800);
    const stops = []; for (let i = 0; i < 90; i++) { const d = await tab(pg); stops.push(`${d.tag}:${d.act || d.id}:${d.txt}`.slice(0, 50)); if (await pg.evaluate(() => document.activeElement.classList.contains('add-content'))) { log('chooser_reached_after_tabs', i + 1); break; } }
    log('course_edit_tab_sequence_tail', stops.slice(-14));
    const chooserBtn = await pg.evaluate(() => { const e = document.activeElement; return e ? { tag: e.tagName, tabindex: e.getAttribute('tabindex'), cls: e.className.slice(0, 60), visible: e.getBoundingClientRect().width > 0 } : null; }); log('chooser_button_dom', chooserBtn);
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(1500);
    const o2 = await pg.evaluate(() => ({ modal: !!document.querySelector('.modal.show'), inModal: !!document.activeElement.closest('.modal.show'), txt: (document.activeElement.getAttribute('aria-label') || document.activeElement.innerText || '').trim().slice(0, 40), dialogRole: document.querySelector('.modal.show')?.getAttribute('role'), ariaModal: document.querySelector('.modal.show')?.getAttribute('aria-modal') }));
    let escaped = 0; for (let i = 0; i < 30; i++) { await pg.keyboard.press('Tab'); if (!(await pg.evaluate(() => !!document.activeElement.closest('.modal.show')))) escaped++; }
    await pg.keyboard.press('Escape'); await pg.waitForTimeout(600);
    const back = await pg.evaluate(() => ({ modal: !!document.querySelector('.modal.show'), act: document.activeElement.getAttribute('data-action') || document.activeElement.tagName }));
    log('chooser_modal', { opened: o2, tabsEscapedOf30: escaped, afterEscape: back });
    // tras Move: ¿vuelve el foco?
    await pg.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sk); await c.close();
  }
  // D. quiz completo con teclado
  {
    const c = await b.newContext({ storageState: S, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + '/mod/quiz/view.php?id=6', { waitUntil: 'networkidle' });
    let n = 0; for (; n < 40; n++) { const d = await tab(pg); if (d.tag === 'button' && /attempt|continue/i.test(d.txt)) break; } log('quiz_start_tabs', n + 1);
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(1500);
    if (await pg.locator('.modal.show').count()) { for (let i = 0; i < 6; i++) { const d = await tab(pg); if (d.inModal && /start attempt/i.test(d.txt)) break; } await pg.keyboard.press('Enter'); await pg.waitForTimeout(1500); }
    await pg.waitForSelector('.que', { timeout: 30000 });
    const nq = await pg.locator('.que').count(); const answered = new Set(); const seq = [];
    for (let i = 0; i < 90; i++) {
      const d = await tab(pg); seq.push(`${d.tag}/${d.type}/${d.txt}`.slice(0, 40));
      if (d.q && !answered.has(d.q) && ['radio', 'checkbox', 'text'].includes(d.type)) {
        if (d.type === 'text') await pg.keyboard.type('42'); else await pg.keyboard.press('Space');
        answered.add(d.q);
      } else if (d.q && !answered.has(d.q) && d.tag === 'select') { await pg.keyboard.press('ArrowDown'); answered.add(d.q); }
      if (d.tag === 'a' && /finish attempt/i.test(d.txt)) { log('quiz_finish_link_reached_after_tabs', i + 1); break; }
    }
    log('quiz_questions', { total: nq, answeredByKeyboard: answered.size });
    const checked = await pg.evaluate(() => [...document.querySelectorAll('.que')].map(q => ({ id: q.id, cls: q.className.match(/(multichoice|truefalse|shortanswer|numerical|match|essay|ddwtos|gapselect|calculated)\w*/)?.[0], checked: q.querySelectorAll('input:checked').length, text: [...q.querySelectorAll('input[type=text]')].map(i => i.value).join(','), sel: [...q.querySelectorAll('select')].map(s => s.selectedIndex).join(',') })));
    log('quiz_state_after_keyboard', checked);
    await pg.keyboard.press('Enter'); await pg.waitForLoadState('networkidle'); await pg.waitForTimeout(600);
    log('quiz_summary', await pg.evaluate(() => ({ path: location.pathname, rows: [...document.querySelectorAll('table.quizsummaryofattempt tbody tr')].map(r => r.innerText.replace(/\s+/g, ' ').slice(0, 40)) })));
    let k = 0; for (; k < 40; k++) { const d = await tab(pg); if (/submit all and finish/i.test(d.txt)) break; } log('quiz_submit_tabs', k + 1);
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(1000);
    log('quiz_confirm_modal', await pg.evaluate(desc));
    let j = 0; for (; j < 8; j++) { const d = await tab(pg); if (d.inModal && /submit all and finish/i.test(d.txt)) break; } log('quiz_confirm_tabs', j + 1);
    await pg.keyboard.press('Enter'); await pg.waitForLoadState('networkidle').catch(() => {}); await pg.waitForTimeout(2000);
    log('quiz_final', await pg.evaluate(() => ({ path: location.pathname, summaryTable: [...document.querySelectorAll('.generaltable tr')].slice(0, 6).map(r => r.innerText.replace(/\s+/g, ' ').slice(0, 50)) })));
    await c.close();
  }
  fs.writeFileSync(OUT + '/a11y-keyboard2.json', JSON.stringify(R, null, 1));
  await b.close();
})();
