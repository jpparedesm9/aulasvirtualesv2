import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { Alert, Card, CardContent, CardDescription, CardHeader, CardTitle, Divider, Skeleton } from '@/components/ui';

describe('Card', () => {
  it('composes header/title/description/content', async () => {
    const { container } = render(
      <Card interactive>
        <CardHeader><CardTitle>Ajustes</CardTitle><CardDescription>Nombre e idiomas</CardDescription></CardHeader>
        <CardContent>Contenido</CardContent>
      </Card>,
    );
    expect(screen.getByRole('heading', { name: 'Ajustes' })).toBeInTheDocument();
    expect(container.firstElementChild).toHaveAttribute('data-interactive', 'true');
    await expectNoA11yViolations(container);
  });
});

describe('Alert', () => {
  it('uses role=alert for danger and status otherwise; dismiss works', async () => {
    const onDismiss = vi.fn();
    render(<Alert tone="danger" title="Error" onDismiss={onDismiss} dismissLabel="Cerrar">Algo falló</Alert>);
    expect(screen.getByRole('alert')).toHaveTextContent('Algo falló');
    await userEvent.click(screen.getByRole('button', { name: 'Cerrar' }));
    expect(onDismiss).toHaveBeenCalled();
    render(<Alert tone="info">Nota</Alert>);
    expect(screen.getByRole('status')).toHaveTextContent('Nota');
  });
});

describe('Skeleton & Divider', () => {
  it('skeleton is aria-hidden; divider is a separator', () => {
    const { container } = render(<div><Skeleton variant="text" /><Divider /></div>);
    expect(container.querySelector('[data-slot="skeleton"]')).toHaveAttribute('aria-hidden', 'true');
    expect(screen.getByRole('separator')).toBeInTheDocument();
  });
});
