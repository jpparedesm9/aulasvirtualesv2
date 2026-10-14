import { homeNav } from './nav';
import type { SiteContent } from './types';

const label = (k: string) => `L:${k}`;
const anchor = (b: { id: string }) => `s-${b.id}`;

describe('homeNav', () => {
  it('links one section per kind, in page order, skipping hidden blocks and blocks without a menu entry', () => {
    const content: SiteContent = { schemaVersion: 1, blocks: [
      { id: 'h', type: 'hero', props: { title: { es: 'T' }, subtitle: { es: 's' } } },
      { id: 'p', type: 'programs', props: { title: { es: 'Carreras' }, items: [{ title: { es: 'a' }, text: { es: 'b' } }] } },
      { id: 'f1', type: 'faq', props: { items: [{ question: { es: 'q' }, answer: { es: 'a' } }] } },
      { id: 'f2', type: 'faq', props: { items: [{ question: { es: 'q' }, answer: { es: 'a' } }] } },
      { id: 't', type: 'testimonials', hidden: true, props: { items: [{ quote: { es: 'q' }, name: { es: 'n' } }] } },
      { id: 'ft', type: 'footer', props: { text: { es: 'x' }, links: [] } },
    ] };
    expect(homeNav(content, 'es', 'es', label, anchor)).toEqual([
      { href: '#s-p', label: 'Carreras' }, { href: '#s-f1', label: 'L:faq' }, { href: '#s-ft', label: 'L:contact' },
    ]);
  });
  it('uses the fixed label when the programs title is long', () => {
    const content: SiteContent = { schemaVersion: 1, blocks: [{ id: 'p', type: 'programs', props: { title: { es: 'Un título demasiado largo para el menú' }, items: [{ title: { es: 'a' }, text: { es: 'b' } }] } }] };
    expect(homeNav(content, 'es', 'es', label, anchor)).toEqual([{ href: '#s-p', label: 'L:programs' }]);
  });
});
