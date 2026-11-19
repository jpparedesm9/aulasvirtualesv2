import es from '../../messages/es.json';
import { analyzeZones } from '@/test/i18n-zones';
import { pickNamespaces, zoneMessages, ZONES, type ZoneKey } from './zones';

// El código fuente como texto (sin `node:fs`, restringido en `src`): ruta relativa a `src` → contenido. Las pruebas quedan fuera.
const raw = import.meta.glob<string>(['/src/**/*.{ts,tsx}', '!/src/**/*.test.{ts,tsx}'], { query: '?raw', import: 'default', eager: true });
const sources = Object.fromEntries(Object.entries(raw).map(([file, code]) => [file.replace(/^\/src\//, ''), code]));
const analysis = analyzeZones(sources, ZONES);
const zoneKeys = Object.keys(ZONES) as ZoneKey[];

describe('message zones', () => {
  /**
   * Si falla: un componente de cliente usa un espacio de nombres que su zona no envía (en el navegador saldría la clave en lugar del
   * texto), o la zona envía uno que ya nadie usa. Copia en `zones.ts` la lista que la prueba muestra como esperada.
   */
  it('every zone lists exactly the namespaces its client components use', () => {
    const declared = Object.fromEntries(zoneKeys.map((z) => [z, [...ZONES[z].namespaces].sort()]));
    expect(declared).toEqual(analysis.namespaces);
  });

  it('no client component asks for translations without a literal namespace', () => {
    expect(analysis.violations).toEqual([]);
  });

  it('every declared namespace exists in the catalogue', () => {
    const missing = zoneKeys.flatMap((z) => ZONES[z].namespaces.filter((ns) => !(ns in es)).map((ns) => `${z}: ${ns}`));
    expect(missing).toEqual([]);
  });

  it('the root layout sends the root zone and every other zone layout wraps all it returns in <ZoneMessages>', () => {
    expect(sources['app/layout.tsx']).toContain("zoneMessages(messages, 'root')");
    const wrong: string[] = [];
    for (const zone of zoneKeys) {
      if (zone === 'root') continue;
      const file = `${ZONES[zone].dir}/layout.tsx`;
      const returned = [...(sources[file] ?? '').matchAll(/\breturn\s*\(?\s*(<[^\n]{0,60})/g)].map((m) => m[1]!);
      if (returned.length === 0) wrong.push(`${file}: no existe o no devuelve JSX`);
      for (const jsx of returned) if (!jsx.startsWith(`<ZoneMessages zone="${zone}">`)) wrong.push(`${file}: devuelve «${jsx}» sin <ZoneMessages zone="${zone}">`);
    }
    for (const [file, code] of Object.entries(sources)) {
      if (/\.test\.tsx?$/.test(file)) continue;
      for (const m of code.matchAll(/<ZoneMessages zone="([^"]+)"/g)) {
        const zone = m[1] as ZoneKey;
        if (file !== `${ZONES[zone]?.dir}/layout.tsx`) wrong.push(`${file}: <ZoneMessages zone="${zone}"> fuera del layout de su zona`);
      }
    }
    expect(wrong).toEqual([]);
  });
});

describe('pickNamespaces', () => {
  const messages = { common: { close: 'Cerrar' }, auth: { title: 'Entrar' }, admin: { users: { title: 'Usuarios' } } };

  it('keeps only the listed namespaces, whole', () => {
    expect(pickNamespaces(messages, ['admin', 'common'])).toEqual({ common: { close: 'Cerrar' }, admin: { users: { title: 'Usuarios' } } });
  });

  it('skips a namespace the catalogue does not have', () => {
    expect(pickNamespaces(messages, ['auth', 'nope'])).toEqual({ auth: { title: 'Entrar' } });
  });
});

describe('zoneMessages', () => {
  it('sends the namespaces declared for the zone and nothing else', () => {
    for (const zone of zoneKeys) expect(Object.keys(zoneMessages(es, zone)).sort()).toEqual([...ZONES[zone].namespaces].sort());
  });

  it('never sends the whole catalogue from the root', () => {
    expect(Object.keys(zoneMessages(es, 'root')).length).toBeLessThan(Object.keys(es).length / 4);
  });
});
