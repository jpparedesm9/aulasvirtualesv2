import { renderWithProviders as render, screen } from '@/test/render';
import { LazyProfilesDialog } from './lazy-profiles-dialog';

describe('LazyProfilesDialog', () => {
  afterEach(() => vi.restoreAllMocks());

  it('loads the dialog chunk on demand and shows the saved profiles', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ profiles: [], canSave: true, max: 5 }));
    render(<LazyProfilesDialog scope="PERSONAL" open onOpenChange={() => {}} />);
    expect(await screen.findByRole('dialog', { name: 'Datos de facturación guardados' })).toBeInTheDocument();
    expect(await screen.findByText('No hay datos guardados')).toBeInTheDocument();
  });
});
