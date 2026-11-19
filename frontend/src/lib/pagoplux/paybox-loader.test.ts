import { JQUERY_SRI, JQUERY_URL, loadPaybox, removePaybox } from './paybox-loader';

const SCRIPTS = { jquery: JQUERY_URL, paybox: 'https://sandbox-paybox.pagoplux.com/paybox/index_angular.js' };
const scriptFor = (src: string) => [...document.querySelectorAll('script')].filter((s) => s.src === src);
const fire = (src: string, type: 'load' | 'error') => { for (const s of scriptFor(src)) s.dispatchEvent(new Event(type)); };
const fakeData = () => ({ init: vi.fn(), reload: vi.fn() });

describe('loadPaybox', () => {
  afterEach(() => {
    removePaybox();
    delete window.Data;
  });

  it('pins the SRI of jQuery 3.4.1', () => {
    expect(JQUERY_URL).toBe('https://code.jquery.com/jquery-3.4.1.min.js');
    // openssl dgst -sha256 -binary del fichero servido por code.jquery.com (88145 bytes), en base64
    expect(JQUERY_SRI).toBe('sha256-CSXorXvZcTkaix6Yvo6HppcZGetbYMGWSFlBw8HfCJo=');
  });

  it('addsScriptsWithNonceOnce', async () => {
    const first = loadPaybox(SCRIPTS, 'n0nce');
    const second = loadPaybox(SCRIPTS, 'n0nce');
    // jQuery primero; el Paybox solo cuando jQuery cargó
    expect(scriptFor(SCRIPTS.jquery)).toHaveLength(1);
    expect(scriptFor(SCRIPTS.paybox)).toHaveLength(0);
    fire(SCRIPTS.jquery, 'load');
    await vi.waitFor(() => expect(scriptFor(SCRIPTS.paybox)).toHaveLength(1));
    window.Data = fakeData();
    fire(SCRIPTS.paybox, 'load');
    await expect(first).resolves.toBeUndefined();
    await expect(second).resolves.toBeUndefined();
    for (const s of [...scriptFor(SCRIPTS.jquery), ...scriptFor(SCRIPTS.paybox)]) {
      expect(s.nonce || s.getAttribute('nonce')).toBe('n0nce');
      expect(s.async).toBe(false);
    }
    // una tercera llamada ya cargada no inserta nada
    await expect(loadPaybox(SCRIPTS, 'n0nce')).resolves.toBeUndefined();
    expect(scriptFor(SCRIPTS.jquery)).toHaveLength(1);
    expect(scriptFor(SCRIPTS.paybox)).toHaveLength(1);
  });

  it('jqueryHasIntegrity', async () => {
    void loadPaybox(SCRIPTS, 'n').catch(() => undefined);
    const [jq] = scriptFor(SCRIPTS.jquery);
    expect(jq!.getAttribute('integrity')).toBe(JQUERY_SRI);
    expect(jq!.getAttribute('crossorigin')).toBe('anonymous');
    fire(SCRIPTS.jquery, 'load');
    await vi.waitFor(() => expect(scriptFor(SCRIPTS.paybox)).toHaveLength(1));
    // el script del Paybox cambia con cada despliegue de PagoPlux: no se puede fijar su hash
    expect(scriptFor(SCRIPTS.paybox)[0]!.hasAttribute('integrity')).toBe(false);
  });

  it('rejectsWhenScriptErrors and allows a retry', async () => {
    const p = loadPaybox(SCRIPTS, 'n');
    fire(SCRIPTS.jquery, 'error');
    await expect(p).rejects.toThrow();
    expect(scriptFor(SCRIPTS.jquery)).toHaveLength(0);
    expect(scriptFor(SCRIPTS.paybox)).toHaveLength(0);
    // reintento: vuelve a insertar
    const again = loadPaybox(SCRIPTS, 'n');
    expect(scriptFor(SCRIPTS.jquery)).toHaveLength(1);
    fire(SCRIPTS.jquery, 'load');
    await vi.waitFor(() => expect(scriptFor(SCRIPTS.paybox)).toHaveLength(1));
    fire(SCRIPTS.paybox, 'error');
    await expect(again).rejects.toThrow();
    expect(scriptFor(SCRIPTS.paybox)).toHaveLength(0);
  });

  it('rejects when the Paybox loads without exposing Data', async () => {
    const p = loadPaybox(SCRIPTS, 'n');
    fire(SCRIPTS.jquery, 'load');
    await vi.waitFor(() => expect(scriptFor(SCRIPTS.paybox)).toHaveLength(1));
    fire(SCRIPTS.paybox, 'load');
    await expect(p).rejects.toThrow();
  });

  it('refuses unexpected script URLs without inserting anything', async () => {
    for (const scripts of [
      { ...SCRIPTS, jquery: 'https://code.jquery.com/jquery-3.7.1.min.js' },
      { ...SCRIPTS, paybox: 'https://evil.example/paybox.js' },
      { ...SCRIPTS, paybox: 'http://sandbox-paybox.pagoplux.com/paybox/index_angular.js' },
      { ...SCRIPTS, paybox: 'javascript:alert(1)' },
      { ...SCRIPTS, paybox: 'https://paybox.pagoplux.com.evil.example/x.js' },
    ]) {
      await expect(loadPaybox(scripts, 'n')).rejects.toThrow();
    }
    expect(document.querySelectorAll('script')).toHaveLength(0);
  });

  it('accepts the production Paybox script', async () => {
    const prod = { ...SCRIPTS, paybox: 'https://paybox.pagoplux.com/paybox/index_angular.js' };
    const p = loadPaybox(prod, 'n');
    fire(prod.jquery, 'load');
    await vi.waitFor(() => expect(scriptFor(prod.paybox)).toHaveLength(1));
    window.Data = fakeData();
    fire(prod.paybox, 'load');
    await expect(p).resolves.toBeUndefined();
  });

  it('removePaybox removes the inserted scripts', async () => {
    void loadPaybox(SCRIPTS, 'n').catch(() => undefined);
    expect(scriptFor(SCRIPTS.jquery)).toHaveLength(1);
    removePaybox();
    expect(document.querySelectorAll('script')).toHaveLength(0);
  });
});
