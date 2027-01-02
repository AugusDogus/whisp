import Link from "next/link";

import { Logo } from "~/app/components/icons";
import { URLS } from "~/lib/urls";

export default function Footer() {
  return (
    <footer className="w-full border-t border-border">
      <div className="mx-auto flex max-w-5xl flex-col items-start justify-between gap-6 px-6 py-10 sm:flex-row sm:items-center">
        <div className="flex items-center gap-2.5 text-foreground">
          <Logo className="size-5" />
          <span className="text-sm font-semibold">whisp</span>
        </div>

        <nav
          aria-label="Footer"
          className="flex flex-wrap items-center gap-x-6 gap-y-2 text-sm text-muted-foreground"
        >
          <Link
            href="/privacy"
            className="transition-colors duration-150 hover:text-foreground"
          >
            Privacy
          </Link>
          <Link
            href="/terms"
            className="transition-colors duration-150 hover:text-foreground"
          >
            Terms
          </Link>
          <Link
            href="/canary"
            className="transition-colors duration-150 hover:text-foreground"
          >
            Warrant canary
          </Link>
          <a
            href={URLS.GITHUB}
            target="_blank"
            rel="noopener noreferrer"
            className="transition-colors duration-150 hover:text-foreground"
          >
            GitHub
          </a>
          <a
            href={URLS.DISCORD}
            target="_blank"
            rel="noopener noreferrer"
            className="transition-colors duration-150 hover:text-foreground"
          >
            Discord
          </a>
          <a
            href={URLS.SUPPORT_EMAIL}
            className="transition-colors duration-150 hover:text-foreground"
          >
            support@whisp.chat
          </a>
        </nav>
      </div>
    </footer>
  );
}
