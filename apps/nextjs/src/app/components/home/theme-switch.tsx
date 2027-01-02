"use client";

import { useEffect, useState } from "react";

import { Moon, Sun } from "lucide-react";
import { useTheme } from "next-themes";

import { cn } from "@acme/ui";

export function ThemeSwitch({ className }: { className?: string }) {
  const { resolvedTheme, setTheme } = useTheme();
  const [mounted, setMounted] = useState(false);

  useEffect(() => {
    setMounted(true);
  }, []);

  const isDark = mounted && resolvedTheme === "dark";

  return (
    <button
      type="button"
      onClick={() => setTheme(isDark ? "light" : "dark")}
      aria-label={isDark ? "Switch to light mode" : "Switch to dark mode"}
      className={cn(
        "inline-flex size-9 items-center justify-center rounded-full border border-[var(--whisp-line)] bg-[var(--whisp-pane)] text-[var(--whisp-ink-2)] transition-transform duration-150 ease-out hover:text-[var(--whisp-ink)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--whisp-ink)] active:scale-[0.96]",
        className,
      )}
    >
      <Sun
        className="hidden size-4 dark:block"
        strokeWidth={1.75}
        aria-hidden="true"
      />
      <Moon
        className="block size-4 dark:hidden"
        strokeWidth={1.75}
        aria-hidden="true"
      />
    </button>
  );
}
