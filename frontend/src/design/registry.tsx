'use client';
import { BookOpen, Bell, Mail, Plus, Search, Trash2 } from 'lucide-react';
import { useState, type ReactNode } from 'react';
import * as UI from '@/components/ui';

export interface GalleryEntry { group: string; name: string; render: () => ReactNode }

const ICON = { strokeWidth: 1.75, 'aria-hidden': true } as const;
const Row = ({ children }: { children: ReactNode }) => <div className="flex flex-wrap items-center gap-4">{children}</div>;
const Stack = ({ children }: { children: ReactNode }) => <div className="grid max-w-sm gap-6">{children}</div>;

function SelectDemo() {
  const [value, setValue] = useState('es');
  const options = [{ value: 'es', label: 'Español' }, { value: 'en', label: 'English' }, { value: 'fr', label: 'Français', disabled: true }];
  return (
    <Stack>
      <UI.Field htmlFor="g-select" label="Idioma"><UI.Select id="g-select" value={value} onValueChange={setValue} options={options} /></UI.Field>
      <UI.Field htmlFor="g-select-err" label="Con error" error="Elige un idioma"><UI.Select id="g-select-err" value="" onValueChange={setValue} options={options} placeholder="Selecciona…" /></UI.Field>
      <UI.Field htmlFor="g-select-off" label="Deshabilitado"><UI.Select id="g-select-off" value="es" onValueChange={setValue} options={options} disabled /></UI.Field>
    </Stack>
  );
}

function SortableDemo() {
  const [items, setItems] = useState([{ id: '1', title: 'Bienvenida' }, { id: '2', title: 'Guía de estudio' }, { id: '3', title: 'Clase grabada' }]);
  const labels: UI.SortableLabels = {
    handle: (t) => `Reordenar «${t}»`, moveUp: (t) => `Subir «${t}»`, moveDown: (t) => `Bajar «${t}»`,
    grabbed: (t, p, n) => `«${t}» tomado. Posición ${p} de ${n}.`,
    moved: (t, p, n) => `«${t}»: posición ${p} de ${n}.`, dropped: (t, p, n) => `«${t}» soltado en la posición ${p} de ${n}.`,
    cancelled: (t) => `Movimiento de «${t}» cancelado.`, instructions: 'Espacio para tomar, flechas para mover, Espacio para soltar.',
  };
  return (
    <div className="max-w-md">
      <UI.SortableList listId="demo" group="demo" items={items} getTitle={(i) => i.title} labels={labels} ariaLabel="Elementos de ejemplo"
        onMove={(id, _list, to) => setItems((xs) => { const from = xs.findIndex((x) => x.id === id); const next = xs.slice(); const [m] = next.splice(from, 1); next.splice(to, 0, m!); return next; })}
        renderItem={(item, handle, moves) => <div className="flex items-center gap-2 rounded-lg border border-border-subtle bg-bg-surface px-4 py-3 text-sm">{handle}<span className="min-w-0 flex-1 truncate">{item.title}</span>{moves}</div>} />
    </div>
  );
}

function CheckboxDemo() {
  const [on, setOn] = useState(true);
  const [mixed, setMixed] = useState<boolean | 'indeterminate'>('indeterminate');
  return (
    <Stack>
      <UI.Checkbox id="g-check" checked={on} onCheckedChange={setOn} label="Recibir avisos" description="Un correo al día como máximo." />
      <UI.Checkbox id="g-check-mixed" checked={mixed} onCheckedChange={setMixed} label="Selección parcial" />
      <UI.Checkbox id="g-check-off" checked={false} onCheckedChange={() => {}} label="Deshabilitado" disabled />
    </Stack>
  );
}

function SwitchDemo() {
  const [on, setOn] = useState(true);
  return (
    <Stack>
      <UI.Switch id="g-switch" checked={on} onCheckedChange={setOn} label="Modo compacto" />
      <UI.Switch id="g-switch-off" checked={false} onCheckedChange={() => {}} label="Deshabilitado" disabled />
    </Stack>
  );
}

function InlineEditDemo() {
  const [value, setValue] = useState('Unidad 1 · Introducción');
  const [slow, setSlow] = useState('Guardado lento (1,5 s)');
  return (
    <Stack>
      <UI.InlineEditableText value={value} onSave={setValue} editLabel={`Renombrar «${value}»`} inputLabel="Título" savingLabel="Guardando…" errorLabel="No se pudo guardar el título." />
      <UI.InlineEditableText value={slow} onSave={async (next) => { await new Promise((r) => setTimeout(r, 1500)); setSlow(next); }} editLabel={`Renombrar «${slow}»`} inputLabel="Título" savingLabel="Guardando…" errorLabel="No se pudo guardar el título." />
      <UI.InlineEditableText value="Siempre falla al guardar" onSave={async () => { await new Promise((r) => setTimeout(r, 500)); throw new Error('demo'); }} editLabel="Renombrar «Siempre falla al guardar»" inputLabel="Título" savingLabel="Guardando…" errorLabel="No se pudo guardar el título." />
      <UI.InlineEditableText value="Sin permiso de edición" onSave={() => {}} editLabel="Sin permiso de edición" inputLabel="Título" savingLabel="Guardando…" errorLabel="No se pudo guardar el título." disabled />
    </Stack>
  );
}

function RadioDemo() {
  const [value, setValue] = useState('sidebar');
  return (
    <UI.RadioGroup aria-label="Navegación" value={value} onValueChange={setValue} options={[
      { value: 'sidebar', label: 'Barra lateral', description: 'Siempre visible en pantallas anchas.' },
      { value: 'topbar', label: 'Barra superior' },
      { value: 'off', label: 'Deshabilitada', disabled: true },
    ]} />
  );
}

function ColorDemo() {
  const [value, setValue] = useState('#5d54e8');
  return (
    <Stack>
      <UI.Field htmlFor="g-color" label="Color de acento"><UI.ColorField id="g-color" value={value} onChange={setValue} onReset={() => setValue('#5d54e8')} /></UI.Field>
      <UI.Field htmlFor="g-color-err" label="Valor no válido" error="Usa seis dígitos hexadecimales"><UI.ColorField id="g-color-err" value="#12" onChange={() => {}} invalid /></UI.Field>
    </Stack>
  );
}

function PaginationDemo() {
  const [page, setPage] = useState(0);
  return <UI.Pagination page={page} size={10} total={42} onPageChange={setPage} labels={{ previous: 'Anterior', next: 'Siguiente', navigation: 'Paginación', status: (from, to, total) => `${from}–${to} de ${total}` }} />;
}

function PaletteDemo() {
  const [open, setOpen] = useState(false);
  return (
    <>
      <UI.Button variant="secondary" onClick={() => setOpen(true)}>Abrir paleta</UI.Button>
      <UI.CommandPalette open={open} onOpenChange={setOpen} placeholder="Buscar páginas y acciones…" emptyLabel="Sin resultados"
        items={[{ id: 'home', label: 'Inicio', group: 'Espacio' }, { id: 'users', label: 'Usuarios', group: 'Administración' }, { id: 'theme', label: 'Tema', group: 'Administración', hint: 'Editor' }]} />
    </>
  );
}

function ToastDemo() {
  const { toast } = UI.useToast();
  return (
    <Row>
      <UI.Button variant="secondary" onClick={() => toast({ title: 'Cambios guardados', tone: 'success' })}>Éxito</UI.Button>
      <UI.Button variant="secondary" onClick={() => toast({ title: 'Nueva versión disponible', description: 'Recarga para actualizar.', tone: 'info' })}>Información</UI.Button>
      <UI.Button variant="secondary" onClick={() => toast({ title: 'No se pudo guardar', tone: 'danger' })}>Error</UI.Button>
    </Row>
  );
}

function AlertDialogDemo() {
  const [open, setOpen] = useState(false);
  return (
    <UI.AlertDialog open={open} onOpenChange={setOpen}>
      <UI.AlertDialogTrigger asChild><UI.Button variant="danger" leading={<Trash2 className="size-icon" {...ICON} />}>Eliminar</UI.Button></UI.AlertDialogTrigger>
      <UI.AlertDialogContent title="¿Eliminar este dominio?" description="Quien entre por ese dominio dejará de ver la institución." confirmLabel="Eliminar" cancelLabel="Cancelar" tone="danger"
        onConfirm={async () => { await new Promise((r) => setTimeout(r, 600)); setOpen(false); }} />
    </UI.AlertDialog>
  );
}

function UploadRowDemo() {
  const labels = (state: string) => ({ state, progress: 'Progreso de la subida', pause: 'Pausar la subida', resume: 'Reanudar la subida',
    retry: 'Reintentar la subida', cancel: 'Cancelar la subida', dismiss: 'Descartar de las subidas' });
  return (
    <Stack>
      <UI.UploadRow name="clase-1.mp4" state="uploading" progress={0.42} labels={labels('Subiendo')} onPause={() => {}} onCancel={() => {}} />
      <UI.UploadRow name="clase-2.mp4" state="paused" progress={0.7} labels={labels('En pausa')} onResume={() => {}} onCancel={() => {}} />
      <UI.UploadRow name="clase-3.mp4" state="processing" progress={1} labels={labels('Procesando el vídeo…')} onDismiss={() => {}} />
      <UI.UploadRow name="clase-4.mp4" state="failed" progress={0.3} labels={labels('Error en la subida')} error="No se pudo subir. Inténtalo de nuevo." onRetry={() => {}} />
    </Stack>
  );
}

function AIPanelDemo() {
  const [messages, setMessages] = useState<UI.AIMessage[]>([{ id: '1', role: 'assistant', text: 'Hola, ¿en qué tema quieres practicar hoy?' }]);
  return (
    <UI.AIPanel status="Disponible" messages={messages} suggestions={['Resume la unidad 2', 'Ponme un ejemplo']} placeholder="Pregunta algo…" sendLabel="Enviar"
      onSend={(text) => setMessages((m) => [...m, { id: String(m.length + 1), role: 'user', text }])} />
  );
}

export const GALLERY: GalleryEntry[] = [
  { group: 'Acciones', name: 'Button', render: () => (
    <Row>
      {(['primary', 'secondary', 'ghost', 'strong', 'danger'] as const).map((v) => <UI.Button key={v} variant={v}>{v}</UI.Button>)}
      <UI.Button loading>Guardando</UI.Button><UI.Button disabled>Deshabilitado</UI.Button><UI.Button size="sm">Pequeño</UI.Button><UI.Button size="lg">Grande</UI.Button>
      <UI.Button leading={<Plus className="size-icon" {...ICON} />}>Con icono</UI.Button>
    </Row>
  ) },
  { group: 'Acciones', name: 'IconButton', render: () => (
    <Row>
      <UI.IconButton label="Buscar"><Search className="size-icon" {...ICON} /></UI.IconButton>
      <UI.IconButton label="Avisos" variant="ghost"><Bell className="size-icon" {...ICON} /></UI.IconButton>
      <UI.IconButton label="Pequeño" size="sm"><Plus className="size-icon" {...ICON} /></UI.IconButton>
      <UI.IconButton label="Deshabilitado" disabled><Mail className="size-icon" {...ICON} /></UI.IconButton>
    </Row>
  ) },
  { group: 'Acciones', name: 'Link', render: () => (
    <Row>
      <UI.Link href="/">Enlace en línea</UI.Link>
      <UI.Link href="/" variant="button">Como botón</UI.Link>
      <UI.Link href="/" variant="button" buttonVariant="secondary" size="sm">Secundario</UI.Link>
    </Row>
  ) },
  { group: 'Acciones', name: 'Spinner', render: () => <Row><UI.Spinner label="Cargando" /><UI.Spinner size="md" label="Cargando, tamaño mediano" /></Row> },

  { group: 'Formularios', name: 'Field', render: () => (
    <Stack>
      <UI.Field htmlFor="g-in" label="Correo" help="Institucional"><UI.Input id="g-in" placeholder="nombre@instituto.edu" /></UI.Field>
      <UI.Field htmlFor="g-err" label="Con error" error="Introduce un correo válido"><UI.Input id="g-err" defaultValue="x" /></UI.Field>
      <UI.Field htmlFor="g-req" label="Obligatorio" required><UI.Input id="g-req" /></UI.Field>
    </Stack>
  ) },
  { group: 'Formularios', name: 'Input', render: () => (
    <Stack>
      <UI.Input aria-label="Normal" placeholder="Normal" />
      <UI.Input aria-label="Con icono" placeholder="Con icono" leadingIcon={<Search {...ICON} />} />
      <UI.Input aria-label="Inválido" defaultValue="valor" invalid />
      <UI.Input aria-label="Deshabilitado" placeholder="Deshabilitado" disabled />
    </Stack>
  ) },
  { group: 'Formularios', name: 'PasswordInput', render: () => <Stack><UI.PasswordInput aria-label="Contraseña" defaultValue="secreto-123" showLabel="Mostrar contraseña" hideLabel="Ocultar contraseña" /></Stack> },
  { group: 'Formularios', name: 'Textarea', render: () => <Stack><UI.Textarea aria-label="Comentario" placeholder="Escribe un comentario" /><UI.Textarea aria-label="Con error" defaultValue="Texto" invalid /></Stack> },
  { group: 'Formularios', name: 'Select', render: () => <SelectDemo /> },
  { group: 'Formularios', name: 'Checkbox', render: () => <CheckboxDemo /> },
  { group: 'Formularios', name: 'Switch', render: () => <SwitchDemo /> },
  { group: 'Formularios', name: 'InlineEditableText', render: () => <InlineEditDemo /> },
  { group: 'Formularios', name: 'RadioGroup', render: () => <RadioDemo /> },
  { group: 'Formularios', name: 'CopyField', render: () => (
    <Stack><UI.CopyField label="URL del webhook" value="https://api.aulasvirtuales.cloud/api/webhooks/bunny-stream" copyLabel="Copiar" copiedLabel="Copiado" /></Stack>
  ) },
  { group: 'Formularios', name: 'ColorField', render: () => <ColorDemo /> },
  { group: 'Formularios', name: 'FormMessage', render: () => (
    <Stack>
      <UI.FormMessage>Mensaje informativo</UI.FormMessage>
      <UI.FormMessage tone="success">Guardado correctamente</UI.FormMessage>
      <UI.FormMessage tone="error">Algo ha fallado</UI.FormMessage>
    </Stack>
  ) },
  { group: 'Formularios', name: 'InlineError', render: () => <UI.InlineError>No hay conexión con el servidor.</UI.InlineError> },

  { group: 'Datos', name: 'Badge', render: () => (
    <Row>
      {(['neutral', 'accent', 'success', 'info', 'warning', 'danger', 'xp'] as const).map((tone) => <UI.Badge key={tone} tone={tone}>{tone}</UI.Badge>)}
      <UI.Badge tone="success" dot>Activa</UI.Badge><UI.Badge tone="accent" size="sm">Pequeña</UI.Badge>
    </Row>
  ) },
  { group: 'Datos', name: 'Avatar', render: () => (
    <Row>
      <UI.Avatar name="Sofía Martín" size="sm" /><UI.Avatar name="Lucas Pérez" /><UI.Avatar name="Ana Ruiz" size="lg" /><UI.Avatar name="Marta Gil" size="xl" />
      <UI.Avatar name="Sin imagen válida" src="/no-existe.png" />
      <UI.AvatarGroup items={[{ name: 'Sofía Martín' }, { name: 'Lucas Pérez' }, { name: 'Ana Ruiz' }, { name: 'Marta Gil' }, { name: 'Iván Soto' }, { name: 'Eva Díaz' }]} max={4} />
    </Row>
  ) },
  { group: 'Datos', name: 'ProgressBar', render: () => (
    <Stack>
      {(['accent', 'success', 'xp', 'coral', 'info'] as const).map((tone, i) => <UI.ProgressBar key={tone} tone={tone} value={20 + i * 20} label={tone} showValue />)}
      <UI.ProgressBar value={0} label="Sin avance" showValue />
    </Stack>
  ) },
  { group: 'Datos', name: 'QuotaBar', render: () => (
    <Stack>
      <UI.QuotaBar label="Espacio de archivos" value={1.2} max={5} valueText="1,2 GB de 5 GB" statusText="Casi lleno" />
      <UI.QuotaBar label="Casi lleno" value={4.3} max={5} valueText="4,3 GB de 5 GB" statusText="Casi lleno" />
      <UI.QuotaBar label="Cuota alcanzada" value={5} max={5} valueText="5 GB de 5 GB" statusText="Cuota alcanzada" />
      <UI.QuotaBar label="Sin cuota asignada" value={0} max={0} valueText="0 GB de 0 GB" statusText="Sin espacio disponible" />
    </Stack>
  ) },
  { group: 'Datos', name: 'UploadRow', render: () => <UploadRowDemo /> },
  { group: 'Datos', name: 'SortableList', render: () => <SortableDemo /> },
  { group: 'Datos', name: 'Stat', render: () => (
    <div className="grid gap-6 sm:grid-cols-2">
      <UI.Stat label="Usuarios activos" value="1.248" delta="+4,2 % este mes" trend="up" icon={<BookOpen {...ICON} />} />
      <UI.Stat label="Tareas pendientes" value="37" delta="-3 esta semana" trend="down" tone="accent" />
      <UI.Stat label="Sin variación" value="12" delta="Igual que ayer" trend="flat" tone="success" />
      <UI.Stat label="Puntos" value="980" tone="xp" />
    </div>
  ) },
  { group: 'Datos', name: 'KeyValue', render: () => <UI.KeyValue columns={2} items={[{ label: 'Institución', value: 'Aurora Academy' }, { label: 'Dominio', value: 'aurora.example.edu' }, { label: 'Estado', value: <UI.Badge tone="success" dot>Activa</UI.Badge> }, { label: 'Creada', value: '12 de mayo de 2026' }]} /> },
  { group: 'Datos', name: 'Table', render: () => (
    <div className="grid gap-6">
      <UI.Table>
        <UI.TableHeader><UI.TableRow><UI.TableHead>Nombre</UI.TableHead><UI.TableHead>Estado</UI.TableHead></UI.TableRow></UI.TableHeader>
        <UI.TableBody>
          <UI.TableRow><UI.TableCell>Fila normal</UI.TableCell><UI.TableCell><UI.Badge tone="success">Activo</UI.Badge></UI.TableCell></UI.TableRow>
          <UI.TableRow interactive><UI.TableCell>Fila interactiva</UI.TableCell><UI.TableCell><UI.Badge tone="warning">Pendiente</UI.Badge></UI.TableCell></UI.TableRow>
          <UI.TableRow selected><UI.TableCell>Fila seleccionada</UI.TableCell><UI.TableCell><UI.Badge tone="danger">Suspendido</UI.Badge></UI.TableCell></UI.TableRow>
        </UI.TableBody>
      </UI.Table>
      <UI.Table>
        <UI.TableHeader><UI.TableRow><UI.TableHead>Nombre</UI.TableHead><UI.TableHead>Estado</UI.TableHead></UI.TableRow></UI.TableHeader>
        <UI.TableBody><UI.TableEmpty colSpan={2}>Aún no hay usuarios</UI.TableEmpty></UI.TableBody>
      </UI.Table>
    </div>
  ) },
  { group: 'Datos', name: 'Pagination', render: () => <PaginationDemo /> },
  { group: 'Datos', name: 'LoadMore', render: () => <UI.LoadMore hasNextPage isFetching={false} paused onLoadMore={() => undefined} label="Ver más" /> },
  { group: 'Datos', name: 'Skeleton', render: () => <Stack><UI.Skeleton variant="text" /><UI.Skeleton variant="text" className="w-2/3" /><UI.Skeleton /><UI.Skeleton variant="circle" /></Stack> },
  { group: 'Datos', name: 'Divider', render: () => <div className="grid gap-6"><UI.Divider /><div className="flex h-10 items-center gap-6"><span>Izquierda</span><UI.Divider orientation="vertical" /><span>Derecha</span></div></div> },

  { group: 'Superficies', name: 'Card', render: () => (
    <div className="grid gap-6 sm:grid-cols-2">
      <UI.Card>
        <UI.CardHeader><UI.CardTitle>Tarjeta</UI.CardTitle><UI.CardDescription>Con cabecera, contenido y pie.</UI.CardDescription></UI.CardHeader>
        <UI.CardContent>Contenido de la tarjeta.</UI.CardContent>
        <UI.CardFooter><UI.Button variant="ghost" size="sm">Cancelar</UI.Button><UI.Button size="sm">Guardar</UI.Button></UI.CardFooter>
      </UI.Card>
      <UI.Card interactive padding="lg"><UI.CardTitle>Interactiva</UI.CardTitle><UI.CardDescription>Se eleva al pasar el cursor.</UI.CardDescription></UI.Card>
    </div>
  ) },
  { group: 'Superficies', name: 'VideoFrame', render: () => <div className="max-w-md"><UI.VideoFrame src="https://video.invalid/embed" title="Reproductor de ejemplo" /></div> },
  { group: 'Superficies', name: 'ClickToLoad', render: () => <div className="max-w-md"><UI.ClickToLoad label="Cargar vídeo" title="Vídeo de ejemplo" meta="12 min" className="aspect-video w-full"><UI.VideoFrame src="https://video.invalid/embed" title="Reproductor de ejemplo" /></UI.ClickToLoad></div> },
  { group: 'Superficies', name: 'NativeVideo', render: () => <div className="max-w-md"><UI.NativeVideo src="https://video.invalid/clase.mp4" title="Vídeo de ejemplo" unsupportedLabel="Tu navegador no puede reproducir este vídeo." onExpired={() => {}} /></div> },
  { group: 'Superficies', name: 'Alert', render: () => (
    <Stack>
      {(['info', 'success', 'warning', 'danger'] as const).map((tone) => <UI.Alert key={tone} tone={tone} title={`Aviso ${tone}`}>Texto de apoyo del aviso.</UI.Alert>)}
      <UI.Alert tone="info" onDismiss={() => {}} action={<UI.Button size="sm" variant="secondary">Acción</UI.Button>}>Con acción y cierre.</UI.Alert>
    </Stack>
  ) },
  { group: 'Superficies', name: 'CollapsibleSection', render: () => (
    <div className="grid max-w-xl gap-5">
      <UI.CollapsibleSection title="Unidad 1 · Introducción" meta="3 elementos"><p className="text-sm text-fg-muted">Lecturas y vídeos de la semana.</p></UI.CollapsibleSection>
      <UI.CollapsibleSection title="Unidad 2 · Plegada" meta="Vacía" defaultOpen={false}><p className="text-sm text-fg-muted">Sin contenido.</p></UI.CollapsibleSection>
      <UI.CollapsibleSection title="Título muy largo que se reparte en varias líneas en lugar de recortarse con puntos suspensivos cuando no cabe en el ancho disponible" wrapTitle defaultOpen={false}><p className="text-sm text-fg-muted">Título sin recortar.</p></UI.CollapsibleSection>
      <UI.CollapsibleSection title="Unidad 3 · Con acciones" actions={<UI.Button size="sm" variant="secondary">Añadir</UI.Button>}><UI.Skeleton variant="text" /></UI.CollapsibleSection>
    </div>
  ) },
  { group: 'Superficies', name: 'EmptyState', render: () => (
    <div className="grid gap-6 sm:grid-cols-3">
      <UI.EmptyState title="Sin datos" description="Aún no hay nada que mostrar." action={<UI.Button size="sm">Crear</UI.Button>} />
      <UI.EmptyState illustration="search" title="Sin resultados" description="Prueba con otra búsqueda." />
      <UI.EmptyState illustration="success" title="Todo al día" />
    </div>
  ) },
  { group: 'Superficies', name: 'CourseCard', render: () => (
    <div className="grid gap-6 sm:grid-cols-2">
      <UI.CourseCard title="Álgebra lineal" meta="12 lecciones" tag="Matemáticas" cover="iris" progress={64} />
      <UI.CourseCard title="Historia moderna" meta="8 lecciones" tag="Historia" cover="sunset" progress={30} progressTone="xp" streak="3 días" />
      <UI.CourseCard title="Biología celular" meta="10 lecciones" tag="Ciencias" cover="leaf" progress={100} progressTone="success" />
      <UI.CourseCard title="Física básica" meta="9 lecciones" tag="Ciencias" cover="sky" />
      <UI.CourseCard title="Taller de escritura" meta="6 lecciones" tag="Lengua" cover="coral" progress={10} progressTone="coral" />
    </div>
  ) },
  { group: 'Superficies', name: 'Widget', render: () => <UI.Widget title="Próximas entregas" action={<UI.Link href="/">Ver todo</UI.Link>}><p className="text-sm text-fg-muted">Nada pendiente esta semana.</p></UI.Widget> },
  { group: 'Superficies', name: 'Hero', render: () => <UI.Hero eyebrow="Curso 2026" title="Buenos días, Sofía" subtitle="Tienes dos tareas para hoy." action={<UI.Button>Continuar</UI.Button>} /> },
  { group: 'Superficies', name: 'AIPanel', render: () => <AIPanelDemo /> },

  { group: 'Navegación', name: 'Tabs', render: () => (
    <UI.Tabs defaultValue="uno">
      <UI.TabsList><UI.TabsTrigger value="uno">Resumen</UI.TabsTrigger><UI.TabsTrigger value="dos">Actividad</UI.TabsTrigger><UI.TabsTrigger value="tres" disabled>Deshabilitada</UI.TabsTrigger></UI.TabsList>
      <UI.TabsContent value="uno">Contenido del resumen.</UI.TabsContent>
      <UI.TabsContent value="dos">Contenido de la actividad.</UI.TabsContent>
    </UI.Tabs>
  ) },
  { group: 'Navegación', name: 'Breadcrumbs', render: () => <UI.Breadcrumbs ariaLabel="Ruta de navegación" items={[{ label: 'Inicio', href: '/' }, { label: 'Administración', href: '/admin' }, { label: 'Usuarios' }]} /> },
  { group: 'Navegación', name: 'CommandPalette', render: () => <PaletteDemo /> },

  { group: 'Overlays', name: 'Dialog', render: () => (
    <UI.Dialog>
      <UI.DialogTrigger asChild><UI.Button variant="secondary">Abrir diálogo</UI.Button></UI.DialogTrigger>
      <UI.DialogContent title="Nuevo usuario" description="Rellena los datos básicos.">
        <UI.Field htmlFor="g-dialog" label="Nombre"><UI.Input id="g-dialog" /></UI.Field>
        <UI.DialogFooter><UI.DialogClose asChild><UI.Button variant="secondary">Cancelar</UI.Button></UI.DialogClose><UI.Button>Crear</UI.Button></UI.DialogFooter>
      </UI.DialogContent>
    </UI.Dialog>
  ) },
  { group: 'Overlays', name: 'AlertDialog', render: () => <AlertDialogDemo /> },
  { group: 'Overlays', name: 'Sheet', render: () => (
    <UI.Sheet>
      <UI.SheetTrigger asChild><UI.Button variant="secondary">Abrir panel</UI.Button></UI.SheetTrigger>
      <UI.SheetContent side="right" title="Filtros" closeLabel="Cerrar"><p className="px-8 text-sm text-fg-muted">Contenido del panel lateral.</p></UI.SheetContent>
    </UI.Sheet>
  ) },
  { group: 'Overlays', name: 'DropdownMenu', render: () => (
    <UI.DropdownMenu>
      <UI.DropdownMenuTrigger asChild><UI.Button variant="secondary">Acciones</UI.Button></UI.DropdownMenuTrigger>
      <UI.DropdownMenuContent>
        <UI.DropdownMenuLabel>Usuario</UI.DropdownMenuLabel>
        <UI.DropdownMenuItem>Editar</UI.DropdownMenuItem>
        <UI.DropdownMenuItem disabled>Duplicar</UI.DropdownMenuItem>
        <UI.DropdownMenuSub>
          <UI.DropdownMenuSubTrigger>Mover a</UI.DropdownMenuSubTrigger>
          <UI.DropdownMenuSubContent>
            <UI.DropdownMenuCheckboxItem checked>Recursos</UI.DropdownMenuCheckboxItem>
            <UI.DropdownMenuCheckboxItem checked={false}>Actividades</UI.DropdownMenuCheckboxItem>
          </UI.DropdownMenuSubContent>
        </UI.DropdownMenuSub>
        <UI.DropdownMenuSeparator />
        <UI.DropdownMenuItem tone="danger"><Trash2 {...ICON} />Eliminar</UI.DropdownMenuItem>
      </UI.DropdownMenuContent>
    </UI.DropdownMenu>
  ) },
  { group: 'Overlays', name: 'Popover', render: () => (
    <UI.Popover>
      <UI.PopoverTrigger asChild><UI.Button variant="secondary">Ver detalle</UI.Button></UI.PopoverTrigger>
      <UI.PopoverContent><p className="text-sm text-fg-default">Contenido flotante con información adicional.</p></UI.PopoverContent>
    </UI.Popover>
  ) },
  { group: 'Overlays', name: 'Tooltip', render: () => <UI.Tooltip content="Texto de ayuda"><UI.Button variant="ghost">Pasa el cursor</UI.Button></UI.Tooltip> },
  { group: 'Overlays', name: 'Toast', render: () => <ToastDemo /> },
];
