import { useState } from 'react';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { Editor } from './editor';

function Host({ initial = '' }: { initial?: string }) {
  const [v, setV] = useState(initial);
  return <Editor id="body" label="Mensaje" value={v} onChange={setV} />;
}
const box = () => screen.getByRole('textbox', { name: 'Mensaje' }) as HTMLTextAreaElement;
const select = (start: number, end: number) => { box().focus(); box().setSelectionRange(start, end); };

describe('Editor', () => {
  it('editorToolbarInsertsMarkdownAroundSelection', async () => {
    render(<Host initial="hola mundo" />);
    select(5, 10);
    await userEvent.click(screen.getByRole('button', { name: 'Negrita' }));
    expect(box().value).toBe('hola **mundo**');
    select(0, 4);
    await userEvent.click(screen.getByRole('button', { name: 'Cursiva' }));
    expect(box().value).toBe('*hola* **mundo**');
  });

  it('prefixes lines for list and quote', async () => {
    render(<Host initial={'uno\ndos'} />);
    select(0, 7);
    await userEvent.click(screen.getByRole('button', { name: 'Lista' }));
    expect(box().value).toBe('- uno\n- dos');
    select(0, box().value.length);
    await userEvent.click(screen.getByRole('button', { name: 'Cita' }));
    expect(box().value).toBe('> - uno\n> - dos');
  });

  it('wraps the selection as a link and selects the address', async () => {
    render(<Host initial="ver docs" />);
    select(4, 8);
    await userEvent.click(screen.getByRole('button', { name: 'Enlace' }));
    expect(box().value).toBe('ver [docs](https://)');
    expect(box().value.slice(box().selectionStart, box().selectionEnd)).toBe('https://');
  });

  it('inserts empty markers when nothing is selected', async () => {
    render(<Host />);
    await userEvent.click(screen.getByRole('button', { name: 'Negrita' }));
    expect(box().value).toBe('****');
    expect(box().selectionStart).toBe(2);
  });

  it('previewTabRendersSafeMarkdown', async () => {
    render(<Host initial={'**fuerte** <script>alert(1)</script> [x](javascript:alert(1))'} />);
    await userEvent.click(screen.getByRole('tab', { name: 'Vista previa' }));
    expect(await screen.findByText('fuerte')).toContainHTML('strong');
    expect(document.querySelector('script')).toBeNull();
    expect(document.querySelector('a[href^="javascript"]')).toBeNull();
    expect(document.querySelector('p')!.textContent).toContain('<script>alert(1)</script>');
    await userEvent.click(screen.getByRole('tab', { name: 'Escribir' }));
    expect(box().value).toContain('**fuerte**');
  });

  it('has no axe violations', async () => {
    const { container } = render(<Host initial="x" />);
    await expectNoA11yViolations(container);
  });
});
