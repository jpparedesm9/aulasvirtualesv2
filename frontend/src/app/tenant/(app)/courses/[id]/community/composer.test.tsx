import { useState } from 'react';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { Composer } from './composer';

function Host({ initial = '', maxLength }: { initial?: string; maxLength?: number }) {
  const [v, setV] = useState(initial);
  return <Composer id="body" label="Mensaje" value={v} onChange={setV} maxLength={maxLength} placeholder="Escribe un comentario…" />;
}
const box = () => screen.getByRole('textbox', { name: 'Mensaje' }) as HTMLTextAreaElement;
const select = (start: number, end: number) => { box().focus(); box().setSelectionRange(start, end); };

describe('Composer', () => {
  it('is a plain text box: no Markdown toolbar and no preview tabs', () => {
    render(<Host />);
    expect(box()).toHaveAttribute('placeholder', 'Escribe un comentario…');
    expect(screen.queryByRole('tab')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Negrita' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Enlace' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Vídeo de YouTube' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Emoji' })).toBeInTheDocument();
    // Sin `attach` no hay clip.
    expect(screen.queryByRole('button', { name: 'Adjuntar archivo' })).not.toBeInTheDocument();
  });

  it('inserts a link around the selection', async () => {
    render(<Host initial="ver docs hoy" />);
    select(4, 8);
    await userEvent.click(screen.getByRole('button', { name: 'Enlace' }));
    await userEvent.type(screen.getByRole('textbox', { name: 'Dirección del enlace' }), 'https://ejemplo.com{Enter}');
    expect(box().value).toBe('ver [docs](https://ejemplo.com) hoy');
    expect(screen.queryByRole('textbox', { name: 'Dirección del enlace' })).not.toBeInTheDocument();
  });

  it('uses the address as the label when nothing is selected, and rejects non-http addresses', async () => {
    render(<Host />);
    await userEvent.click(screen.getByRole('button', { name: 'Enlace' }));
    const url = screen.getByRole('textbox', { name: 'Dirección del enlace' });
    await userEvent.type(url, 'javascript:alert(1){Enter}');
    expect(screen.getByRole('alert')).toHaveTextContent('https://');
    expect(box().value).toBe('');
    await userEvent.clear(url);
    await userEvent.type(url, 'https://a.co');
    await userEvent.click(screen.getByRole('button', { name: 'Insertar' }));
    expect(box().value).toBe('[https://a.co](https://a.co)');
  });

  it('puts a YouTube address on its own line so it is embedded', async () => {
    render(<Host initial="mira esto" />);
    select(9, 9);
    await userEvent.click(screen.getByRole('button', { name: 'Vídeo de YouTube' }));
    const url = screen.getByRole('textbox', { name: 'Dirección del vídeo de YouTube' });
    await userEvent.type(url, 'https://example.com/x{Enter}');
    expect(screen.getByRole('alert')).toHaveTextContent('YouTube');
    await userEvent.clear(url);
    await userEvent.type(url, 'https://youtu.be/dQw4w9WgXcQ{Enter}');
    expect(box().value).toBe('mira esto\nhttps://youtu.be/dQw4w9WgXcQ\n');
  });

  it('inserts an emoji at the cursor', async () => {
    render(<Host initial="hola" />);
    select(4, 4);
    await userEvent.click(screen.getByRole('button', { name: 'Emoji' }));
    await userEvent.click(within(await screen.findByRole('list', { name: 'Emoji' })).getByRole('button', { name: '🎉' }));
    expect(box().value).toBe('hola🎉');
  });

  it('does not insert past maxLength', async () => {
    render(<Host initial="hola" maxLength={5} />);
    select(4, 4);
    await userEvent.click(screen.getByRole('button', { name: 'Emoji' }));
    await userEvent.click(within(await screen.findByRole('list', { name: 'Emoji' })).getByRole('button', { name: '🎉' }));
    expect(box().value).toBe('hola');
  });

  it('has no axe violations', async () => {
    const { container } = render(<Host initial="x" />);
    await expectNoA11yViolations(container);
  });
});
