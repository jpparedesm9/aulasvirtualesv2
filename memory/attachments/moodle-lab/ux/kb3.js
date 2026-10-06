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
  // C. selector de actividades (docente, edición)
  {
    const c = await b.newContext({ storageState: T, viewport: { width: 1366, height: 850 } }); const pg = await c.newPage();
    await pg.goto(BASE + '/course/view.php?id=2', { waitUntil: 'networkidle' }); const sk = await pg.evaluate(() => M.cfg.sesskey);
    await pg.goto(BASE + '/course/view.php?id=2&edit=on&sesskey=' + sk, { waitUntil: 'networkidle' }); await pg.waitForTimeout(800);
    const stops = []; for (let i = 0; i < 90; i++) { const d = await tab(pg); stops.push(`${d.tag}:${d.act || d.id}:${d.txt}`.slice(0, 50)); if (await pg.evaluate(() => document.activeElement.getAttribute('data-action') === 'open-addingcontent')) { log('chooser_reached_after_tabs', i + 1); break; } }
    log('course_edit_tab_sequence_tail', stops.slice(-14));
    const chooserBtn = await pg.evaluate(() => { const e = document.activeElement; return e ? { tag: e.tagName, tabindex: e.getAttribute('tabindex'), cls: e.className.slice(0, 60), visible: e.getBoundingClientRect().width > 0 } : null; }); log('chooser_button_dom', chooserBtn);
    await pg.keyboard.press('Enter'); await pg.waitForTimeout(800);
    log('addingcontent_after_enter', await pg.evaluate(() => ({ menu: !!document.querySelector('.dropdown-menu.show'), items: [...document.querySelectorAll('.dropdown-menu.show [role=menuitem],.dropdown-menu.show .dropdown-item')].map(e => e.innerText.trim()).slice(0, 5), focus: (document.activeElement.innerText || document.activeElement.getAttribute('aria-label') || '').trim().slice(0, 40), expanded: document.querySelector('[data-action=open-addingcontent][aria-expanded=true]') !== null })));
    await pg.keyboard.press('ArrowDown'); await pg.keyboard.press('Enter'); await pg.waitForTimeout(1500);
    const o2 = await pg.evaluate(() => ({ modal: !!document.querySelector('.modal.show'), inModal: !!document.activeElement.closest('.modal.show'), txt: (document.activeElement.getAttribute('aria-label') || document.activeElement.innerText || '').trim().slice(0, 40), dialogRole: document.querySelector('.modal.show')?.getAttribute('role'), ariaModal: document.querySelector('.modal.show')?.getAttribute('aria-modal') }));
    let escaped = 0; for (let i = 0; i < 30; i++) { await pg.keyboard.press('Tab'); if (!(await pg.evaluate(() => !!document.activeElement.closest('.modal.show')))) escaped++; }
    await pg.keyboard.press('Escape'); await pg.waitForTimeout(600);
    const back = await pg.evaluate(() => ({ modal: !!document.querySelector('.modal.show'), act: document.activeElement.getAttribute('data-action') || document.activeElement.tagName }));
    log('chooser_modal', { opened: o2, tabsEscapedOf30: escaped, afterEscape: back });
    // tras Move: ¿vuelve el foco?
    await pg.goto(BASE + '/course/view.php?id=2&edit=off&sesskey=' + sk); await c.close();
  }
  fs.writeFileSync(OUT + '/a11y-keyboard3.json', JSON.stringify(R, null, 1));
  await b.close();
})();
