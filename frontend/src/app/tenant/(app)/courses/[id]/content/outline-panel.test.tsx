import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { CourseProgress } from '@/lib/progress/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { lockedSection } from '../units/fixtures';
import { OutlinePanel } from './outline-panel';

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, block: 'RESOURCES', file: null, video: null } as const;
const link = (id: string, title: string, sectionId: string): MaterialItemDto => ({ ...base, id, sectionId, kind: 'LINK', title, link: { url: 'https://example.org' } });
const sections: MaterialSectionDto[] = [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Intro', 's1'), link('b', 'Lectura', 's1')] },
  { id: 's2', title: 'Unidad 2', summary: '', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('c', 'Práctica', 's2')] },
];
const progress: CourseProgress = { tracked: true, course: { done: 1, total: 3, percent: 33 },
  sections: [{ sectionId: 's1', counts: { done: 1, total: 2, percent: 50 } }, { sectionId: 's2', counts: { done: 0, total: 1, percent: 0 } }],
  items: [{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: false, position: 30 }] };

describe('OutlinePanel', () => {
  // El título de la unidad no se parte (truncate): sin min-w-0 la sección crece hasta el ancho del título, rebasa la columna del índice y recorta el anillo de foco del enlace de la unidad.
  it('cada unidad puede encogerse al ancho del índice aunque su título sea largo', () => {
    render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={() => {}} />);
    expect(screen.getByRole('button', { name: /Unidad 1/ }).closest('section')).toHaveClass('min-w-0');
  });

  it('abre la sección del ítem actual y marca aria-current', () => {
    render(<OutlinePanel sections={sections} progress={progress} currentId="c" onSelect={() => {}} />);
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('button', { name: /Unidad 1/ })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByRole('button', { name: /Práctica/ })).toHaveAttribute('aria-current', 'true');
  });

  it('muestra hechos/total por sección y el estado en texto', () => {
    render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={() => {}} />);
    expect(screen.getByText('1/2')).toBeInTheDocument();
    const list = screen.getByRole('list', { name: /Unidad 1/ });
    expect(within(list).getByText('Completado')).toBeInTheDocument();
    expect(within(list).getByText('En curso')).toBeInTheDocument();
  });

  it('seleccionar un ítem llama a onSelect con su id', async () => {
    const onSelect = vi.fn();
    render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={onSelect} />);
    await userEvent.click(screen.getByRole('button', { name: /Lectura/ }));
    expect(onSelect).toHaveBeenCalledWith('b');
  });

  it('se puede plegar y desplegar una sección', async () => {
    render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: /Unidad 2/ }));
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('button', { name: /Práctica/ })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /Unidad 2/ }));
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('button', { name: /Práctica/ })).toBeNull();
  });

  it('al mover el ítem actual a otra sección, esa sección se abre sin clic', () => {
    const { rerender } = render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={() => {}} />);
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'false');
    rerender(<OutlinePanel sections={sections} progress={progress} currentId="c" onSelect={() => {}} />);
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'true');
  });

  it('una sección plegada a mano se reabre cuando el ítem actual pasa a ella', async () => {
    const { rerender } = render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: /Unidad 1/ }));
    expect(screen.getByRole('button', { name: /Unidad 1/ })).toHaveAttribute('aria-expanded', 'false');
    rerender(<OutlinePanel sections={sections} progress={progress} currentId="b" onSelect={() => {}} />);
    expect(screen.getByRole('button', { name: /Unidad 1/ })).toHaveAttribute('aria-expanded', 'true');
    // y se puede volver a plegar a mano
    await userEvent.click(screen.getByRole('button', { name: /Unidad 1/ }));
    expect(screen.getByRole('button', { name: /Unidad 1/ })).toHaveAttribute('aria-expanded', 'false');
  });

  it('anuncia el tipo de cada ítem (foro, página) en texto', () => {
    const mixed: MaterialSectionDto[] = [{ ...sections[0]!, items: [
      { ...link('f', 'Debate', 's1'), kind: 'FORUM', link: null }, { ...link('p', 'Apuntes', 's1'), kind: 'PAGE', link: null },
    ] }];
    render(<OutlinePanel sections={mixed} currentId="f" onSelect={() => {}} />);
    expect(screen.getByRole('button', { name: /Debate.*Foro/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Apuntes.*Página/ })).toBeInTheDocument();
  });

  it('forceOpen abre todas las secciones', () => {
    render(<OutlinePanel sections={sections} currentId="a" onSelect={() => {}} forceOpen />);
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'true');
  });

  it('no tiene violaciones de accesibilidad con ítem actual y progreso', async () => {
    const { container } = render(<OutlinePanel sections={sections} progress={progress} currentId="b" onSelect={() => {}} />);
    await expectNoA11yViolations(container);
  });

  it('sin progreso no muestra contadores ni estados', () => {
    render(<OutlinePanel sections={sections} currentId="a" onSelect={() => {}} />);
    expect(screen.queryByText('1/2')).toBeNull();
    expect(screen.queryByText('Completado')).toBeNull();
  });

  it('«viendo» solo si el ítem actual es un vídeo', () => {
    const file: MaterialItemDto = { ...base, id: 'f', kind: 'FILE', title: 'Guía', link: null, file: { assetId: 'a', filename: 'g.pdf', contentType: 'application/pdf', sizeBytes: 10 } };
    render(<OutlinePanel sections={[{ id: 's1', title: 'U', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [file] }]} progress={progress} currentId="f" onSelect={() => {}} />);
    expect(screen.queryByText('viendo')).toBeNull();
  });

  describe('avance y «viendo»', () => {
    const vid = (id: string, durationSeconds: number | null): MaterialItemDto => ({ ...base, id, kind: 'VIDEO', title: `Vídeo ${id}`,
      link: null, video: { videoId: 'm' + id, provider: 'VIDEO_SERVICE', externalId: 'x', status: 'READY', durationSeconds, thumbnailUrl: null, embedUrl: null } });
    const secs = (items: MaterialItemDto[]): MaterialSectionDto[] => [{ id: 's1', title: 'U', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items }];
    const prog = (tracked: boolean, items: CourseProgress['items']): CourseProgress => ({ ...progress, tracked, items });

    it('pinta la barra con el porcentaje y su texto para lector de pantalla', () => {
      const { container } = render(<OutlinePanel sections={secs([vid('a', 200)])} progress={prog(true, [{ itemId: 'a', completed: false, position: 50 }])} currentId={null} onSelect={() => {}} />);
      expect((container.querySelector('[data-testid="watched-bar"]') as HTMLElement).style.width).toBe('25%');
      expect(screen.getByText('25 % visto')).toHaveClass('sr-only');
    });

    it.each([
      ['sin seguimiento', false, 200, 50],
      ['sin duración', true, null, 50],
      ['posición 0', true, 200, 0],
    ])('no pinta barra %s', (_n, tracked, duration, position) => {
      const { container } = render(<OutlinePanel sections={secs([vid('a', duration)])} progress={prog(tracked, [{ itemId: 'a', completed: false, position }])} currentId={null} onSelect={() => {}} />);
      expect(container.querySelector('[data-testid="watched-bar"]')).toBeNull();
      expect(screen.queryByText(/ % visto/)).toBeNull();
    });

    it('la barra no pasa del 100 %', () => {
      const { container } = render(<OutlinePanel sections={secs([vid('a', 100)])} progress={prog(true, [{ itemId: 'a', completed: true, position: 500 }])} currentId={null} onSelect={() => {}} />);
      expect((container.querySelector('[data-testid="watched-bar"]') as HTMLElement).style.width).toBe('100%');
    });

    it('un vídeo completado muestra 100 % aunque su posición guardada sea 0', () => {
      const { container } = render(<OutlinePanel sections={secs([vid('a', 100)])} progress={prog(true, [{ itemId: 'a', completed: true, position: 0 }])} currentId={null} onSelect={() => {}} />);
      expect((container.querySelector('[data-testid="watched-bar"]') as HTMLElement).style.width).toBe('100%');
    });

    it('«viendo» solo en la fila actual', () => {
      render(<OutlinePanel sections={secs([vid('a', 100), vid('b', 100)])} progress={prog(true, [])} currentId="b" onSelect={() => {}} />);
      expect(screen.getAllByText('viendo')).toHaveLength(1);
      expect(screen.getByRole('button', { name: /Vídeo b/ })).toHaveAttribute('aria-current', 'true');
      expect(within(screen.getByRole('button', { name: /Vídeo b/ })).getByText('viendo')).toBeInTheDocument();
    });
  });
  describe('agrupado por apartado', () => {
    const inBlock = (id: string, title: string, block: MaterialItemDto['block']): MaterialItemDto => ({ ...link(id, title, 's1'), block });
    const unit: MaterialSectionDto = { ...sections[0]!, items: [inBlock('p', 'Proyecto final', 'PROJECT'), inBlock('r', 'Lectura base', 'RESOURCES'), inBlock('q', 'Examen', 'ASSESSMENT')] };

    it('pone subtítulo solo a los apartados con ítems y en el orden fijo', () => {
      render(<OutlinePanel sections={[unit]} currentId="r" onSelect={() => {}} />);
      const list = screen.getByRole('list', { name: /Unidad 1/ });
      const rows = within(list).getAllByRole('listitem').map((li) => li.textContent ?? '');
      expect(rows.filter((r) => !/Lectura base|Examen|Proyecto final/.test(r))).toEqual(['Recursos de aprendizaje', 'Evaluación de la unidad', 'Proyecto interdisciplinario']);
      // cada subtítulo antecede a las filas de su apartado
      expect(rows[0]).toBe('Recursos de aprendizaje');
      expect(rows[1]).toContain('Lectura base');
      expect(rows[2]).toBe('Evaluación de la unidad');
      expect(rows[3]).toContain('Examen');
      expect(rows[4]).toBe('Proyecto interdisciplinario');
      expect(rows[5]).toContain('Proyecto final');
      expect(within(list).queryByText('Actividades de aprendizaje autónomo')).toBeNull();
    });

    it('no pinta la unidad programada (marcador bloqueado)', () => {
      render(<OutlinePanel sections={[unit, lockedSection('s9', 'Unidad 3', 2, '2030-01-01T00:00:00Z')]} currentId="r" onSelect={() => {}} />);
      expect(screen.queryByRole('button', { name: /Unidad 3/ })).toBeNull();
    });

    it('la cabecera usa el título de la unidad y la cuenta hechos/total sigue igual', () => {
      render(<OutlinePanel sections={[{ ...unit, title: 'Fundamentos' }]} progress={progress} currentId="r" onSelect={() => {}} />);
      expect(screen.getByRole('button', { name: /Fundamentos/ })).toBeInTheDocument();
      expect(screen.getByText('1/2')).toBeInTheDocument();
    });
  });
});
