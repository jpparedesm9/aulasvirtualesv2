import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import type { AuditEntry } from '@/lib/api/types';
import { AuditTable } from './audit-table';

const entry = (over: Partial<AuditEntry>): AuditEntry => ({
  id: '00000000-0000-4000-8000-000000000001', at: '2026-10-07T12:30:00Z', actor: '00000000-0000-4000-8000-0000000000aa',
  actorEmail: 'root@aulasvirtuales.cloud', action: 'setting.update', key: null, detail: 'keys=storage.r2.bucket', ...over,
});

describe('AuditTable', () => {
  it('renders the actor, a translated action and the detail', () => {
    render(<AuditTable entries={[entry({}), entry({ id: '2', action: 'storage.prepare_bucket', detail: 'cors=specific' }), entry({ id: '3', action: 'something.new', detail: null }),
      entry({ id: '4', action: 'material.video_provider.update', detail: 'tenant=t bunnyEnabled=true' })]} />);
    expect(screen.getAllByText('root@aulasvirtuales.cloud')).toHaveLength(4);
    expect(screen.getByText('Destino de vídeo de una institución')).toBeInTheDocument();
    expect(screen.getByText('Ajustes actualizados')).toBeInTheDocument();
    expect(screen.getByText('Bucket preparado')).toBeInTheDocument();
    expect(screen.getByText('something.new')).toBeInTheDocument();   // acción desconocida: se muestra tal cual
    expect(screen.getByText('keys=storage.r2.bucket')).toBeInTheDocument();
  });

  it('shows an empty state', () => {
    render(<AuditTable entries={[]} />);
    expect(screen.getByText('Aún no hay actividad')).toBeInTheDocument();
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<AuditTable entries={[entry({})]} />);
    await expectNoA11yViolations(container);
  });
});
