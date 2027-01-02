import type { ReactNode } from 'react'

// Layout owns the document heading. Screens can supply contextual actions.
export function PageHeader({ title, children }: { title: string; children?: ReactNode }) {
  return children ? <div role="group" aria-label={title} className="flex flex-wrap items-center gap-3">{children}</div> : null
}
