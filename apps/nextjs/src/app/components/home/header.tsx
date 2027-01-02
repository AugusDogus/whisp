"use client";

import React from "react";

import Link from "next/link";

import { Menu, X } from "lucide-react";

import { cn } from "@acme/ui";

import { Discord, GitHub, Logo } from "~/app/components/icons";
import { URLS } from "~/lib/urls";

const navLinks = [
  { label: "How it works", href: "/#how-it-works" },
  { label: "Security", href: "/#security" },
  { label: "Canary", href: "/canary" },
] as const;

const socialLinks = [
  { label: "GitHub", href: URLS.GITHUB, icon: GitHub },
  { label: "Discord", href: URLS.DISCORD, icon: Discord },
] as const;

export default function Header() {
  const [menuOpen, setMenuOpen] = React.useState(false);

  return (
    <header className="fixed inset-x-0 top-0 z-20 border-b border-border/80 bg-background/95 pt-[env(safe-area-inset-top)] backdrop-blur-sm">
      <nav
        aria-label="Primary"
        className="mx-auto flex h-16 max-w-5xl items-center justify-between px-6"
      >
        <Link
          href="/"
          aria-label="whisp home"
          className="inline-flex items-center gap-2.5 text-foreground transition-opacity duration-150 hover:opacity-80 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background"
        >
          <Logo className="size-6" />
          <span className="text-base font-semibold">whisp</span>
        </Link>

        <div className="hidden items-center gap-7 md:flex">
          {navLinks.map((item) => (
            <Link
              key={item.href}
              href={item.href}
              className="text-sm text-muted-foreground transition-colors duration-150 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background"
            >
              {item.label}
            </Link>
          ))}

          <div className="h-4 w-px bg-border" aria-hidden="true" />

          <div className="flex items-center gap-4">
            {socialLinks.map((item) => (
              <a
                key={item.label}
                href={item.href}
                target="_blank"
                rel="noopener noreferrer"
                aria-label={item.label}
                className="text-muted-foreground transition-colors duration-150 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background"
              >
                <item.icon className="size-4" />
              </a>
            ))}
          </div>
        </div>

        <button
          type="button"
          onClick={() => setMenuOpen((prev) => !prev)}
          aria-label={menuOpen ? "Close menu" : "Open menu"}
          aria-expanded={menuOpen}
          className="inline-flex size-9 items-center justify-center rounded-md text-foreground transition-transform duration-150 ease-out focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring active:scale-95 md:hidden"
        >
          {menuOpen ? <X className="size-5" /> : <Menu className="size-5" />}
        </button>
      </nav>

      <div
        className={cn(
          "border-t border-border bg-background px-6 py-4 md:hidden",
          menuOpen ? "block" : "hidden",
        )}
      >
        <div className="flex flex-col gap-4">
          {navLinks.map((item) => (
            <Link
              key={item.href}
              href={item.href}
              onClick={() => setMenuOpen(false)}
              className="text-sm text-foreground"
            >
              {item.label}
            </Link>
          ))}
          <div className="flex items-center gap-5 border-t border-border pt-4">
            {socialLinks.map((item) => (
              <a
                key={item.label}
                href={item.href}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-2 text-sm text-muted-foreground"
              >
                <item.icon className="size-4" />
                <span>{item.label}</span>
              </a>
            ))}
          </div>
        </div>
      </div>
    </header>
  );
}
