import { render } from '@testing-library/react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { Markdown } from './markdown';

const html = (source: string) => renderToStaticMarkup(<Markdown source={source} locale="es" />);

describe('Markdown', () => {
  it('renderiza párrafos, negrita y cursiva', () => {
    const { container } = render(<Markdown source={'Hola **mundo** y *tú*\n\nOtro párrafo'} locale="es" />);
    expect(container.querySelectorAll('p')).toHaveLength(2);
    expect(container.querySelector('strong')?.textContent).toBe('mundo');
    expect(container.querySelector('em')?.textContent).toBe('tú');
  });

  it('renderiza listas con guion', () => {
    const { container } = render(<Markdown source={'Intro\n\n- uno **b**\n- dos\n- tres'} locale="es" />);
    const items = container.querySelectorAll('ul > li');
    expect(items).toHaveLength(3);
    expect(items[0]!.querySelector('strong')?.textContent).toBe('b');
  });

  it('escapa <script> y HTML crudo como texto', () => {
    const out = html('<script>alert(1)</script> y <b>x</b> <img src=x onerror=1>');
    expect(out).not.toContain('<script');
    expect(out).not.toContain('<b>');
    expect(out).not.toContain('<img');
    expect(out).toContain('&lt;script&gt;alert(1)&lt;/script&gt;');
  });

  it('enlace interno sin rel ni target', () => {
    const { container } = render(<Markdown source="[cursos](/courses)" locale="es" />);
    const a = container.querySelector('a')!;
    expect(a.getAttribute('href')).toBe('/courses');
    expect(a.getAttribute('target')).toBeNull();
  });

  it('enlace externo con rel noopener noreferrer y sin target', () => {
    const { container } = render(<Markdown source="[web](https://ejemplo.org/a?x=1)" locale="es" />);
    const a = container.querySelector('a')!;
    expect(a.getAttribute('href')).toBe('https://ejemplo.org/a?x=1');
    expect(a.getAttribute('rel')).toBe('noopener noreferrer');
    expect(a.getAttribute('target')).toBeNull();
  });

  it.each([
    '[x](javascript:alert(1))', '[x](JaVaScRiPt:alert(1))', '[x](data:text/html,x)', '[x](vbscript:x)', '[x](//evil.example)',
    '[x](http://ejemplo.org)', '[x](https://)', '[x](/&#47;evil.example)', '[x](/a\\b)', '[x]()', '[x](<javascript:x>)',
    `[x](/${'a'.repeat(2048)})`,
  ])('no emite href hostil para %s y deja el texto', (md) => {
    const { container } = render(<Markdown source={md} locale="es" />);
    expect(container.querySelector('a')).toBeNull();
    expect(container.innerHTML).not.toMatch(/href=/i);
    expect(container.textContent).toContain('x');
  });

  it('ignora el título del enlace', () => {
    const { container } = render(<Markdown source={'[x](/ok "titulo")'} locale="es" />);
    expect(container.querySelector('a')?.getAttribute('href')).toBe('/ok');
  });

  it('no autoenlaza URLs sueltas ni autoenlaces <url>', () => {
    const out = html('Visita https://ejemplo.org y www.ejemplo.org o <https://ejemplo.org>');
    expect(out).not.toContain('<a');
    expect(out).toContain('https://ejemplo.org');
  });

  it('no renderiza imágenes ni enlaces de referencia', () => {
    const img = html('![alt](https://ejemplo.org/i.png)');
    expect(img).not.toContain('<img');
    const ref = html('[x][r]\n\n[r]: javascript:x');
    expect(ref).not.toContain('<a');
    expect(ref).not.toContain('href');
  });

  it('otras marcas (encabezados, citas, listas numeradas) salen como texto plano', () => {
    const out = html('# Título\n\n> cita\n\n1. uno');
    expect(out).not.toMatch(/<h\d|<blockquote|<ol/);
    expect(out).toContain('# Título');
    expect(out).toContain('&gt; cita');
  });

  it('delimitadores sin cerrar quedan literales', () => {
    const out = html('a **b y *c y [d](e');
    expect(out).not.toContain('<strong');
    expect(out).not.toContain('<em');
    expect(out).toContain('a **b y *c y [d](e');
  });

  it('usa el texto del idioma pedido o el de reserva cuando la fuente es localizada', () => {
    const src = { es: 'hola', en: 'hi' };
    expect(renderToStaticMarkup(<Markdown source={src} locale="en" />)).toContain('hi');
    expect(renderToStaticMarkup(<Markdown source={{ es: 'hola' }} locale="en" />)).toContain('hola');
    expect(renderToStaticMarkup(<Markdown source={{ fr: 'x' }} locale="en" />)).toBe('');
  });

  it('entradas adversarias terminan rápido', () => {
    const t = Date.now();
    for (const s of ['[a]('.repeat(2000), '*'.repeat(5000), '**a'.repeat(2000), '['.repeat(5000), '- '.repeat(5000), '[a](' + '('.repeat(5000)]) html(s);
    expect(Date.now() - t).toBeLessThan(5000);
  });

  it('el módulo no usa dangerouslySetInnerHTML', () => {
    const sources = import.meta.glob('./markdown.tsx', { eager: true, query: '?raw', import: 'default' }) as Record<string, string>;
    const src = Object.values(sources)[0]!;
    expect(src.length).toBeGreaterThan(0);
    expect(src).not.toContain('dangerouslySetInnerHTML');
  });
});
