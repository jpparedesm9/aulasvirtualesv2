import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ContentTab } from './content-tab';

const material = { courseId: 'c1', canEdit: true, sections: [] };

describe('ContentTab', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('students get the viewer only', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { calls.push(String(input)); return Response.json(material); });
    render(<ContentTab courseId="c1" canEdit={false} />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    expect(screen.queryByRole('switch', { name: 'Ver como estudiante' })).toBeNull();
    expect(calls).toContain('/bff/tenant/courses/c1/material?view=student');
  });

  it('editors switch between the editor and the student preview', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      calls.push(String(input));
      if (String(input).endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
      return Response.json(material);
    });
    render(<ContentTab courseId="c1" canEdit />);
    expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('switch', { name: 'Ver como estudiante' }));
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
    await waitFor(() => expect(calls).toContain('/bff/tenant/courses/c1/material?view=student'));
  });

  it('puts an h2 above the h3 headings of the editor and viewer', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(material));
    render(<ContentTab courseId="c1" canEdit={false} />);
    await screen.findByText('Todavía no hay contenido');
    expect(screen.getByRole('heading', { level: 2, name: 'Contenido' })).toBeInTheDocument();
  });
});
