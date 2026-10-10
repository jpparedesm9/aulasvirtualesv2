import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import type { SiteBlock } from '@/lib/site/types';
import { Harness } from './test-harness';

const col = (n: number) => ({ icon: 'star', title: { es: `T${n}` }, text: { es: `X${n}` } });
const feats = (n: number): SiteBlock => ({ id: 'f', type: 'features', props: { columns: Array.from({ length: n }, (_, i) => col(i + 1)) } }) as SiteBlock;
const faq = (n: number): SiteBlock => ({ id: 'q', type: 'faq', props: { items: Array.from({ length: n }, (_, i) => ({ question: { es: `P${n === 0 ? 0 : i + 1}` }, answer: { es: `R${i + 1}` } })) } });
const foot = (n: number): SiteBlock => ({ id: 'ft', type: 'footer', props: { text: { es: 'Pie' }, links: Array.from({ length: n }, (_, i) => ({ label: { es: `L${i + 1}` }, href: '/' })) } });

describe('ListEditor focus and announcements', () => {
  it('after moving down, focus follows the moved item on the same-direction button and the position is announced', async () => {
    render(<Harness block={feats(3)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar columna 1' }));
    expect(screen.getByRole('button', { name: 'Bajar columna 2' })).toHaveFocus();
    expect(screen.getByText('Columna 1 movida a la posición 2 de 3.')).toBeInTheDocument();
  });

  it('uses the opposite button when the same-direction one is disabled', async () => {
    render(<Harness block={feats(3)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar columna 2' }));
    expect(screen.getByRole('button', { name: 'Subir columna 3' })).toHaveFocus();
    expect(screen.getByText('Columna 2 movida a la posición 3 de 3.')).toBeInTheDocument();
  });

  it('moving up announces and keeps focus on the moved item', async () => {
    render(<Harness block={feats(3)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Subir columna 3' }));
    expect(screen.getByRole('button', { name: 'Subir columna 2' })).toHaveFocus();
    expect(screen.getByText('Columna 3 movida a la posición 2 de 3.')).toBeInTheDocument();
  });

  it('does not reuse DOM nodes across a reorder (the moved item keeps its own input value)', async () => {
    render(<Harness block={feats(2)} />);
    const first = screen.getAllByRole('textbox', { name: /^Título/ })[0]!;
    await userEvent.click(screen.getByRole('button', { name: 'Bajar columna 1' }));
    expect(screen.getAllByRole('textbox', { name: /^Título/ })[1]).toBe(first);
  });

  it('after removing, focus goes to the next item first control', async () => {
    render(<Harness block={faq(3)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Quitar pregunta 2' }));
    const second = screen.getAllByRole('group', { name: 'pregunta 2' })[0]!;
    expect(within(second).getAllByRole('textbox')[0]).toHaveFocus();
    expect(within(second).getAllByRole('textbox')[0]).toHaveValue('P3');
  });

  it('after removing the last item, focus goes to the previous one', async () => {
    render(<Harness block={faq(2)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Quitar pregunta 2' }));
    expect(within(screen.getByRole('group', { name: 'pregunta 1' })).getAllByRole('textbox')[0]).toHaveFocus();
  });

  it('after removing the only item, focus goes to the Add button', async () => {
    render(<Harness block={foot(1)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Quitar enlace 1' }));
    expect(screen.getByRole('button', { name: 'Añadir enlace' })).toHaveFocus();
  });

  it('after adding, focus goes to the new item first input', async () => {
    render(<Harness block={faq(1)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Añadir pregunta' }));
    const added = screen.getByRole('group', { name: 'pregunta 2' });
    expect(within(added).getAllByRole('textbox')[0]).toHaveFocus();
  });

  const equalFeats = (): SiteBlock => ({ id: 'f', type: 'features', props: { columns: [col(1), col(1), col(3)] } }) as SiteBlock;

  it('moving an item past an identical one is not announced', async () => {
    render(<Harness block={equalFeats()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar columna 1' }));
    expect(screen.queryByText(/movida a la posición/)).not.toBeInTheDocument();
  });

  it('a no-effect move does not leave a stale focus request that steals focus on the next edit', async () => {
    render(<Harness block={equalFeats()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar columna 1' }));
    const title = screen.getAllByRole('textbox', { name: /^Título/ })[2]!;
    await userEvent.click(title);
    await userEvent.type(title, 'x');
    expect(title).toHaveFocus();
  });

  it('a real move still announces and moves focus (regression)', async () => {
    render(<Harness block={feats(3)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar columna 2' }));
    expect(screen.getByText('Columna 2 movida a la posición 3 de 3.')).toBeInTheDocument();
  });
});
