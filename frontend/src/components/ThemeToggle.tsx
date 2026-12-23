import { useSyncExternalStore } from 'react'
import { Moon, Sun } from 'lucide-react'

type Theme = 'light' | 'dark'
declare global {
  interface Window {
    payflowTheme?: { get(): Theme; set(theme: Theme): void; toggle(): void }
  }
}

// public/theme.js owns the theme (it runs before the first paint); this only reads and flips it
const subscribe = (cb: () => void) => {
  window.addEventListener('payflow-theme', cb)
  return () => window.removeEventListener('payflow-theme', cb)
}
const current = (): Theme => (document.documentElement.dataset.theme === 'light' ? 'light' : 'dark')

export function ThemeToggle({ className = '' }: { className?: string }) {
  const theme = useSyncExternalStore(subscribe, current, () => 'dark' as Theme)
  const next: Theme = theme === 'light' ? 'dark' : 'light'
  return (
    <button
      type="button"
      className={'btn btn-ghost px-3 ' + className}
      aria-label={`Switch to ${next} mode`}
      title={`Switch to ${next} mode`}
      onClick={() => (window.payflowTheme ? window.payflowTheme.toggle() : (document.documentElement.dataset.theme = next))}
    >
      {theme === 'light' ? <Moon className="h-4 w-4" aria-hidden /> : <Sun className="h-4 w-4" aria-hidden />}
    </button>
  )
}
