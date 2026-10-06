// Generador de carga Moodle (protocolo HTTP, sin navegador). Uso: node load.js '<json stages>' [thinkMs]
// stages: [{"vus":25,"secs":90}, ...]
const BASE = 'http://localhost:8080';
const stages = JSON.parse(process.argv[2] || '[{"vus":5,"secs":20}]');
const THINK = +(process.argv[3] || 2000); // media de espera entre acciones
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const rnd = (a, b) => a + Math.random() * (b - a);

const samples = []; // {stage, name, ms, status, t}
let curStage = 0, running = true;

class VU {
  constructor(i) { this.i = i; this.jar = {}; this.sesskey = ''; this.userId = 0; }
  cookies() { return Object.entries(this.jar).map(([k, v]) => `${k}=${v}`).join('; '); }
  async req(name, method, path, body, follow = true) {
    const t0 = performance.now(); let status = 0, text = '', loc = '';
    try {
      let url = path.startsWith('http') ? path : BASE + path, m = method, b = body, hops = 0;
      for (;;) {
        const h = { Cookie: this.cookies() };
        if (b) h['Content-Type'] = typeof b === 'string' && b.startsWith('[') ? 'application/json' : 'application/x-www-form-urlencoded';
        const r = await fetch(url, { method: m, headers: h, body: b, redirect: 'manual' });
        for (const c of r.headers.getSetCookie()) { const [kv] = c.split(';'); const k = kv.indexOf('='); this.jar[kv.slice(0, k)] = kv.slice(k + 1); }
        status = r.status; text = await r.text();
        if (status >= 300 && status < 400 && follow && hops++ < 6) { loc = r.headers.get('location'); url = new URL(loc, url).href; m = 'GET'; b = undefined; continue; }
        loc = r.headers.get('location') || '';
        break;
      }
    } catch (e) { status = -1; text = String(e).slice(0, 80); }
    samples.push({ stage: curStage, name, ms: performance.now() - t0, status, t: Date.now() });
    const k = text.match(/"sesskey":"(\w+)"/); if (k) this.sesskey = k[1];
    const u = text.match(/"userId":(\d+)/); if (u) this.userId = +u[1];
    return { status, text, loc };
  }
  form(html, idHint) { // extrae inputs de un <form>
    const fm = html.match(new RegExp(`<form[^>]*${idHint}[^>]*>([\\s\\S]*?)</form>`, 'i'));
    if (!fm) return null; const out = []; const radios = {};
    const act = (fm[0].match(/action="([^"]+)"/) || [])[1];
    for (const m of fm[1].matchAll(/<input([^>]*)>/gi)) {
      const a = m[1]; const name = (a.match(/name="([^"]*)"/) || [])[1]; if (!name) continue;
      const type = (a.match(/type="([^"]*)"/) || [, 'text'])[1]; const val = ((a.match(/value="([^"]*)"/) || [, ''])[1]).replace(/&amp;/g, '&');
      if (type === 'hidden') out.push([name, val]);
      else if (type === 'radio') (radios[name] ||= []).push(val);
      else if (type === 'submit' && name === 'next') out.push([name, val]);
    }
    for (const [n, vals] of Object.entries(radios)) { const v = vals.filter((x) => x !== '-1'); out.push([n, v[Math.floor(Math.random() * v.length)] ?? '0']); }
    return { act, fields: out };
  }
  async login() {
    const g = await this.req('login_page', 'GET', '/login/index.php');
    const tok = (g.text.match(/name="logintoken" value="(\w+)"/) || [])[1];
    const body = new URLSearchParams({ anchor: '', logintoken: tok || '', username: `load${this.i}`, password: 'Pass1234!x' }).toString();
    const r = await this.req('login_post', 'POST', '/login/index.php', body);
    return r.status === 200 && this.userId > 1;
  }
  async think() { await sleep(rnd(0.5, 1.5) * THINK); }
  async dashboard() {
    await this.req('dashboard', 'GET', '/my/');
    const ajax = (idx, m, args) => ({ index: idx, methodname: m, args });
    await this.req('ajax_courses', 'POST', `/lib/ajax/service.php?sesskey=${this.sesskey}&info=core_course_get_enrolled_courses_by_timeline_classification`,
      JSON.stringify([ajax(0, 'core_course_get_enrolled_courses_by_timeline_classification', { offset: 0, limit: 12, classification: 'all', sort: 'fullname', customfieldname: '', customfieldvalue: '', requiredfields: ['id', 'fullname', 'shortname', 'visible'] })]));
    await this.req('ajax_unread', 'POST', `/lib/ajax/service.php?sesskey=${this.sesskey}&info=core_message_get_unread_conversation_counts`,
      JSON.stringify([ajax(0, 'core_message_get_unread_conversation_counts', { userid: this.userId })]));
  }
  async quiz() {
    await this.req('quiz_view', 'GET', '/mod/quiz/view.php?id=6');
    const s = await this.req('quiz_start', 'POST', '/mod/quiz/startattempt.php', new URLSearchParams({ cmid: '6', sesskey: this.sesskey }).toString());
    // s ya siguió redirect → página del intento
    let html = s.text, guard = 0;
    while (guard++ < 8) {
      if (/summary\.php|Summary of attempt/.test(html) && html.includes('finishattempt')) break;
      const f = this.form(html, 'id="responseform"');
      if (!f) return false;
      await this.think();
      const body = new URLSearchParams(f.fields).toString();
      const r = await this.req('quiz_page_submit', 'POST', f.act || '/mod/quiz/processattempt.php', body);
      html = r.text;
    }
    // resumen → enviar todo y terminar
    const f2 = this.form(html, 'action="[^"]*processattempt');
    if (!f2) return false;
    await this.think();
    const r2 = await this.req('quiz_finish', 'POST', f2.act, new URLSearchParams([...f2.fields, ['finishattempt', '1']]).toString());
    return /Finished|review/i.test(r2.text) || r2.status === 200;
  }
  async run() {
    if (!(await this.login())) { return; }
    while (running) {
      const r = Math.random();
      try {
        if (r < 0.30) { await this.dashboard(); }
        else if (r < 0.55) { await this.req('course_view', 'GET', '/course/view.php?id=2'); }
        else if (r < 0.70) { await this.req('grades_user', 'GET', '/grade/report/user/index.php?id=2'); }
        else if (r < 0.80) { await this.req('forum_view', 'GET', '/mod/forum/view.php?id=5'); }
        else if (r < 0.85) { await this.req('participants', 'GET', '/user/index.php?id=2'); }
        else { await this.quiz(); }
      } catch (e) { samples.push({ stage: curStage, name: 'vu_error', ms: 0, status: -2, t: Date.now() }); }
      await this.think();
    }
  }
}

const pct = (a, p) => a.length ? a[Math.min(a.length - 1, Math.floor(a.length * p))] : 0;
(async () => {
  const vus = [];
  const t0 = Date.now();
  for (let s = 0; s < stages.length; s++) {
    curStage = s; const { vus: n, secs } = stages[s];
    const ts = Date.now();
    while (vus.length < n) { const v = new VU(vus.length + 1); vus.push(v); v.run(); await sleep(rnd(20, 60)); } // rampa
    const wait = secs * 1000 - (Date.now() - ts); if (wait > 0) await sleep(wait);
    process.stderr.write(`stage ${s} (${n} VUs) listo t=${Math.round((Date.now() - t0) / 1000)}s\n`);
  }
  running = false; await sleep(3000);
  const res = { stages: [], endpoints: {} };
  for (let s = 0; s < stages.length; s++) {
    const ss = samples.filter((x) => x.stage === s && x.name !== 'login_page' && x.name !== 'login_post');
    const ok = ss.filter((x) => x.status >= 200 && x.status < 400); const lat = ok.map((x) => x.ms).sort((a, b) => a - b);
    const span = (Math.max(...ss.map((x) => x.t)) - Math.min(...ss.map((x) => x.t))) / 1000 || 1;
    res.stages.push({ stage: s, vus: stages[s].vus, reqs: ss.length, rps: +(ss.length / span).toFixed(1), errors: ss.length - ok.length, err_pct: +(100 * (ss.length - ok.length) / Math.max(1, ss.length)).toFixed(2), p50: +pct(lat, .5).toFixed(0), p95: +pct(lat, .95).toFixed(0), p99: +pct(lat, .99).toFixed(0), max: +(lat[lat.length - 1] || 0).toFixed(0) });
    const by = {}; for (const x of ss) (by[x.name] ||= []).push(x);
    res.endpoints[s] = Object.fromEntries(Object.entries(by).map(([k, v]) => { const l = v.filter((x) => x.status >= 200 && x.status < 400).map((x) => x.ms).sort((a, b) => a - b); return [k, { n: v.length, err: v.length - l.length, p50: +pct(l, .5).toFixed(0), p95: +pct(l, .95).toFixed(0) }]; }));
  }
  const lg = samples.filter((x) => x.name === 'login_post'); const ll = lg.map((x) => x.ms).sort((a, b) => a - b);
  res.login = { n: lg.length, fail: lg.filter((x) => x.status !== 200).length, p50: +pct(ll, .5).toFixed(0), p95: +pct(ll, .95).toFixed(0) };
  console.log(JSON.stringify(res));
})();
