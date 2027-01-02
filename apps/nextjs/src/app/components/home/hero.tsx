import Image from "next/image";
import Link from "next/link";

import Footer from "~/app/components/home/footer";
import Header from "~/app/components/home/header";
import { Apple, GooglePlay } from "~/app/components/icons";
import { URLS } from "~/lib/urls";

const features = [
  {
    title: "Disappears after viewing",
    body: "Encrypted photos and videos are deleted from our servers the moment every recipient views them, or after 90 days if left unread. No cloud backups, no feed, and no ads.",
  },
  {
    title: "One replay, two minutes",
    body: "Accidentally double-tapped? Hold a friend's row within two minutes of opening to replay a direct whisp once. The sender gets notified, the on-device encrypted cache clears right after, and senders can disable replays anytime.",
  },
  {
    title: "Private groups and streaks",
    body: "Send photos, videos, captions, and 7TV emotes one-on-one or in close friend groups. Track streaks and 90-day send and open history without storing the media itself.",
  },
  {
    title: "Native on iOS and Android",
    body: "Built with SwiftUI on iOS and Jetpack Compose on Android, sharing one open-source Rust encryption core. Fast camera startup, smooth video playback, and system dark mode out of the box.",
  },
] as const;

const securitySpecs = [
  { label: "Messaging protocol", value: "MLS (RFC 9420)" },
  { label: "Key exchange", value: "ML-KEM-1024 + X25519 (post-quantum)" },
  { label: "Group signatures", value: "ML-DSA-87 / Ed25519" },
  { label: "Attachment crypto", value: "Streaming age (ML-KEM-768 + X25519)" },
  { label: "Transport", value: "TLS 1.3 (X25519MLKEM768)" },
  { label: "Server media retention", value: "Deleted immediately after view" },
  { label: "Source code", value: "Public on GitHub" },
] as const;

function StoreButtons() {
  return (
    <div className="flex flex-wrap items-center gap-3">
      <a
        href={URLS.APP_STORE}
        target="_blank"
        rel="noopener noreferrer"
        className="inline-flex h-11 items-center gap-2.5 rounded-lg bg-primary px-5 text-sm font-medium text-primary-foreground transition-[transform,opacity] duration-150 ease-out hover:opacity-90 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background active:scale-[0.97]"
      >
        <Apple className="size-4" />
        <span>Download on App Store</span>
      </a>
      <a
        href={URLS.GOOGLE_PLAY}
        target="_blank"
        rel="noopener noreferrer"
        className="inline-flex h-11 items-center gap-2.5 rounded-lg border border-border bg-background px-5 text-sm font-medium text-foreground transition-[transform,background-color] duration-150 ease-out hover:bg-secondary focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background active:scale-[0.97]"
      >
        <GooglePlay className="size-4" />
        <span>Get it on Google Play</span>
      </a>
    </div>
  );
}

export default function Hero() {
  return (
    <div className="flex min-h-dvh flex-col bg-background text-foreground">
      <Header />

      <main className="flex-1 pt-28 sm:pt-36">
        <section className="mx-auto max-w-5xl px-6">
          <div className="max-w-2xl space-y-6">
            <h1 className="text-balance text-4xl font-semibold leading-[1.08] sm:text-5xl md:text-6xl">
              Ephemeral photos and video, built for close friends.
            </h1>
            <p className="max-w-xl text-pretty text-base leading-relaxed text-muted-foreground sm:text-lg">
              whisp encrypts every photo, video, and caption on your phone
              before upload. Once everyone views it, it disappears from our
              servers.
            </p>
            <div className="space-y-3 pt-1">
              <StoreButtons />
              <p className="text-pretty text-sm text-muted-foreground">
                Free, open source, and sign in with Discord. Also available on{" "}
                <a
                  href={URLS.TESTFLIGHT}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
                >
                  TestFlight
                </a>{" "}
                and{" "}
                <a
                  href={URLS.PLAY_BETA}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
                >
                  Google Play beta
                </a>
                .
              </p>
            </div>
          </div>

          <figure className="mt-14 sm:mt-16">
            <div className="rounded-2xl border border-border bg-secondary/50 p-3 sm:p-6 md:p-8">
              <Image
                src="/app-preview-light.webp"
                alt="whisp on iOS showing the Friends list, the photo editor with radial controls, and a user profile in light mode"
                width={1856}
                height={1310}
                priority
                sizes="(max-width: 1024px) 100vw, 960px"
                className="block h-auto w-full rounded-xl dark:hidden"
              />
              <Image
                src="/app-preview-dark.webp"
                alt="whisp on iOS showing the Friends list, the photo editor with radial controls, and a user profile in dark mode"
                width={1856}
                height={1310}
                priority
                sizes="(max-width: 1024px) 100vw, 960px"
                className="hidden h-auto w-full rounded-xl dark:block"
              />
            </div>
            <figcaption className="mt-3 text-sm text-muted-foreground">
              Friends inbox, camera review editor with captions and 7TV emotes,
              and profile with streaks and encryption recovery.
            </figcaption>
          </figure>
        </section>

        <section
          id="how-it-works"
          className="mx-auto mt-24 max-w-5xl scroll-mt-24 px-6 sm:mt-32"
        >
          <div className="border-t border-border pt-12">
            <h2 className="max-w-lg text-balance text-2xl font-semibold sm:text-3xl">
              Private by default, without getting in the way.
            </h2>

            <dl className="mt-10 divide-y divide-border border-t border-border">
              {features.map((feature) => (
                <div
                  key={feature.title}
                  className="grid gap-3 py-7 sm:grid-cols-12 sm:gap-8 sm:py-8"
                >
                  <dt className="text-base font-medium text-foreground sm:col-span-4">
                    {feature.title}
                  </dt>
                  <dd className="text-pretty text-sm leading-relaxed text-muted-foreground sm:col-span-8 sm:text-base">
                    {feature.body}
                  </dd>
                </div>
              ))}
            </dl>
          </div>
        </section>

        <section
          id="security"
          className="mx-auto mt-24 max-w-5xl scroll-mt-24 px-6 sm:mt-32"
        >
          <div className="grid gap-10 border-t border-border pt-12 lg:grid-cols-12 lg:gap-12">
            <div className="space-y-4 lg:col-span-5">
              <h2 className="text-balance text-2xl font-semibold sm:text-3xl">
                Post-quantum encryption you can inspect yourself.
              </h2>
              <p className="text-pretty text-sm leading-relaxed text-muted-foreground sm:text-base">
                whisp encrypts messages and media using post-quantum MLS and
                streaming age encryption before anything leaves your device. We
                do not hold your keys and cannot view, scan, or recover your
                photos or videos.
              </p>
              <div className="flex flex-wrap gap-x-6 gap-y-2 pt-2 text-sm">
                <a
                  href={URLS.GITHUB}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
                >
                  Read the source code
                </a>
                <Link
                  href="/canary"
                  className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
                >
                  Warrant canary
                </Link>
                <Link
                  href="/privacy"
                  className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
                >
                  Privacy policy
                </Link>
              </div>
            </div>

            <div className="lg:col-span-7">
              <dl className="divide-y divide-border rounded-xl border border-border bg-secondary/30 px-5">
                {securitySpecs.map((spec) => (
                  <div
                    key={spec.label}
                    className="flex flex-col justify-between gap-1 py-3.5 sm:flex-row sm:items-baseline sm:gap-4"
                  >
                    <dt className="text-sm text-muted-foreground">
                      {spec.label}
                    </dt>
                    <dd className="font-mono text-xs tabular-nums text-foreground sm:text-right sm:text-sm">
                      {spec.value}
                    </dd>
                  </div>
                ))}
              </dl>
            </div>
          </div>
        </section>

        <section className="mx-auto mt-24 max-w-5xl px-6 pb-24 sm:mt-32 sm:pb-28">
          <div className="flex flex-col items-start justify-between gap-6 border-t border-border pt-12 md:flex-row md:items-center">
            <div className="space-y-2">
              <h2 className="text-balance text-2xl font-semibold">
                Start sending whisps.
              </h2>
              <p className="text-pretty text-sm text-muted-foreground sm:text-base">
                Available for iPhone, iPad, and Android.
              </p>
            </div>
            <StoreButtons />
          </div>
        </section>
      </main>

      <Footer />
    </div>
  );
}
