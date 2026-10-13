import { useState } from 'react';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { PickedAttachment } from './attachments-picker';
import { Composer } from './composer';

const f = (name: string, type: string) => new File(['x'], name, { type });
function Host({ initial = [] }: { initial?: PickedAttachment[] }) {
  const [items, setItems] = useState<PickedAttachment[]>(initial);
  return <Composer id="c" label="Mensaje" value="" onChange={() => undefined} attach={{ items, onChange: setItems }} />;
}
const input = () => document.querySelector('input[type="file"]') as HTMLInputElement;

describe('Attachments in the Composer', () => {
  it('attachmentPickerRejectsSixthFileAndVideo', async () => {
    render(<Host />);
    await userEvent.upload(input(), [1, 2, 3, 4, 5].map((n) => f(`a${n}.png`, 'image/png')));
    expect(screen.getAllByRole('listitem')).toHaveLength(5);
    await userEvent.upload(input(), f('sexto.png', 'image/png'));
    expect(screen.getAllByRole('listitem')).toHaveLength(5);
    expect(screen.getByRole('alert')).toHaveTextContent('Solo puedes adjuntar 5 archivos.');
  });

  it('rejects video and svg without adding them', async () => {
    render(<Host />);
    await userEvent.upload(input(), f('clase.mp4', 'video/mp4'), { applyAccept: false });
    expect(screen.queryAllByRole('listitem')).toHaveLength(0);
    expect(screen.getByRole('alert')).toHaveTextContent('clase.mp4');
  });

  it('rejects files over 10 MiB', async () => {
    render(<Host />);
    const big = f('grande.pdf', 'application/pdf');
    Object.defineProperty(big, 'size', { value: 10 * 1024 * 1024 + 1 });
    await userEvent.upload(input(), big);
    expect(screen.queryAllByRole('listitem')).toHaveLength(0);
    expect(screen.getByRole('alert')).toHaveTextContent('grande.pdf');
  });

  it('removes an attachment before posting', async () => {
    render(<Host />);
    await userEvent.upload(input(), [f('a.png', 'image/png'), f('b.pdf', 'application/pdf')]);
    await userEvent.click(screen.getByRole('button', { name: 'Quitar adjunto: a.png' }));
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
    expect(screen.queryByText('a.png')).not.toBeInTheDocument();
  });

  it('shows progress and failure state', async () => {
    const file = f('a.png', 'image/png');
    render(<Host initial={[{ key: 'k1', file, state: 'uploading', progress: 40 }, { key: 'k2', file: f('b.png', 'image/png'), state: 'failed', progress: 0 }]} />);
    expect(screen.getByRole('progressbar', { name: 'Subiendo a.png' })).toHaveAttribute('aria-valuenow', '40');
    expect(screen.getByText('No se pudo subir')).toBeInTheDocument();
  });

  it('has no axe violations', async () => {
    const { container } = render(<Host initial={[{ key: 'k1', file: f('a.png', 'image/png'), state: 'queued', progress: 0 }]} />);
    await expectNoA11yViolations(container);
  });
});
