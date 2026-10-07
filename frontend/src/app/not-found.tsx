export default function NotFound() {
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
      <img src="/brand/logo-mark.svg" alt="" width={40} height={40} />
      <h1 className="text-xl font-semibold text-fg-primary">No encontramos esta página</h1>
      <p className="text-fg-muted">Esta dirección no corresponde a ninguna institución o la página no existe.</p>
    </main>
  );
}
