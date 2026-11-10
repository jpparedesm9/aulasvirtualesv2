import { useState } from 'react';
import { SortableList, sortableMime, type SortableLabels } from '@/components/ui';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent } from '@/test/render';

const labels: SortableLabels = {
  handle: (t) => `Reordenar «${t}»`,
  moveUp: (t) => `Subir «${t}»`,
  moveDown: (t) => `Bajar «${t}»`,
  grabbed: (t, p, n) => `«${t}» tomado. Posición ${p} de ${n}.`,
  moved: (t, p, n) => `«${t}»: posición ${p} de ${n}.`,
  dropped: (t, p, n) => `«${t}» soltado en la posición ${p} de ${n}.`,
  cancelled: (t) => `Movimiento de «${t}» cancelado.`,
  instructions: 'Espacio para tomar, flechas para mover.',
};
type Row = { id: string; title: string };
const initial: Row[] = [{ id: 'a', title: 'Alfa' }, { id: 'b', title: 'Beta' }, { id: 'c', title: 'Gamma' }];

function List({ onMove, items = initial, disabled }: { onMove: (id: string, list: string, to: number) => void; items?: Row[]; disabled?: boolean }) {
  return (
    <SortableList listId="s1" group="items" items={items} getTitle={(i) => i.title} labels={labels} ariaLabel="Elementos" onMove={onMove} disabled={disabled}
      renderItem={(item, handle, moveButtons) => <div className="flex items-center gap-4">{handle}{moveButtons}<span>{item.title}</span></div>} />
  );
}

const titles = () => screen.getAllByRole('listitem').map((li) => li.textContent);
const transfer = (group: string, payload: object) => ({ types: [sortableMime(group)], getData: () => JSON.stringify(payload), dropEffect: 'none' });

describe('SortableList', () => {
  it('la lista tiene una sola columna acotada: una fila ancha no ensancha la página a 320 px (reflow)', () => {
    render(<List onMove={vi.fn()} />);
    expect(screen.getByRole('list', { name: 'Elementos' })).toHaveClass('grid-cols-1');
  });

  it('reorders with the keyboard, announcing each step, and moves once on drop', async () => {
    const onMove = vi.fn();
    const { container } = render(<List onMove={onMove} />);
    await expectNoA11yViolations(container);
    const handle = screen.getByRole('button', { name: 'Reordenar «Beta»' });
    handle.focus();
    await userEvent.keyboard(' ');
    expect(screen.getByText('«Beta» tomado. Posición 2 de 3.')).toBeInTheDocument();
    const grabbed = screen.getAllByRole('listitem').find((li) => li.getAttribute('data-state') === 'grabbed')!;
    expect(grabbed.className).toContain('scale-[1.01]');
    expect(grabbed.className).toContain('motion-reduce:scale-100');
    expect(screen.getByRole('button', { name: 'Reordenar «Beta»' }).className).toContain('active:scale-95');
    expect(grabbed.className).toMatch(/transition-\[[^\]]*\bscale\b[^\]]*\]/);
    expect(screen.getByRole('button', { name: 'Reordenar «Beta»' }).className).toMatch(/transition-\[[^\]]*\bscale\b[^\]]*\]/);
    await userEvent.keyboard('{ArrowUp}');
    expect(screen.getByText('«Beta»: posición 1 de 3.')).toBeInTheDocument();
    expect(titles()).toEqual(['Beta', 'Alfa', 'Gamma']);
    expect(screen.getByRole('button', { name: 'Reordenar «Beta»' })).toHaveFocus();
    expect(onMove).not.toHaveBeenCalled();
    await userEvent.keyboard(' ');
    expect(onMove).toHaveBeenCalledWith('b', 's1', 0);
    expect(onMove).toHaveBeenCalledTimes(1);
    expect(screen.getByText('«Beta» soltado en la posición 1 de 3.')).toBeInTheDocument();
  });

  it('Escape restores the original order without moving', async () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    screen.getByRole('button', { name: 'Reordenar «Alfa»' }).focus();
    await userEvent.keyboard(' {ArrowDown}{ArrowDown}{Escape}');
    expect(titles()).toEqual(['Alfa', 'Beta', 'Gamma']);
    expect(screen.getByText('Movimiento de «Alfa» cancelado.')).toBeInTheDocument();
    expect(onMove).not.toHaveBeenCalled();
  });

  it('does not call onMove when the item is dropped where it started', async () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    screen.getByRole('button', { name: 'Reordenar «Beta»' }).focus();
    await userEvent.keyboard(' {ArrowDown}{ArrowUp} ');
    expect(onMove).not.toHaveBeenCalled();
  });

  it('offers single-pointer Subir/Bajar buttons (WCAG 2.5.7) that move once and announce', async () => {
    const onMove = vi.fn();
    const { container } = render(<List onMove={onMove} />);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar «Alfa»' }));
    expect(onMove).toHaveBeenCalledWith('a', 's1', 1);
    expect(screen.getByText('«Alfa»: posición 2 de 3.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Subir «Gamma»' }));
    expect(onMove).toHaveBeenLastCalledWith('c', 's1', 1);
    // En los extremos no hay movimiento posible: el botón se anuncia como no disponible y no hace nada.
    onMove.mockClear();
    const first = screen.getByRole('button', { name: 'Subir «Alfa»' });
    expect(first).toHaveAttribute('aria-disabled', 'true');
    fireEvent.click(first);
    fireEvent.click(screen.getByRole('button', { name: 'Bajar «Gamma»' }));
    expect(onMove).not.toHaveBeenCalled();
    await expectNoA11yViolations(container);
  });

  it('el botón de mover deshabilitado sigue enfocable, conserva su title y un clic real no mueve', async () => {
    const onMove = vi.fn();
    const { container } = render(<List onMove={onMove} />);
    const first = screen.getByRole('button', { name: 'Subir «Alfa»' });
    await userEvent.click(first);
    expect(onMove).not.toHaveBeenCalled();
    expect(first).toHaveAttribute('title', 'Subir «Alfa»');
    expect(first).toHaveFocus();
    expect(first.className).not.toContain('aria-disabled:pointer-events-none');
    await expectNoA11yViolations(container);
  });

  it('keeps focus on the move button after the parent reorders the list', async () => {
    function Controlled() {
      const [items, setItems] = useState(initial);
      return (
        <SortableList listId="s1" group="items" items={items} getTitle={(i) => i.title} labels={labels} ariaLabel="Elementos"
          onMove={(id, _l, to) => setItems((xs) => { const next = xs.filter((x) => x.id !== id); next.splice(to, 0, xs.find((x) => x.id === id)!); return next; })}
          renderItem={(item, handle, moves) => <div>{handle}{moves}<span>{item.title}</span></div>} />
      );
    }
    render(<Controlled />);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar «Alfa»' }));
    expect(titles()).toEqual(['Beta', 'Alfa', 'Gamma']);
    expect(screen.getByRole('button', { name: 'Bajar «Alfa»' })).toHaveFocus();
    await userEvent.click(screen.getByRole('button', { name: 'Bajar «Alfa»' }));
    // Alfa llegó al final: el botón Bajar queda no disponible pero conserva el foco.
    expect(screen.getByRole('button', { name: 'Bajar «Alfa»' })).toHaveFocus();
  });

  it('un arrastre iniciado en una lista interior no arrastra la sección exterior', () => {
    const inner: Row[] = [{ id: 'i1', title: 'Ítem uno' }, { id: 'i2', title: 'Ítem dos' }];
    render(
      <SortableList listId="secs" group="sections" items={[{ id: 's1', title: 'Sección' }]} getTitle={(i) => i.title} labels={labels} ariaLabel="Secciones" onMove={vi.fn()}
        renderItem={(sec, handle) => (
          <div>{handle}<span>{sec.title}</span>
            <SortableList listId="s1" group="items" items={inner} getTitle={(i) => i.title} labels={labels} ariaLabel="Ítems" onMove={vi.fn()}
              renderItem={(it, h) => <div>{h}<span>{it.title}</span></div>} />
          </div>
        )} />,
    );
    const items = screen.getAllByRole('listitem');
    const outer = items[0]!;
    const innerLi = items[1]!;
    const setData = vi.fn();
    fireEvent.dragStart(innerLi, { dataTransfer: { setData, effectAllowed: 'none' } });
    expect(setData).toHaveBeenCalledTimes(1);
    expect(setData.mock.calls[0]![0]).toBe(sortableMime('items'));
    expect(setData.mock.calls.some((c) => c[0] === sortableMime('sections'))).toBe(false);
    expect(outer.className).not.toContain('opacity-50');
    expect(outer.getAttribute('data-state')).toBe('idle');
    expect(innerLi.className).toContain('opacity-50');
    // El fin del arrastre interior tampoco reinicia el estado de la sección exterior.
    fireEvent.dragEnd(innerLi);
    expect(innerLi.className).not.toContain('opacity-50');
  });

  it('accepts drops only from its own group, including from other lists', () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    const target = screen.getAllByRole('listitem')[0]!;
    fireEvent.dragOver(target, { dataTransfer: transfer('items', { id: 'x', from: 's2' }) });
    fireEvent.drop(target, { dataTransfer: transfer('items', { id: 'x', from: 's2' }) });
    expect(onMove).toHaveBeenCalledWith('x', 's1', 1); // jsdom: rect de alto 0 → «debajo» del primero
    onMove.mockClear();
    fireEvent.drop(target, { dataTransfer: transfer('sections', { id: 'z', from: 'secs' }) });
    expect(onMove).not.toHaveBeenCalled();
  });

  it('animates the drop indicator only with motion allowed', () => {
    const { container } = render(<List onMove={vi.fn()} />);
    fireEvent.dragOver(screen.getAllByRole('listitem')[0]!, { dataTransfer: transfer('items', { id: 'x', from: 's2' }) });
    const indicators = Array.from(container.querySelectorAll('li > span[aria-hidden]')).filter((el) => el.className.includes('bg-accent'));
    expect(indicators.length).toBeGreaterThan(0);
    for (const el of indicators) {
      expect(el.className).toContain('animate-in');
      expect(el.className).toContain('motion-reduce:animate-none');
    }
  });

  it('corrects the target index when dragging within the same list', () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    const [, beta] = screen.getAllByRole('listitem');
    fireEvent.drop(beta!, { dataTransfer: transfer('items', { id: 'a', from: 's1' }) });
    expect(onMove).toHaveBeenCalledWith('a', 's1', 1);
    onMove.mockClear();
    fireEvent.drop(screen.getAllByRole('listitem')[0]!, { dataTransfer: transfer('items', { id: 'a', from: 's1' }) }); // sobre sí mismo
    expect(onMove).not.toHaveBeenCalled();
  });

  it('ignores malformed drag payloads', () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    const target = screen.getAllByRole('listitem')[0]!;
    fireEvent.drop(target, { dataTransfer: { types: [sortableMime('items')], getData: () => 'no-json' } });
    expect(onMove).not.toHaveBeenCalled();
  });

  it('renders the empty state as a drop target', () => {
    const onMove = vi.fn();
    render(<SortableList listId="s9" group="items" items={[] as Row[]} getTitle={(i) => i.title} labels={labels} ariaLabel="Vacía" onMove={onMove}
      renderItem={(i) => <span>{i.title}</span>} empty={<p>Nada aún</p>} />);
    const empty = screen.getByText('Nada aún');
    expect(empty).toBeInTheDocument();
    fireEvent.drop(empty, { dataTransfer: transfer('items', { id: 'x', from: 's1' }) });
    expect(onMove).toHaveBeenCalledWith('x', 's9', 0);
  });

  it('a single item has a handle but no move buttons', async () => {
    const { container } = render(<List onMove={() => {}} items={[initial[0]!]} />);
    expect(screen.getByRole('button', { name: 'Reordenar «Alfa»' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Subir|Bajar/ })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('renders no handles or move buttons when disabled', () => {
    render(<List onMove={() => {}} disabled />);
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('only makes the row draggable while the handle is pressed', () => {
    render(<List onMove={() => {}} />);
    const li = screen.getAllByRole('listitem')[0]!;
    const handle = screen.getByRole('button', { name: 'Reordenar «Alfa»' });
    expect(li).toHaveAttribute('draggable', 'false');
    fireEvent.pointerDown(handle);
    expect(li).toHaveAttribute('draggable', 'true');
    fireEvent.pointerUp(handle);
    expect(li).toHaveAttribute('draggable', 'false');
  });

  it('never loses or duplicates items when the parent updates during a keyboard grab', async () => {
    const onMove = vi.fn();
    const { rerender } = render(<List onMove={onMove} />);
    screen.getByRole('button', { name: 'Reordenar «Beta»' }).focus();
    await userEvent.keyboard(' {ArrowDown}');
    expect(titles()).toEqual(['Alfa', 'Gamma', 'Beta']);
    // Llega un elemento nuevo mientras se mantiene tomado «Beta».
    rerender(<List onMove={onMove} items={[...initial, { id: 'd', title: 'Delta' }]} />);
    expect(titles().sort()).toEqual(['Alfa', 'Beta', 'Delta', 'Gamma']);
    // El elemento tomado desaparece: la lista se muestra tal cual la entrega el padre.
    rerender(<List onMove={onMove} items={[initial[0]!, initial[2]!]} />);
    expect(titles()).toEqual(['Alfa', 'Gamma']);
    screen.getByRole('button', { name: 'Reordenar «Gamma»' }).focus();
    await userEvent.keyboard(' ');
    await userEvent.keyboard(' ');
    expect(onMove).not.toHaveBeenCalled();
  });
  it('cancels a pending grab when focus leaves the handle (Tab or outside click) without trapping focus', async () => {
    const onMove = vi.fn();
    const { container } = render(<><List onMove={onMove} /><button type="button">Después</button></>);
    const handle = screen.getByRole('button', { name: 'Reordenar «Gamma»' });
    handle.focus();
    await userEvent.keyboard(' {ArrowUp}');
    expect(handle).toHaveAttribute('aria-pressed', 'true');
    await expectNoA11yViolations(container);
    await userEvent.tab();
    expect(screen.getByRole('button', { name: 'Reordenar «Gamma»' })).toHaveAttribute('aria-pressed', 'false');
    expect(titles()).toEqual(['Alfa', 'Beta', 'Gamma']);
    expect(screen.getByText('Movimiento de «Gamma» cancelado.')).toBeInTheDocument();
    expect(handle).not.toHaveFocus();
    expect(onMove).not.toHaveBeenCalled();
    // clic fuera
    screen.getByRole('button', { name: 'Reordenar «Alfa»' }).focus();
    await userEvent.keyboard('{Enter}{ArrowDown}');
    await userEvent.click(screen.getByRole('button', { name: 'Después' }));
    expect(titles()).toEqual(['Alfa', 'Beta', 'Gamma']);
    expect(onMove).not.toHaveBeenCalled();
  });

  it('supports Enter to grab and drop and stops at the first and last positions', async () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    screen.getByRole('button', { name: 'Reordenar «Alfa»' }).focus();
    await userEvent.keyboard('{Enter}{ArrowUp}');
    expect(screen.queryByText('«Alfa»: posición 0 de 3.')).toBeNull();
    expect(titles()).toEqual(['Alfa', 'Beta', 'Gamma']);
    await userEvent.keyboard('{ArrowDown}{ArrowDown}{ArrowDown}');
    expect(titles()).toEqual(['Beta', 'Gamma', 'Alfa']);
    await userEvent.keyboard('{Enter}');
    expect(onMove).toHaveBeenCalledTimes(1);
    expect(onMove).toHaveBeenCalledWith('a', 's1', 2);
  });

  it('does not restore focus late nor steal it when the parent applies the move asynchronously or rejects it', async () => {
    const onMove = vi.fn();
    const { rerender } = render(<><List onMove={onMove} /><button type="button">Otro</button></>);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar «Alfa»' }));
    screen.getByRole('button', { name: 'Otro' }).focus();
    rerender(<><List onMove={onMove} items={[initial[1]!, initial[0]!, initial[2]!]} /><button type="button">Otro</button></>);
    expect(screen.getByRole('button', { name: 'Otro' })).toHaveFocus();
  });

  it('ignores payloads with the wrong shape and unknown ids from its own list', () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    const target = screen.getAllByRole('listitem')[0]!;
    fireEvent.drop(target, { dataTransfer: { types: [sortableMime('items')], getData: () => JSON.stringify({ id: 5, from: 's1' }) } });
    fireEvent.drop(target, { dataTransfer: transfer('items', { id: 'zzz', from: 's1' }) });
    expect(onMove).not.toHaveBeenCalled();
  });

  it('accepts a drop on the gap between rows using the final position', () => {
    const onMove = vi.fn();
    render(<List onMove={onMove} />);
    fireEvent.drop(screen.getByRole('list', { name: 'Elementos' }), { dataTransfer: transfer('items', { id: 'x', from: 's2' }) });
    expect(onMove).toHaveBeenCalledWith('x', 's1', 3); // jsdom: rects de alto 0 → al final
  });

  it('announces button moves politely and keyboard moves assertively', async () => {
    render(<List onMove={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: 'Bajar «Alfa»' }));
    expect(screen.getByText('«Alfa»: posición 2 de 3.').closest('[aria-live]')).toHaveAttribute('aria-live', 'polite');
    screen.getByRole('button', { name: 'Reordenar «Beta»' }).focus();
    await userEvent.keyboard(' ');
    expect(screen.getByText('«Beta» tomado. Posición 2 de 3.').closest('[aria-live]')).toHaveAttribute('aria-live', 'assertive');
  });

  it('compares the drop against the current position when the parent shifts items before the grabbed one', async () => {
    const onMove = vi.fn();
    const { rerender } = render(<List onMove={onMove} />);
    screen.getByRole('button', { name: 'Reordenar «Gamma»' }).focus();
    await userEvent.keyboard(' ');
    rerender(<List onMove={onMove} items={[initial[1]!, initial[2]!]} />); // Gamma pasa de la posición 3 a la 2
    await userEvent.keyboard(' ');
    expect(onMove).not.toHaveBeenCalled();
  });
});
