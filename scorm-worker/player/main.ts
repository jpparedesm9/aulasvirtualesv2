import { startBridge } from './bridge';

// Punto de entrada de la contenedora (`pnpm build:player` lo empaqueta en generated/player.html).
startBridge({
  window,
  parent: window.parent,
  post: (message, origin) => window.parent.postMessage(message, origin),
  fetch: (url, init) => window.fetch(url, init),
});
