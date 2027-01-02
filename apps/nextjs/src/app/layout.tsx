import type { Metadata, Viewport } from "next";
import { Geist, Geist_Mono } from "next/font/google";

import { cn } from "@acme/ui";
import { ThemeProvider, ThemeToggle } from "@acme/ui/theme";

import { env } from "~/env";
import "~/app/globals.css";

export const metadata: Metadata = {
  metadataBase: new URL(
    env.VERCEL_ENV === "production"
      ? "https://whisp.chat"
      : "http://localhost:3000",
  ),
  title: "whisp: ephemeral photo and video messaging",
  description:
    "Post-quantum end-to-end encrypted photos and videos that disappear after viewing. Native for iOS and Android.",
  icons: [
    {
      media: "(prefers-color-scheme: light)",
      url: "/icon-dark.png",
    },
    {
      media: "(prefers-color-scheme: dark)",
      url: "/icon-light.png",
    },
  ],
  openGraph: {
    title: "whisp",
    description:
      "Post-quantum end-to-end encrypted photos and videos that disappear after viewing.",
    url: "https://whisp.chat",
    siteName: "whisp",
    images: ["/app-preview-dark.webp"],
  },
  twitter: {
    card: "summary_large_image",
    images: ["/app-preview-dark.webp"],
    site: "@AugusDogus",
    creator: "@AugusDogus",
  },
};

export const viewport: Viewport = {
  themeColor: [
    { media: "(prefers-color-scheme: light)", color: "white" },
    { media: "(prefers-color-scheme: dark)", color: "black" },
  ],
};

const geistSans = Geist({
  subsets: ["latin"],
  variable: "--font-geist-sans",
});
const geistMono = Geist_Mono({
  subsets: ["latin"],
  variable: "--font-geist-mono",
});

export default function RootLayout(props: { children: React.ReactNode }) {
  return (
    <html lang="en" suppressHydrationWarning>
      <body
        className={cn(
          "min-h-dvh bg-background font-sans text-foreground antialiased",
          geistSans.variable,
          geistMono.variable,
        )}
      >
        <ThemeProvider attribute="class" defaultTheme="system" enableSystem>
          {props.children}
          <div className="fixed bottom-[max(1rem,env(safe-area-inset-bottom))] right-[max(1rem,env(safe-area-inset-right))] z-50">
            <ThemeToggle />
          </div>
        </ThemeProvider>
      </body>
    </html>
  );
}
