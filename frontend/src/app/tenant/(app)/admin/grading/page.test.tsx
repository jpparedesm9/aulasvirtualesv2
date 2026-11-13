import { createTranslator } from 'next-intl';
import es from '../../../../../../messages/es.json';
import { renderWithProviders as render, screen } from '@/test/render';
import GradingPage from './page';

vi.mock('server-only', () => ({}));
const mocks = vi.hoisted(() => ({ requireCapability: vi.fn(), serverApi: vi.fn() }));
vi.mock('@/lib/auth/server', () => ({ requireCapability: mocks.requireCapability, serverApi: mocks.serverApi }));
vi.mock('next-intl/server', () => ({ getTranslations: async (namespace: string) => createTranslator({ locale: 'es', messages: es, namespace } as never) }));
vi.mock('./scheme-form', () => ({ SchemeForm: ({ initial }: { initial: { scale: number } }) => <p>esquema sobre {initial.scale}</p> }));
vi.mock('./template-editor', () => ({ TemplateEditor: ({ initial }: { initial: { nodes: unknown[] } }) => <p>plantilla con {initial.nodes.length} nodos</p> }));

describe('/admin/grading', () => {
  it('exige tenant:settings:manage y pinta el esquema y la plantilla leídos en el servidor', async () => {
    mocks.serverApi.mockImplementation(async (path: string) => (path.endsWith('/scheme') ? { scale: 100 } : { editable: true, nodes: [{}, {}] }));
    mocks.requireCapability.mockImplementation(async (_path: string, _cap: string, load: (t: string) => Promise<unknown>) => ({ data: await load('tok') }));
    render(await GradingPage());
    expect(mocks.requireCapability).toHaveBeenCalledWith('/admin/grading', 'tenant:settings:manage', expect.any(Function));
    expect(mocks.serverApi).toHaveBeenCalledWith('/api/tenant/grading/scheme', 'tok');
    expect(mocks.serverApi).toHaveBeenCalledWith('/api/tenant/grading/template', 'tok');
    expect(screen.getByRole('heading', { level: 1, name: 'Calificación' })).toBeInTheDocument();
    expect(screen.getByText('esquema sobre 100')).toBeInTheDocument();
    expect(screen.getByText('plantilla con 2 nodos')).toBeInTheDocument();
  });
});
