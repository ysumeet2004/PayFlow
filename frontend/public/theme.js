/*
  PayFlow theme: light or dark, shared by the landing page and the app.
  Load it plain (not deferred) in <head>, before any stylesheet that reads the palette, so the first
  frame already paints in the right theme. The visitor's choice is kept in localStorage; with no
  choice the system setting decides, and follows it while the page is open.
  Sets <html data-theme="light|dark">, and the tones the landing page's scripts read at load.
  window.payflowTheme = { get(), set(theme), toggle() }; a 'payflow-theme' event fires on change.
*/
(() => {
  const KEY = 'payflow-theme';
  const root = document.documentElement;
  const system = window.matchMedia('(prefers-color-scheme: light)');
  const stored = () => {
    try { const v = localStorage.getItem(KEY); return v === 'light' || v === 'dark' ? v : null; } catch { return null; }
  };
  const BAR = { light: '#fafaf9', dark: '#111111' };

  function apply(theme) {
    root.dataset.theme = theme;
    root.style.colorScheme = theme;
    // the landing page's system.js and backgrounds.js read these once at load; keep them in step
    if (root.dataset.tone) root.dataset.tone = theme;
    if (root.dataset.mode) root.dataset.mode = theme;
    let meta = document.querySelector('meta[name="theme-color"]');
    if (!meta) { meta = document.createElement('meta'); meta.name = 'theme-color'; document.head.appendChild(meta); }
    meta.content = BAR[theme];
    window.dispatchEvent(new CustomEvent('payflow-theme', { detail: theme }));
  }

  const get = () => root.dataset.theme === 'light' ? 'light' : 'dark';
  function set(theme) {
    try { localStorage.setItem(KEY, theme); } catch { /* private mode: the choice lasts this page only */ }
    apply(theme);
  }

  system.addEventListener('change', (e) => { if (!stored()) apply(e.matches ? 'light' : 'dark'); });
  window.addEventListener('storage', (e) => { if (e.key === KEY) apply(stored() ?? (system.matches ? 'light' : 'dark')); });

  window.payflowTheme = { get, set, toggle: () => set(get() === 'light' ? 'dark' : 'light') };
  apply(stored() ?? (system.matches ? 'light' : 'dark'));
})();
