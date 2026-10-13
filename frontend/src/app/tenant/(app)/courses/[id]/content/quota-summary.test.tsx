import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { QuotaSummary } from './quota-summary';

const quota = (q: Record<string, number>) =>
  vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(q));

describe('QuotaSummary', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows only the summary until expanded', async () => {
    quota({ fileBytesUsed: 10, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<QuotaSummary courseId="c1" />);
    const toggle = await screen.findByRole('button', { name: 'Espacio usado: archivos 10 %' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('meter')).toBeNull();
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('meter', { name: 'Espacio de archivos de la institución' })).toHaveAttribute('aria-valuetext', '10 B de 100 B');
  });

  it('keeps the warning text visible while collapsed', async () => {
    quota({ fileBytesUsed: 85, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<QuotaSummary courseId="c1" />);
    expect(await screen.findByText('Queda poco espacio para archivos.')).toBeInTheDocument();
    expect(screen.queryByRole('meter')).toBeNull();
  });

  it('rounds the percentage down so 79.6 % never reads as the 80 % warning threshold', async () => {
    quota({ fileBytesUsed: 796, fileBytesLimit: 1000, maxFileBytes: 50 });
    render(<QuotaSummary courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Espacio usado: archivos 79 %' })).toBeInTheDocument();
    expect(screen.queryByText('Queda poco espacio para archivos.')).toBeNull();
  });

  it('warns about video when only video is full', async () => {
    quota({ fileBytesUsed: 1, fileBytesLimit: 100, maxFileBytes: 50, videoBytesUsed: 100, videoBytesLimit: 100 });
    render(<QuotaSummary courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Espacio usado: archivos 1 % · vídeo 100 %' })).toBeInTheDocument();
    expect(screen.getByText('Se alcanzó la cuota de vídeo de la institución.')).toBeInTheDocument();
    expect(screen.queryByText('Queda poco espacio para archivos.')).toBeNull();
  });

  it('shows each warning once when expanded', async () => {
    quota({ fileBytesUsed: 85, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<QuotaSummary courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /^Espacio usado/ }));
    expect(screen.getAllByText('Queda poco espacio para archivos.')).toHaveLength(1);
  });

  it('renders nothing without data', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({}, { status: 500 }));
    const { container } = render(<QuotaSummary courseId="c1" />);
    await new Promise((r) => setTimeout(r, 0));
    expect(container).toBeEmptyDOMElement();
  });
});
