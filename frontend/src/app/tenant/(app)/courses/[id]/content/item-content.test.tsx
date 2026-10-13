import type { MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { ItemContent } from './item-content';

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, video: null } as const;

describe('ItemContent', () => {
  it('un enlace http(s) ofrece abrirlo en otra pestaña', () => {
    const item: MaterialItemDto = { ...base, id: 'l1', kind: 'LINK', title: 'Álgebra', link: { url: 'https://example.org/algebra' } };
    render(<ItemContent courseId="c1" item={item} />);
    expect(screen.getByRole('link', { name: /Abrir enlace/i })).toHaveAttribute('href', 'https://example.org/algebra');
  });

  it('un enlace con esquema peligroso no se renderiza', () => {
    const item: MaterialItemDto = { ...base, id: 'l2', kind: 'LINK', title: 'X', link: { url: 'javascript:alert(1)' } };
    render(<ItemContent courseId="c1" item={item} />);
    expect(screen.queryByRole('link')).toBeNull();
  });

  it('una actividad de foro lleva a su espacio', () => {
    const item: MaterialItemDto = { ...base, id: 'fo1', kind: 'FORUM', title: 'Debate', link: null };
    render(<ItemContent courseId="c1" item={item} />);
    expect(screen.getByRole('link')).toHaveAttribute('href', '/courses/c1/community/activities/fo1');
  });
});
