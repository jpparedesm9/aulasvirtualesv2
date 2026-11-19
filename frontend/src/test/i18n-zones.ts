/**
 * Análisis estático de los espacios de nombres de traducción que cada zona de mensajes debe enviar al navegador (ADR-0128).
 * Solo para pruebas: recorre el grafo de imports desde las entradas de `src/app` (page, layout, error, not-found…) y anota los
 * `useTranslations('…')` de los archivos que se ejecutan en el navegador: los que declaran `'use client'` y todo lo que estos importan.
 * Un componente sin `'use client'` importado solo desde el servidor se traduce en el servidor y no cuenta.
 *
 * Se equivoca siempre hacia el lado seguro (enviar de más): un import dentro de un comentario o un barrel entero cuentan. Lo único que
 * no puede resolver, un `useTranslations` sin literal en código de cliente, sale como infracción.
 */
export interface ZoneDirs { [zone: string]: { dir: string } }
export interface ZoneAnalysis {
  /** Por zona, los espacios de nombres de primer nivel que usan sus componentes de cliente y que ninguna zona antecesora envía ya. */
  namespaces: Record<string, string[]>;
  violations: string[];
}

const ENTRY = /^app\/(?:.*\/)?(?:page|layout|template|default|error|not-found|global-error)\.tsx$/;
const USE_CLIENT = /^(?:\s|\/\*[\s\S]*?\*\/|\/\/[^\n]*\n)*['"]use client['"]/;
const STATIC_IMPORT = /\b(?:import|export)\s+(type\s+)?[\w*$\s,{}]*?\bfrom\s*['"]([^'"]+)['"]/g;
const SIDE_EFFECT_IMPORT = /\bimport\s*['"]([^'"]+)['"]/g;
const DYNAMIC_IMPORT = /\bimport\(\s*['"]([^'"]+)['"]\s*\)/g;
const USE_TRANSLATIONS = /\buseTranslations\(\s*([^)]*?)\s*\)/g;
const LITERAL = /^['"]([\w-]+)(?:\.[\w.-]+)?['"]$/;

interface FileInfo { client: boolean; imports: string[]; namespaces: string[]; unresolved: string[] }

function parse(code: string): FileInfo {
  const imports: string[] = [];
  for (const m of code.matchAll(STATIC_IMPORT)) if (!m[1]) imports.push(m[2]!);
  for (const m of code.matchAll(SIDE_EFFECT_IMPORT)) imports.push(m[1]!);
  for (const m of code.matchAll(DYNAMIC_IMPORT)) imports.push(m[1]!);
  const namespaces: string[] = [];
  const unresolved: string[] = [];
  for (const m of code.matchAll(USE_TRANSLATIONS)) {
    const literal = LITERAL.exec(m[1]!);
    if (literal) namespaces.push(literal[1]!); else unresolved.push(m[1]!);
  }
  return { client: USE_CLIENT.test(code), imports, namespaces, unresolved };
}

function normalize(path: string): string {
  const out: string[] = [];
  for (const part of path.split('/')) {
    if (part === '' || part === '.') continue;
    if (part === '..') out.pop(); else out.push(part);
  }
  return out.join('/');
}

export function analyzeZones(files: Record<string, string>, zones: ZoneDirs): ZoneAnalysis {
  const sources = new Map(Object.entries(files).filter(([p]) => /\.tsx?$/.test(p) && !/\.test\.tsx?$/.test(p)));
  const parsed = new Map<string, FileInfo>();
  const info = (file: string) => {
    let i = parsed.get(file);
    if (!i) { i = parse(sources.get(file)!); parsed.set(file, i); }
    return i;
  };
  const resolve = (from: string, spec: string): string | null => {
    let base: string;
    if (spec.startsWith('@/')) base = normalize(spec.slice(2));
    else if (spec.startsWith('.')) base = normalize(`${from.slice(0, from.lastIndexOf('/') + 1)}${spec}`);
    else return null;
    return [base, `${base}.ts`, `${base}.tsx`, `${base}/index.ts`, `${base}/index.tsx`].find((c) => sources.has(c)) ?? null;
  };

  const violations = new Set<string>();
  /** Espacios de nombres que usa en el navegador todo lo que cuelga de una entrada. */
  const reach = (entry: string): Set<string> => {
    const out = new Set<string>();
    const seen = new Map<string, boolean>();           // archivo → ya visitado como código de cliente
    const stack: [string, boolean][] = [[entry, false]];
    while (stack.length) {
      const [file, fromClient] = stack.pop()!;
      const i = info(file);
      const client = fromClient || i.client;
      const before = seen.get(file);
      if (before === true || (before === false && !client)) continue;
      seen.set(file, client);
      if (client) {
        for (const ns of i.namespaces) out.add(ns);
        for (const arg of i.unresolved) violations.add(`${file}: useTranslations(${arg}) sin espacio de nombres literal`);
      }
      for (const spec of i.imports) {
        const target = resolve(file, spec);
        if (target) stack.push([target, client]);
      }
    }
    return out;
  };

  const zoneOf = (file: string): string | null => {
    let best: string | null = null;
    for (const [zone, { dir }] of Object.entries(zones)) {
      if (file.startsWith(`${dir}/`) && (best === null || dir.length > zones[best]!.dir.length)) best = zone;
    }
    return best;
  };
  const ancestors = (zone: string) => Object.keys(zones).filter((z) => z !== zone && zones[zone]!.dir.startsWith(`${zones[z]!.dir}/`));

  const used: Record<string, Set<string>> = Object.fromEntries(Object.keys(zones).map((z) => [z, new Set<string>()]));
  for (const file of [...sources.keys()].sort()) {
    if (!ENTRY.test(file)) continue;
    const found = reach(file);
    if (file === 'app/global-error.tsx') {
      if (found.size) violations.add(`${file}: usa traducciones (${[...found].sort().join(', ')}) y se pinta sin proveedor`);
      continue;
    }
    const zone = zoneOf(file);
    if (zone) for (const ns of found) used[zone]!.add(ns);
  }

  const namespaces: Record<string, string[]> = {};
  for (const zone of Object.keys(zones)) {
    const inherited = new Set(ancestors(zone).flatMap((a) => [...used[a]!]));
    namespaces[zone] = [...used[zone]!].filter((ns) => !inherited.has(ns)).sort();
  }
  return { namespaces, violations: [...violations].sort() };
}
