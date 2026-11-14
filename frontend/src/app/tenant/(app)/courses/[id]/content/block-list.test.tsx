import { sortableMime } from '@/components/ui/sortable-list';
import type { EventView } from '@/lib/calendar/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { expectNoA11yViolations } from '@/test/a11y';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { event } from '../calendar/fixtures';
import { item, section } from '../units/fixtures';
import { BlockList } from './block-list';

// El diálogo real del evento se prueba en `event-dialog.test.tsx`: aquí basta ver con qué se abre.
vi.mock('../calendar/lazy', () => ({
  LazyEventDialog: (p: { courseId: string | null; initialSection?: string; defaultTimezone: string; onClose(): void }) => (
    <div role="dialog" aria-label="Nuevo evento">
      {`${p.courseId}|${p.initialSection}|${p.defaultTimezone}`}
      <button type="button" onClick={p.onClose}>Cerrar</button>
    </div>
  ),
}));

const BLOCK_NAMES = ['Recursos de aprendizaje', 'Actividades de aprendizaje autónomo', 'Evaluación de la unidad', 'Proyecto interdisciplinario', 'Clases síncronas'];

// Fixture de la spec §11.1: a(RESOURCES,0) x(ACTIVITIES,1) b(RESOURCES,2) c(RESOURCES,3).
const unit1 = section('s1', 'Unidad 1', 0, [
  item('a', 's1', 'RESOURCES', { title: 'a', position: 0 }), item('x', 's1', 'ACTIVITIES', { title: 'x', position: 1 }),
  item('b', 's1', 'RESOURCES', { title: 'b', position: 2 }), item('c', 's1', 'RESOURCES', { title: 'c', position: 3 }),
]);
const unit2 = section('s2', 'Unidad 2', 1, []);

function spies() {
  return {
    createLink: vi.fn(async () => ({})), createYouTube: vi.fn(async () => ({})), moveItem: vi.fn(async () => undefined),
    renameItem: vi.fn(), deleteItem: vi.fn(), setItemPublication: vi.fn(), setPublishWhenReady: vi.fn(),
  };
}

function ui(over: { events?: EventView[]; readOnly?: boolean; target?: typeof unit1 } = {}) {
  const actions = spies();
  const target = over.target ?? unit1;
  const view = render(
    <BlockList courseId="c1" section={target} sections={[unit1, unit2]} actions={actions as unknown as MaterialActions} onError={() => {}}
      readOnly={over.readOnly} timezone="America/Guayaquil" events={over.events ?? []} meetingsEnabled={false} />,
  );
  return { actions, ...view };
}

const group = (name: string) => screen.getByRole('group', { name });

describe('BlockList', () => {
  it('shows the five blocks in order, each with its heading', async () => {
    const { container } = ui();
    expect(screen.getAllByRole('heading', { level: 4 }).map((h) => h.textContent)).toEqual(BLOCK_NAMES);
    expect(within(group('Recursos de aprendizaje')).getAllByText(/^[abc]$/).map((e) => e.textContent)).toEqual(['a', 'b', 'c']);
    expect(within(group('Actividades de aprendizaje autónomo')).getByText('x')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('each «Agregar» creates inside its own block', async () => {
    const { actions } = ui();
    for (const [i, name] of BLOCK_NAMES.entries()) {
      await userEvent.click(screen.getByRole('button', { name: `Agregar a «${name}» de «Unidad 1»` }));
      await userEvent.click(await screen.findByRole('menuitem', { name: 'Enlace o vídeo de YouTube' }));
      const dialog = await screen.findByRole('dialog');
      await userEvent.type(within(dialog).getByRole('textbox', { name: /Dirección/ }), 'https://example.org/libro');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Agregar' }));
      await waitFor(() => expect(actions.createLink).toHaveBeenCalledTimes(i + 1));
      expect(actions.createLink).toHaveBeenLastCalledWith('s1', 'https://example.org/libro', undefined, ['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT', 'LIVE'][i]);
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    }
  });

  it('«Bajar» inside a block sends the translated unit position', async () => {
    const { actions } = ui();
    await userEvent.click(screen.getByRole('button', { name: 'Bajar «a»' }));
    // sin a: x b c → tras b = posición 2 de la unidad
    expect(actions.moveItem).toHaveBeenCalledWith('a', 's1', 2, 'RESOURCES');
  });

  it('dropping an item of another block moves it into this block', () => {
    const { actions } = ui();
    const list = screen.getByRole('list', { name: 'Recursos de aprendizaje de «Unidad 1»' });
    const mime = sortableMime('items');
    const payload = JSON.stringify({ id: 'x', from: 's1:ACTIVITIES' });
    fireEvent.drop(list, { dataTransfer: { types: [mime], getData: () => payload } });
    // al final de Recursos (sin x: a b c → tras c)
    expect(actions.moveItem).toHaveBeenCalledWith('x', 's1', 3, 'RESOURCES');
  });

  it('ignores a drop from an item that is not part of this course', () => {
    const { actions } = ui();
    const list = screen.getByRole('list', { name: 'Recursos de aprendizaje de «Unidad 1»' });
    fireEvent.drop(list, { dataTransfer: { types: [sortableMime('items')], getData: () => JSON.stringify({ id: 'foreign', from: 'zz:ACTIVITIES' }) } });
    expect(actions.moveItem).not.toHaveBeenCalled();
  });

  it('paints an empty block as a single muted line', () => {
    ui();
    expect(within(group('Proyecto interdisciplinario')).getByText('Todavía no hay proyecto').tagName).toBe('P');
    expect(within(group('Evaluación de la unidad')).getByText('Agrega aquí la evaluación: una tarea o un cuestionario.')).toBeInTheDocument();
    expect(within(group('Clases síncronas')).getByText('No hay clases programadas')).toBeInTheDocument();
  });

  it('offers «Nueva clase» only in the live block, with the unit preselected', async () => {
    ui();
    const buttons = screen.getAllByRole('button', { name: /^Nueva clase/ });
    expect(buttons).toHaveLength(1);
    expect(group('Clases síncronas').contains(buttons[0]!)).toBe(true);
    await userEvent.click(buttons[0]!);
    expect(screen.getByRole('dialog', { name: 'Nuevo evento' })).toHaveTextContent('c1|s1|America/Guayaquil');
  });

  it('lists the live classes of this unit only', () => {
    const own = { id: 's1', title: 'Unidad 1', position: 0 };
    ui({ events: [
      event({ id: 'e1', title: 'Clase en vivo', section: own }),
      event({ id: 'e2', title: 'Otra unidad', section: { id: 's2', title: 'Unidad 2', position: 1 } }),
      event({ id: 'e3', title: 'Sin unidad' }),
    ] });
    const live = group('Clases síncronas');
    expect(within(live).getByText('Clase en vivo')).toBeInTheDocument();
    expect(within(live).getByText(/10:00/)).toBeInTheDocument();
    expect(within(live).getByText('En línea')).toBeInTheDocument();
    expect(within(live).queryByText('Otra unidad')).toBeNull();
    expect(within(live).queryByText('Sin unidad')).toBeNull();
    expect(within(live).queryByText('No hay clases programadas')).toBeNull();
  });

  it('read-only: no «Agregar», no «Nueva clase» and empty blocks are left out', () => {
    ui({ readOnly: true });
    expect(screen.queryByRole('button', { name: /Agregar|Nueva clase|Subir|Bajar/ })).toBeNull();
    expect(screen.getAllByRole('heading', { level: 4 }).map((h) => h.textContent)).toEqual(BLOCK_NAMES.slice(0, 2));
  });
});
