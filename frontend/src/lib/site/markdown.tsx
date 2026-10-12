import { Fragment, type ReactNode } from 'react';
import { MAX_URL_LENGTH, safeMarkdownHref } from './safe-url';
import { localized, type LocalizedText } from './types';

// Subconjunto mínimo de Markdown para la portada: párrafos, **negrita**, *cursiva*, listas con `-` y enlaces
// en línea `[texto](url)`. Todo lo demás (HTML, imágenes, referencias, autoenlaces, encabezados, citas...) sale como
// texto plano escapado por React. Sin hooks: sirve en componentes de servidor y de cliente.

const LINK_CLASS = 'rounded-sm font-medium text-fg-link underline underline-offset-4 hover:text-fg-link-hover focus-visible:focus-ring';

const isLinkSpace = (c: string): boolean => c === ' ' || c === '\t' || c === '\n' || c === '\r';

/** Destino al inicio del contenido de `(...)`: tras espacios, `<...>` o hasta el primer espacio (el título se ignora). */
function destinationOf(raw: string): string {
  let i = 0;
  while (i < raw.length && isLinkSpace(raw[i]!)) i++;
  if (raw[i] === '<') {
    const close = raw.indexOf('>', i + 1);
    return close >= 0 ? raw.slice(i + 1, close) : raw.slice(i + 1);
  }
  let e = i;
  while (e < raw.length && !isLinkSpace(raw[e]!)) e++;
  return raw.slice(i, e);
}

/** Posición del `]` que cierra el `[` en `open` (contando anidados y saltando escapes), o -1. */
function closingBracket(s: string, open: number): number {
  let depth = 1;
  for (let j = open + 1; j < s.length; j++) {
    const c = s[j]!;
    if (c === '\\') j++;
    else if (c === '[') depth++;
    else if (c === ']' && --depth === 0) return j;
  }
  return -1;
}

/** Posición del `)` que cierra el `(` en `open` con tope de longitud, o -1. */
function closingParen(s: string, open: number): number {
  const limit = Math.min(s.length, open + MAX_URL_LENGTH + 2);
  let depth = 1;
  for (let j = open + 1; j < limit; j++) {
    const c = s[j]!;
    if (c === '\\') j++;
    else if (c === '(') depth++;
    else if (c === ')' && --depth === 0) return j;
  }
  return -1;
}

function inline(s: string, allowLink: boolean): ReactNode[] {
  const out: ReactNode[] = [];
  let buf = '';
  const flush = () => {
    if (buf) out.push(buf);
    buf = '';
  };
  let i = 0;
  while (i < s.length) {
    const c = s[i]!;
    if (c === '[' && allowLink) {
      const close = closingBracket(s, i);
      if (close > i + 1 && s[close + 1] === '(') {
        const end = closingParen(s, close + 1);
        if (end > 0) {
          flush();
          const label = inline(s.slice(i + 1, close), false);
          const href = safeMarkdownHref(destinationOf(s.slice(close + 2, end)));
          if (href === null) out.push(<Fragment key={out.length}>{label}</Fragment>);
          else if (href.startsWith('/')) out.push(<a key={out.length} href={href} className={LINK_CLASS}>{label}</a>);
          else out.push(<a key={out.length} href={href} rel="noopener noreferrer" className={LINK_CLASS}>{label}</a>);
          i = end + 1;
          continue;
        }
      }
    } else if (c === '*') {
      if (s[i + 1] === '*') {
        const end = s.indexOf('**', i + 2);
        if (end > i + 2) {
          flush();
          out.push(<strong key={out.length}>{inline(s.slice(i + 2, end), allowLink)}</strong>);
          i = end + 2;
          continue;
        }
        buf += '**';
        i += 2;
        continue;
      }
      const end = s.indexOf('*', i + 1);
      if (end > i + 1 && s[end + 1] !== '*') {
        flush();
        out.push(<em key={out.length}>{inline(s.slice(i + 1, end), allowLink)}</em>);
        i = end + 1;
        continue;
      }
    }
    buf += c;
    i++;
  }
  flush();
  return out;
}

/** Renderizado en línea (negrita, cursiva y enlaces seguros) para otros renderizadores restringidos, como el del foro. */
export const renderInline = inline;

type Block = { kind: 'p'; text: string } | { kind: 'ul'; items: string[] };

function blocks(source: string): Block[] {
  const result: Block[] = [];
  let para: string[] = [];
  let list: string[] | null = null;
  const flushPara = () => {
    if (para.length) result.push({ kind: 'p', text: para.join('\n') });
    para = [];
  };
  const flushList = () => {
    if (list) result.push({ kind: 'ul', items: list });
    list = null;
  };
  for (const line of source.split(/\r\n|\r|\n/)) {
    if (line.trim() === '') {
      flushPara();
      flushList();
    } else if (line.startsWith('- ')) {
      flushPara();
      (list ??= []).push(line.slice(2));
    } else {
      flushList();
      para.push(line);
    }
  }
  flushPara();
  flushList();
  return result;
}

export type MarkdownProps = {
  /** Texto Markdown, o texto localizado (idioma -> Markdown). */
  source: string | LocalizedText | null | undefined;
  locale: string;
  /** Idioma de reserva si falta el pedido (solo con fuente localizada). */
  fallbackLocale?: string;
  className?: string;
};

export function Markdown({ source, locale, fallbackLocale = 'es', className }: MarkdownProps) {
  const text = typeof source === 'string' ? source : localized(source, locale, fallbackLocale);
  const parsed = blocks(text);
  if (parsed.length === 0) return null;
  return (
    <div className={className ? `space-y-4 ${className}` : 'space-y-4'}>
      {parsed.map((b, i) =>
        b.kind === 'p' ? (
          <p key={i}>{inline(b.text, true)}</p>
        ) : (
          <ul key={i} className="list-disc space-y-1 ps-6">
            {b.items.map((item, k) => <li key={k}>{inline(item, true)}</li>)}
          </ul>
        ),
      )}
    </div>
  );
}
