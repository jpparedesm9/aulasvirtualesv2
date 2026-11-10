import type { BackupJob } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { expectStackedLabels } from '@/test/stacked-table';
import { JobDetailDialog } from './job-detail-dialog';

const job: BackupJob = {
  id: 'j1', kind: 'BACKUP', trigger: 'MANUAL', status: 'COMPLETED', includeFiles: false, filename: 'backup-demo.zip', sizeBytes: 2048, sha256: 'x', sourceJobId: null, schemaVersion: '9',
  stats: { users: 12, courses: 3 }, error: null, createdBy: null, createdAt: '2026-10-07T10:00:00Z', startedAt: null, finishedAt: null,
};

describe('JobDetailDialog', () => {
  it('cada celda de datos lleva la etiqueta de su columna', () => {
    render(<JobDetailDialog job={job} onOpenChange={() => undefined} />);
    expect(screen.getByRole('table', { name: 'Contenido del paquete' })).toHaveAttribute('data-stack');
    expectStackedLabels(screen.getByRole('table'));
  });
});
