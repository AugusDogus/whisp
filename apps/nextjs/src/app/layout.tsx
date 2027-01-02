import type { Metadata, Viewport } from "next";
import { Geist, Geist_Mono } from "next/font/google";

import { cn } from "@acme/ui";
import { ThemeProvider } from "@acme/ui/theme";

import { env } from "~/env";
import "~/app/globals.css";

export const metadata: Metadata = {
  metadataBase: new URL(
    env.VERCEL_ENV === "production"
      ? "https://whisp.chat"
      : "http://localhost:3000",
  ),
  title: "whisp",
  description:
    "Share moments that vanish. Privacy-first photo and video messaging for your closest friends.",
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
      "Share moments that vanish. Privacy-first photo and video messaging for your closest friends.",
    url: "https://whisp.chat",
    siteName: "whisp",
    images: ["/hero.jpg"],
  },
  twitter: {
    card: "summary_large_image",
    images: ["/hero.jpg"],
    site: "@AugusDogus",
    creator: "@AugusDogus",
  },
};

export const viewport: Viewport = {
  themeColor: [
    { media: "(prefers-color-scheme: light)", color: "#ecebf0" },
    { media: "(prefers-color-scheme: dark)", color: "#0b0b0d" },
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
          "min-h-screen bg-background font-sans text-foreground antialiased",
          geistSans.variable,
          geistMono.variable,
        )}
      >
        <ThemeProvider attribute="class" defaultTheme="system" enableSystem>
          {props.children}
        </ThemeProvider>
      </body>
    </html>
  );
}
