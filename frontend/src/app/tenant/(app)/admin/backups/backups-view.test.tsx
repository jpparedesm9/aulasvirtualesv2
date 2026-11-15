import type { BackupJob, BackupPolicy, PageResponse } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { BackupsView } from './backups-view';

vi.mock('./lazy', async () => ({
  LazyCreateBackupDialog: (await import('./create-backup-dialog')).CreateBackupDialog,
  LazyRestoreDialog: (await import('./restore-dialog')).RestoreDialog,
  LazyImportBackupDialog: (await import('./import-backup-dialog')).ImportBackupDialog,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));
const policy: BackupPolicy = { enabled: false, intervalHours: 24, keepLast: 7, includeFiles: false, nextRunAt: null };
const job = (over: Partial<BackupJob>): BackupJob => ({
  id: 'j1', kind: 'BACKUP', trigger: 'MANUAL', status: 'COMPLETED', includeFiles: false, filename: 'backup-demo.zip', sizeBytes: 2048, sha256: 'x', sourceJobId: null, schemaVersion: '9',
  stats: {}, error: null, createdBy: null, createdAt: '2026-10-07T10:00:00Z', startedAt: null, finishedAt: null, ...over,
});
const page = (content: BackupJob[]): PageResponse<BackupJob> => ({ content, totalElements: content.length, page: 0, size: 25 });

describe('BackupsView', () => {
  beforeEach(() => { vi.restoreAllMocks(); vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page([]))); });

  it('shows statuses, sizes and per-job actions', async () => {
    const { container } = render(<BackupsView initial={page([job({}), job({ id: 'j2', status: 'FAILED', error: 'backup-invalid: x', sizeBytes: null, trigger: 'SCHEDULED' })])} initialPolicy={policy} slug="demo" />);
    expect(screen.getByText('Completado')).toBeInTheDocument();
    expect(screen.getByText('Fallido')).toBeInTheDocument();
    expect(screen.getByText('2.0 KB')).toBeInTheDocument();
    expect(screen.getByText('backup-invalid: x')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Restaurar: backup-demo.zip' })).toBeEnabled();
    expect(screen.getAllByRole('button', { name: /^Descargar/ })).toHaveLength(1);          // un fallido no se descarga
    await expectNoA11yViolations(container);
  });

  it('blocks new backups and restores while one is running', () => {
    render(<BackupsView initial={page([job({ id: 'j3', status: 'RUNNING' }), job({})])} initialPolicy={policy} slug="demo" />);
    expect(screen.getByRole('button', { name: 'Crear respaldo' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Restaurar: backup-demo.zip' })).toBeDisabled();
  });

  it('requires typing the institution slug to enable the restore button', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page([job({})])));   // el refetch inicial devuelve lo mismo
    render(<BackupsView initial={page([job({})])} initialPolicy={policy} slug="demo" />);
    await userEvent.click(screen.getByRole('button', { name: 'Restaurar: backup-demo.zip' }));
    const confirm = await screen.findByLabelText(/Escribe «demo» para confirmar/);
    const submit = screen.getByRole('button', { name: 'Restaurar' });
    expect(submit).toBeDisabled();
    await userEvent.type(confirm, 'demo');
    expect(submit).toBeEnabled();
  });

  it('opens the package details with rows per table and warnings', async () => {
    const j = job({ schemaVersion: '9', sha256: 'abc123', stats: { app_user: 3, course: 2, files: 1, warnings: ['table x ignored'], sourceTenant: 'demo' } });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page([j])));
    render(<BackupsView initial={page([j])} initialPolicy={policy} slug="demo" />);
    await userEvent.click(screen.getByRole('button', { name: 'Detalle: backup-demo.zip' }));
    expect(await screen.findByText('table x ignored')).toBeInTheDocument();
    expect(screen.getByText('app_user')).toBeInTheDocument();
    expect(screen.getByText('abc123')).toBeInTheDocument();
  });

  it('marks an automatic backup saved without files because they exceeded the limit', async () => {
    const j = job({ trigger: 'SCHEDULED', includeFiles: false, stats: { files: 0, filesSkipped: { reason: 'too-large', totalBytes: 3221225472, limitBytes: 2147483648 } } });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(page([j])));
    render(<BackupsView initial={page([j])} initialPolicy={policy} slug="demo" />);
    expect(screen.getByText('Sin archivos: superaban el tope de 2.00 GB')).toBeInTheDocument();
    expect(within(screen.getByRole('table')).queryByText('Incluir el contenido de los archivos')).not.toBeInTheDocument();   // la fila no dice «con archivos»
    await userEvent.click(screen.getByRole('button', { name: 'Detalle: backup-demo.zip' }));
    expect(await screen.findByText(/los archivos superaban el tope de 2.00 GB por respaldo/)).toBeInTheDocument();
  });

  it('shows no files warning on a normal backup', () => {
    render(<BackupsView initial={page([job({ includeFiles: true, stats: { files: 3 } })])} initialPolicy={policy} slug="demo" />);
    expect(screen.queryByText(/Sin archivos/)).not.toBeInTheDocument();
  });

  it('shows the empty state', () => {
    render(<BackupsView initial={page([])} initialPolicy={policy} slug="demo" />);
    expect(screen.getByText('Aún no hay respaldos')).toBeInTheDocument();
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    render(<BackupsView initial={page([job({}), job({ id: 'j2', status: 'FAILED', error: 'x', sizeBytes: null, trigger: 'SCHEDULED' })])} initialPolicy={policy} slug="demo" />);
    expectStackedLabels();
  });
});
