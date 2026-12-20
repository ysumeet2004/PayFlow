export function Logo({ className = '' }: { className?: string }) {
  return (
    <span className={'inline-flex items-center gap-2 font-display text-lg tracking-tight text-ink ' + className}>
      <svg viewBox="0 0 32 32" className="h-6 w-6" aria-hidden>
        <rect width="32" height="32" fill="#1c1c1c" />
        <path d="M9 23V9h8a5 5 0 0 1 0 10h-8" fill="none" stroke="#a08672" strokeWidth="3" />
      </svg>
      PayFlow
    </span>
  )
}
