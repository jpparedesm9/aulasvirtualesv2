export default function UnavailablePage() {
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
      <img src="/brand/logo-mark.svg" alt="" width={40} height={40} />
      <h1 className="text-xl font-semibold text-fg-primary">Esta institución no está disponible</h1>
      <p className="text-fg-muted">La cuenta está pendiente de activación o suspendida. Si eres el administrador, revisa tu correo.</p>
    </main>
  );
}
