export function openQaToolsPanel() {
  const panel = document.getElementById('qa-tools-panel');
  if (panel) {
    panel.setAttribute('open', '');
  }
}

let qaLayoutSettled = false;
let qaLayoutSettledPromise = null;

// Resolves once the QA panel stops moving (500ms without a change, at most 5s).
// On a cold iOS simulator the first layout runs before the safe-area insets arrive, and the page
// then shifts down by the top inset (about 60pt on an iPhone 17 Pro). Maestro reads the screen as
// soon as "Maestro Ready" shows, so announcing ready before that shift made it tap the button one
// row above its target (Run Visual Regression instead of Run Deep Link Prevented).
export function whenQaLayoutSettled() {
  if (qaLayoutSettled) {
    return Promise.resolve();
  }
  if (!qaLayoutSettledPromise) {
    qaLayoutSettledPromise = new Promise((resolve) => {
      const quietMs = 500;
      const maxMs = 5000;
      const startedAt = Date.now();
      let lastLayout = null;
      let stableSince = startedAt;
      const check = () => {
        const controls = document.getElementById('maestro-controls');
        const rect = controls ? controls.getBoundingClientRect() : null;
        const layout = rect
          ? `${Math.round(rect.top)}:${Math.round(rect.left)}:${Math.round(rect.width)}:${window.innerHeight}`
          : 'missing';
        const now = Date.now();
        if (layout !== lastLayout) {
          lastLayout = layout;
          stableSince = now;
        }
        if (now - stableSince >= quietMs || now - startedAt >= maxMs) {
          qaLayoutSettled = true;
          resolve();
          return;
        }
        setTimeout(check, 50);
      };
      check();
    });
  }
  return qaLayoutSettledPromise;
}

// Show "Maestro Ready" only once the layout has settled, so Maestro never aims at stale bounds.
export function setMaestroReadyBanner(banner) {
  if (!banner) {
    return;
  }
  if (qaLayoutSettled) {
    banner.textContent = 'Maestro Ready';
    return;
  }
  const textWhenRequested = banner.textContent;
  whenQaLayoutSettled().then(() => {
    // Keep a state another harness wrote in the meantime (for example "Maestro Unavailable").
    if (banner.textContent === textWhenRequested) {
      banner.textContent = 'Maestro Ready';
    }
  });
}
