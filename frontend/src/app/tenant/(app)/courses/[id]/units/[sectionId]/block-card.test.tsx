import type { ItemBlock, MaterialItemDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { deadline } from '../../calendar/fixtures';
import { item, progress } from '../fixtures';
import { BlockCard } from './block-card';

const push = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn(), prefetch: vi.fn() }),
  usePathname: () => '/courses/c1/units/s2',
  useSearchParams: () => new URLSearchParams(''),
}));

const card = (block: Exclude<ItemBlock, 'LIVE'>, items: MaterialItemDto[], over: Partial<Parameters<typeof BlockCard>[0]> = {}) =>
  render(<BlockCard block={block} items={items} courseId="c1" progress={undefined} deadlines={[]} preview={false} canEdit={false} timezone="America/Guayaquil" {...over} />);

describe('BlockCard', () => {
  beforeEach(() => push.mockClear());

  it('is a region named after its block, with one row per item that opens the classroom on it', async () => {
    card('RESOURCES', [item('b', 's2', 'RESOURCES', { title: 'Vídeo: la recta' }), item('d', 's2', 'RESOURCES', { title: 'Lectura' })]);
    const region = screen.getByRole('region', { name: 'Recursos de aprendizaje' });
    expect(within(region).getByRole('heading', { level: 2, name: 'Recursos de aprendizaje' })).toBeInTheDocument();
    expect(within(region).getAllByRole('listitem')).toHaveLength(2);
    // La meta del ítem (el host del enlace) va en la fila.
    expect(within(region).getAllByText('example.org')).toHaveLength(2);
    await userEvent.click(within(region).getByRole('button', { name: /Vídeo: la recta/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=b');
  });

  it('opens the classroom in preview for whoever edits', async () => {
    card('RESOURCES', [item('b', 's2', 'RESOURCES', { title: 'Vídeo: la recta' })], { preview: true });
    await userEvent.click(screen.getByRole('button', { name: /Vídeo: la recta/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=b&preview=1');
  });

  it('shows «Entrega: …» in the user zone from the calendar deadlines', () => {
    card('ASSESSMENT', [item('i9', 's2', 'ASSESSMENT', { kind: 'ASSIGNMENT', title: 'Prueba de unidad', link: null }), item('i8', 's2', 'ASSESSMENT', { kind: 'ASSIGNMENT', title: 'Otra', link: null })],
      { deadlines: [deadline()] });
    // 04:59Z del viernes 6 = 23:59 del jueves 5 en Guayaquil.
    const row = screen.getByRole('button', { name: /Prueba de unidad/ });
    expect(within(row).getByText(/^Entrega: 5 nov/)).toBeInTheDocument();
    expect(within(screen.getByRole('button', { name: /Otra/ })).queryByText(/^Entrega:/)).toBeNull();
  });

  it('tells the state of each item only with progress tracking', () => {
    const items = [item('a', 's2', 'ACTIVITIES', { title: 'Hecha' }), item('b', 's2', 'ACTIVITIES', { title: 'Pendiente' })];
    const tracked = { ...progress({}), items: [{ itemId: 'a', position: 0, completed: true }] };
    const { unmount } = card('ACTIVITIES', items, { progress: tracked });
    expect(within(screen.getByRole('button', { name: /Hecha/ })).getByText('Completado')).toBeInTheDocument();
    expect(within(screen.getByRole('button', { name: /^Pendiente/ })).getByText('Pendiente', { selector: '.sr-only' })).toBeInTheDocument();
    unmount();
    card('ACTIVITIES', items, { progress: progress({}, false) });
    expect(screen.queryByText('Completado')).toBeNull();
  });

  it('the empty assessment reads differently for the student and for whoever edits', () => {
    const { unmount } = card('ASSESSMENT', []);
    expect(screen.getByText('El docente aún no publicó la evaluación de esta unidad')).toBeInTheDocument();
    unmount();
    card('ASSESSMENT', [], { canEdit: true });
    expect(screen.getByText(/^Agrega aquí la evaluación/)).toBeInTheDocument();
  });

  it('the other empty blocks have their own copy', () => {
    card('PROJECT', []);
    expect(screen.getByText('Todavía no hay proyecto')).toBeInTheDocument();
  });

  it('has no axe violations', async () => {
    const { container } = card('RESOURCES', [item('b', 's2', 'RESOURCES', { title: 'Vídeo: la recta' })], { progress: progress({}) });
    await expectNoA11yViolations(container);
  });
});
