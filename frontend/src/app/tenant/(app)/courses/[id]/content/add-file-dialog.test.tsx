import { useState } from 'react';
import type { MaterialActions } from '@/lib/material/hooks';
import { fireEvent, renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { AddFileDialog } from './add-file-dialog';

function Host({ actions }: { actions: MaterialActions }) {
  const [open, setOpen] = useState(true);
  return <><span data-testid="state">{open ? 'abierto' : 'cerrado'}</span><AddFileDialog open={open} onOpenChange={setOpen} courseId="c1" sectionId="s1" actions={actions} /></>;
}

describe('AddFileDialog — subida en curso', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ fileBytesUsed: 0, fileBytesLimit: 1_000_000_000, maxFileBytes: 100_000_000 }));
  });

  const startUpload = async () => {
    let signal: AbortSignal | undefined;
    const uploadFile = vi.fn((_s: string, _f: File, o: { signal?: AbortSignal; onProgress?: (n: number) => void }) => {
      signal = o.signal;
      o.onProgress?.(37);
      return new Promise<void>(() => {});
    });
    render(<Host actions={{ uploadFile } as unknown as MaterialActions} />);
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.upload(input, new File(['x'], 'guia.pdf', { type: 'application/pdf' }));
    await userEvent.click(screen.getByRole('button', { name: 'Subir' }));
    const bar = await screen.findByRole('progressbar');
    return { bar, signal: () => signal };
  };

  it('no cierra ni cancela la subida con Escape o un clic fuera, y el nombre de la barra no lleva el porcentaje', async () => {
    const { bar, signal } = await startUpload();
    expect(bar).toHaveAttribute('aria-label', 'Subiendo archivo');
    expect(bar).toHaveAttribute('aria-valuenow', '37');
    await userEvent.keyboard('{Escape}');
    fireEvent.pointerDown(document.body);
    fireEvent.click(document.body);
    expect(screen.getByTestId('state')).toHaveTextContent('abierto');
    expect(signal()?.aborted).toBe(false);
  });

  it('cancelar explícitamente sí aborta la subida', async () => {
    const { signal } = await startUpload();
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.getByTestId('state')).toHaveTextContent('cerrado'));
    expect(signal()?.aborted).toBe(true);
  });

  it('sin subida en curso Escape sí cierra', async () => {
    render(<Host actions={{} as MaterialActions} />);
    await userEvent.keyboard('{Escape}');
    await waitFor(() => expect(screen.getByTestId('state')).toHaveTextContent('cerrado'));
  });
});
