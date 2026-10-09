import { useState } from 'react';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import type { SiteBlock } from '@/lib/site/types';
import type { EditorState } from '../editor-state';
import { CoursePicker } from './course-picker';
import { COURSES, course, mockCourses, requests, uuid } from './test-courses';
import { Harness } from './test-harness';

function Controlled({ initial = [], keepOne = true, onValue }: { initial?: string[]; keepOne?: boolean; onValue?: (v: string[]) => void }) {
  const [value, setValue] = useState(initial);
  return <CoursePicker value={value} keepOne={keepOne} onChange={(v) => { setValue(v); onValue?.(v); }} />;
}
const box = (name: RegExp | string) => screen.findByRole('checkbox', { name });

beforeEach(() => vi.restoreAllMocks());

describe('CoursePicker', () => {
  it('shows a loading state, then the courses as a labelled checklist with name and short name', async () => {
    mockCourses(COURSES);
    render(<Controlled />);
    expect(screen.getByText('Cargando cursos…')).toBeInTheDocument();
    expect(await box(/Álgebra.*ALG/)).not.toBeChecked();
    expect(screen.getByRole('group', { name: 'Cursos destacados' })).toBeInTheDocument();
    expect(requests[0]).toContain('includeHidden=true');
  });

  it('marks hidden courses, lets them be selected and notes that visitors will not see them', async () => {
    mockCourses(COURSES);
    render(<Controlled />);
    const hidden = await box(/Biología/);
    expect(within(hidden.closest('li')!).getByText('Oculto')).toBeInTheDocument();
    expect(hidden).toHaveAccessibleDescription(/no se mostrará a los visitantes/);
    await userEvent.click(hidden);
    expect(hidden).toBeChecked();
  });

  it('searches by name', async () => {
    mockCourses(COURSES);
    render(<Controlled />);
    await box(/Álgebra/);
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar cursos' }), 'cálc');
    await waitFor(() => expect(requests.some((r) => r.includes('query=c%C3%A1lc'))).toBe(true));
    await waitFor(() => expect(screen.queryByRole('checkbox', { name: /Álgebra/ })).toBeNull());
    expect(await box(/Cálculo/)).toBeInTheDocument();
    await userEvent.clear(screen.getByRole('searchbox', { name: 'Buscar cursos' }));
    await userEvent.type(screen.getByRole('searchbox', { name: 'Buscar cursos' }), 'zzz');
    expect(await screen.findByText('Ningún curso coincide con la búsqueda.')).toBeInTheDocument();
  });

  it('keeps the selection order as the display order and reorders it with Subir/Bajar', async () => {
    mockCourses(COURSES);
    const seen: string[][] = [];
    render(<Controlled onValue={(v) => seen.push(v)} />);
    await userEvent.click(await box(/Cálculo/));
    await userEvent.click(await box(/Álgebra/));
    expect(seen.at(-1)).toEqual([uuid(3), uuid(1)]);
    const order = () => within(screen.getByRole('list', { name: 'Orden en la portada' })).getAllByRole('listitem').map((li) => li.textContent);
    expect(order()[0]).toContain('Cálculo');
    await userEvent.click(screen.getByRole('button', { name: 'Bajar Cálculo' }));
    expect(seen.at(-1)).toEqual([uuid(1), uuid(3)]);
    expect(order()[0]).toContain('Álgebra');
    expect(screen.getByRole('button', { name: 'Subir Álgebra' })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: 'Quitar Álgebra' }));
    expect(seen.at(-1)).toEqual([uuid(3)]);
  });

  it('stops at 12: disables the other courses and announces the maximum', async () => {
    const many = Array.from({ length: 14 }, (_, i) => course(i + 1));
    mockCourses(many);
    render(<Controlled initial={many.slice(0, 11).map((c) => c.id)} />);
    await userEvent.click(await box(/Curso 12 /));
    expect(screen.getByRole('status')).toHaveTextContent(/Máximo 12 cursos/);
    expect(screen.getByRole('checkbox', { name: /Curso 13 / })).toBeDisabled();
    expect(screen.getByRole('checkbox', { name: /Curso 12 / })).toBeEnabled();
    await userEvent.click(screen.getByRole('checkbox', { name: /Curso 12 / }));
    expect(screen.getByRole('checkbox', { name: /Curso 13 / })).toBeEnabled();
  });

  it('with keepOne, unchecking the last course shows an error and keeps the list', async () => {
    mockCourses(COURSES);
    const seen: string[][] = [];
    render(<Controlled initial={[uuid(1)]} onValue={(v) => seen.push(v)} />);
    const algebra = await box(/Álgebra/);
    expect(algebra).toBeChecked();
    await userEvent.click(algebra);
    expect(await screen.findByText('Elige al menos un curso.')).toBeInTheDocument();
    expect(algebra).toBeChecked();
    expect(seen).toEqual([]);
    await userEvent.click(await box(/Cálculo/));
    expect(screen.queryByText('Elige al menos un curso.')).toBeNull();
  });

  it('shows a translated error with a retry, and an empty state', async () => {
    mockCourses(COURSES, { fail: true });
    const { unmount } = render(<Controlled />);
    expect(await screen.findByText('No se pudieron cargar los cursos.')).toBeInTheDocument();
    mockCourses(COURSES);
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    expect(await box(/Álgebra/)).toBeInTheDocument();
    unmount();
    mockCourses([]);
    render(<Controlled />);
    expect(await screen.findByText('Todavía no hay cursos en la institución.')).toBeInTheDocument();
  });

  it('lists a selected course that no longer exists as unavailable, and it can be removed', async () => {
    mockCourses(COURSES);
    render(<Controlled initial={[uuid(1), uuid(99)]} />);
    await box(/Álgebra/);
    expect(await screen.findByText(/Curso no disponible/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /Quitar Curso no disponible/ }));
    expect(screen.queryByText(/Curso no disponible/)).toBeNull();
  });

  it('has no accessibility violations', async () => {
    mockCourses(COURSES);
    const { container } = render(<Controlled initial={[uuid(1)]} />);
    await box(/Álgebra/);
    await expectNoA11yViolations(container);
  });
});

describe('CoursePicker — courses beyond the first page are resolved by id', () => {
  const ALL = [...COURSES, course(5, { fullName: 'Química', shortName: 'QUI' }), course(6, { fullName: 'Retórica', shortName: 'RET', visible: false })];

  it('shows the real name of a selected course missing from the first page, with its hidden badge, and no false "unavailable"', async () => {
    mockCourses(ALL, { cap: 2 });
    render(<Controlled initial={[uuid(5), uuid(6)]} />);
    const order = () => screen.getByRole('list', { name: 'Orden en la portada' });
    await waitFor(() => expect(within(order()).getByText('Química')).toBeInTheDocument());
    expect(within(order()).getByText('Retórica')).toBeInTheDocument();
    expect(within(within(order()).getByText('Retórica').closest('li')!).getByText('Oculto')).toBeInTheDocument();
    expect(screen.queryByText(/Curso no disponible/)).toBeNull();
    expect(requests.some((r) => r.includes(`/tenant/courses/${uuid(5)}`))).toBe(true);
  });

  it('shows a neutral loading label while the lookup is in flight and "unavailable" only after a 404', async () => {
    mockCourses(ALL, { cap: 2 });
    render(<Controlled initial={[uuid(99)]} />);
    expect(await screen.findByText('Cargando…')).toBeInTheDocument();
    expect(screen.queryByText(/Curso no disponible/)).toBeNull();
    expect(await screen.findByText(/Curso no disponible/)).toBeInTheDocument();
  });
});

describe('featured courses form', () => {
  let last: EditorState;
  it('stores the chosen ids in order and keeps at least one', async () => {
    mockCourses(COURSES);
    const block = { id: 'c', type: 'featuredCourses', props: { courseIds: [uuid(1)] } } as SiteBlock;
    render(<Harness block={block} onState={(s) => { last = s; }} />);
    await userEvent.click(await box(/Cálculo/));
    expect((last.content.blocks[0] as any).props.courseIds).toEqual([uuid(1), uuid(3)]);
    await userEvent.click(screen.getByRole('checkbox', { name: /Álgebra/ }));
    await userEvent.click(screen.getByRole('checkbox', { name: /Cálculo/ }));
    expect((last.content.blocks[0] as any).props.courseIds).toEqual([uuid(3)]);
    expect(await screen.findByText('Elige al menos un curso.')).toBeInTheDocument();
  });
});
