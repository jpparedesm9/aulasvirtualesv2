import ts from 'typescript';

/**
 * Cada ida y vuelta EN SERIE al backend cuesta 230–460 ms en producción. Las guardias (`requireSession`, `requireCapability`) piden los
 * datos de la página A LA VEZ que /me si los reciben como `load` (ADR 0029). Esa ronda se pierde, sin que nada falle, de dos formas:
 *
 *  1. Esperando antes de la guardia algo que espera a /me. En una institución lo hacen `getTranslations`, `getLocale` y compañía
 *     (`i18n/request.ts` lee la zona horaria del perfil): cuando la guardia lanza la carga, /me ya fue y volvió. En la consola de
 *     plataforma la configuración de i18n no pide /me y el orden da igual: por eso la regla no mira `app/platform`.
 *  2. Llamando a la guardia sin `load` y leyendo después con su `access`.
 *
 * Una lectura que de verdad depende de otra (necesita un dato de la primera) va dentro de `load`, encadenada allí.
 */
const sources = import.meta.glob<string>(['/src/app/**/*.tsx', '/src/components/**/*.tsx', '!/src/**/*.test.tsx'], { query: '?raw', import: 'default', eager: true });

const GUARD_LOAD_INDEX: Record<string, number> = { requireSession: 1, requireCapability: 2 };
const WAITS_FOR_ME = new Set(['getTranslations', 'getLocale', 'getFormatter', 'getMessages', 'getNow', 'getTimeZone', 'getMe']);

type Guard = { call: ts.CallExpression; hasLoad: boolean; takesAccess: boolean };

function calledName(node: ts.Node): string | null {
  return ts.isCallExpression(node) && ts.isIdentifier(node.expression) ? node.expression.text : null;
}

function enclosingFunction(node: ts.Node): ts.Node | undefined {
  let current = node.parent;
  while (current && !ts.isFunctionLike(current)) current = current.parent;
  return current;
}

/** ¿Lo que devuelve la guardia se guarda de forma que su `access` quede a mano? (`const { access } = …`, `({ access } = …)` o el objeto entero). */
function takesAccess(call: ts.CallExpression): boolean {
  let node: ts.Node = call;
  while (ts.isAwaitExpression(node.parent) || ts.isParenthesizedExpression(node.parent)) node = node.parent;
  const parent = node.parent;
  if (ts.isVariableDeclaration(parent)) {
    if (!ts.isObjectBindingPattern(parent.name)) return true;
    return parent.name.elements.some((e) => (e.propertyName ?? e.name).getText() === 'access');
  }
  if (ts.isBinaryExpression(parent) && parent.operatorToken.kind === ts.SyntaxKind.EqualsToken) {
    if (!ts.isObjectLiteralExpression(parent.left)) return true;
    return parent.left.properties.some((p) => p.name?.getText() === 'access');
  }
  return false;
}

function analyse(path: string, text: string): { guards: Guard[]; early: string[] } {
  const file = ts.createSourceFile(path, text, ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);
  const guards: Guard[] = [];
  const awaits: ts.AwaitExpression[] = [];
  const visit = (node: ts.Node) => {
    const name = calledName(node);
    if (name && Object.hasOwn(GUARD_LOAD_INDEX, name)) {
      const call = node as ts.CallExpression;
      guards.push({ call, hasLoad: call.arguments.length > GUARD_LOAD_INDEX[name]!, takesAccess: takesAccess(call) });
    }
    if (ts.isAwaitExpression(node) && WAITS_FOR_ME.has(calledName(node.expression) ?? '')) awaits.push(node);
    ts.forEachChild(node, visit);
  };
  visit(file);
  const line = (node: ts.Node) => file.getLineAndCharacterOfPosition(node.getStart()).line + 1;
  const early = guards.filter((g) => g.hasLoad).flatMap((g) => awaits
    .filter((a) => enclosingFunction(a) === enclosingFunction(g.call) && a.getStart() < g.call.getStart())
    .map((a) => `${path}:${line(a)} espera ${calledName(a.expression)}() antes de la guardia de la línea ${line(g.call)}`));
  return { guards, early };
}

const analysed = Object.entries(sources).map(([path, text]) => ({ path, text, ...analyse(path, text) }));

it('encuentra las guardias que analiza', () => {
  expect(analysed.filter((f) => f.guards.length > 0).length).toBeGreaterThan(50);
});

it('nada que espere a /me se espera antes de la guardia que lanza la carga de la página', () => {
  const found = analysed.filter((f) => !f.path.startsWith('/src/app/platform/')).flatMap((f) => f.early);
  expect(found).toEqual([]);
});

it('ninguna guardia sin `load` entrega su `access` para leer después', () => {
  const found = analysed.flatMap((f) => f.guards.filter((g) => !g.hasLoad && g.takesAccess).map((g) => {
    const line = f.text.slice(0, g.call.getStart()).split('\n').length;
    return `${f.path}:${line} ${calledName(g.call)}() sin load y con access`;
  }));
  expect(found).toEqual([]);
});
