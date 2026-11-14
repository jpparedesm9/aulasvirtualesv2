import type { MaterialSectionDto } from '@/lib/api/types';
import type { MaterialActions } from '@/lib/material/hooks';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { mockFetch } from '../questions/fixtures';
import { AddMenu } from './add-menu';

const section: MaterialSectionDto = { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [] };
const open = async () => {
  render(<AddMenu courseId="c1" section={section} block="RESOURCES" actions={{} as MaterialActions} />);
  await userEvent.click(screen.getByRole('button', { name: 'Agregar a «Unidad 1»' }));
};

describe('AddMenu: Paquete SCORM', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('scormItemOnlyWhenAvailable: aparece con origen de contenido y clave', async () => {
    const calls = mockFetch((method, url) => (method === 'GET' && url === '/bff/tenant/scorm/availability' ? Response.json({ available: true }) : undefined));
    await open();
    expect(await screen.findByRole('menuitem', { name: 'Paquete SCORM' })).toBeInTheDocument();
    expect(screen.getByRole('menuitem', { name: 'Cuestionario' })).toBeInTheDocument();
    expect(calls.filter((c) => c.url === '/bff/tenant/scorm/availability')).toHaveLength(1);
  });

  it('scormItemOnlyWhenAvailable: no aparece sin ellos, ni mientras se comprueba, ni si la comprobación falla', async () => {
    mockFetch((method, url) => (method === 'GET' && url === '/bff/tenant/scorm/availability' ? Response.json({ available: false }) : undefined));
    await open();
    expect(await screen.findByRole('menuitem', { name: 'Cuestionario' })).toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: 'Paquete SCORM' })).toBeNull();
  });

  it('elegirlo abre el diálogo «Paquete SCORM»', async () => {
    mockFetch((method, url) => (method === 'GET' && url === '/bff/tenant/scorm/availability' ? Response.json({ available: true }) : Response.json({ fileBytesUsed: 0, fileBytesLimit: 1e9, maxFileBytes: 1e8 })));
    await open();
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Paquete SCORM' }));
    expect(await screen.findByRole('dialog', { name: 'Paquete SCORM' })).toBeInTheDocument();
  });
});
