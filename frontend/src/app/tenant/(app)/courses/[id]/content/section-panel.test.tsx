import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { SectionPanel } from './section-panel';

const item = (id: string, status: 'DRAFT' | 'PUBLISHED'): MaterialItemDto => ({
  id, sectionId: 's1', kind: 'LINK', block: 'RESOURCES', title: id, position: 0, status, publishAt: null, visibleToStudents: status === 'PUBLISHED',
  file: null, link: { url: 'https://example.org' }, video: null,
});
const section: MaterialSectionDto = {
  id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true,
  items: [item('a', 'PUBLISHED'), item('b', 'DRAFT'), item('c', 'DRAFT')],
};

function ui(open: boolean, onOpenChange = vi.fn()) {
  return render(
    <SectionPanel section={section} handle={null} actions={{} as never} onError={() => {}} open={open} onOpenChange={onOpenChange}>
      <p>contenido</p>
    </SectionPanel>,
  );
}

describe('SectionPanel', () => {
  it('summarises items and drafts in text', () => {
    ui(true);
    expect(screen.getByText(/3 elementos/)).toBeInTheDocument();
    expect(screen.getByText(/2 en borrador/)).toBeInTheDocument();
  });

  it('uses a named group so row buttons are not revealed by hovering the section', () => {
    ui(true);
    const header = screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 1»' }).parentElement as HTMLElement;
    expect(header.className).toContain('group/section');
    expect(header.contains(screen.getByRole('region', { name: 'Unidad 1' }))).toBe(false);
  });

  it('exposes the toggle state and notifies changes', async () => {
    const onOpenChange = vi.fn();
    ui(true, onOpenChange);
    const toggle = screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 1»' });
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    await userEvent.click(toggle);
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  it('hints the item count of an empty section only while it is folded', () => {
    const empty = { ...section, items: [] };
    const view = render(<SectionPanel section={empty} handle={null} actions={{} as never} onError={() => {}} open={false} onOpenChange={() => {}}><p>contenido</p></SectionPanel>);
    expect(screen.getByText('Sin elementos')).toBeInTheDocument();
    view.rerender(<SectionPanel section={empty} handle={null} actions={{} as never} onError={() => {}} open onOpenChange={() => {}}><p>contenido</p></SectionPanel>);
    expect(screen.queryByText('Sin elementos')).toBeNull();
  });

  it('makes the content inert when collapsed', () => {
    ui(false);
    expect(screen.getByRole('button', { name: 'Mostrar u ocultar la unidad «Unidad 1»' })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByText('contenido').closest('[inert]')).not.toBeNull();
  });
});
