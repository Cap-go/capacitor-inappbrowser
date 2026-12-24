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
// row above its target (Run Visual Regression instead of Run Deep Link Prevented). On iOS it also
// waits for a non-zero top inset (at most 15s), because on a starved CI VM the layout can hold
// still for 500ms before the inset arrives.
function safeAreaInsetTop() {
  const body = document.body;
  if (!body) {
    return 0;
  }
  const probe = document.createElement('div');
  probe.style.cssText =
    'position:fixed;top:0;left:0;width:0;height:0;visibility:hidden;padding-top:env(safe-area-inset-top, 0px)';
  body.appendChild(probe);
  const inset = Math.round(parseFloat(getComputedStyle(probe).paddingTop) || 0);
  probe.remove();
  return inset;
}

export function whenQaLayoutSettled() {
  if (qaLayoutSettled) {
    return Promise.resolve();
  }
  if (!qaLayoutSettledPromise) {
    qaLayoutSettledPromise = new Promise((resolve) => {
      const quietMs = 500;
      const maxMs = 5000;
      const iosMaxMs = 15000;
      const isIos = window.Capacitor?.getPlatform?.() === 'ios';
      const startedAt = Date.now();
      let lastLayout = null;
      let stableSince = startedAt;
      const check = () => {
        const controls = document.getElementById('maestro-controls');
        const rect = controls ? controls.getBoundingClientRect() : null;
        const layout = rect
          ? `${Math.round(rect.top)}:${Math.round(rect.left)}:${Math.round(rect.width)}:${window.innerHeight}`
          : 'missing';
        const insetTop = safeAreaInsetTop();
        const layoutWithInset = `${layout}:${insetTop}`;
        const now = Date.now();
        if (layoutWithInset !== lastLayout) {
          lastLayout = layoutWithInset;
          stableSince = now;
        }
        const waitingForInset = isIos && insetTop <= 0;
        const settled = !waitingForInset && now - stableSince >= quietMs;
        const capMs = isIos ? iosMaxMs : maxMs;
        if (settled || now - startedAt >= capMs) {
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
