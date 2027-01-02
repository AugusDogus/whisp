import Link from "next/link";

import {
  AppleIcon,
  Discord,
  GitHub,
  GooglePlayIcon,
  Logo,
  Twitter,
} from "~/app/components/icons";
import { URLS } from "~/lib/urls";

import { BurnStage } from "./burn-stage";
import { ThemeSwitch } from "./theme-switch";

const PRIVACY_FACTS = [
  "Post-quantum MLS encryption on every 1:1 and group thread",
  "View-once media deleted after opening, with one replay inside two minutes",
  "No session IP addresses or user-agent logs stored on our servers",
  "Open-source iOS, Android, and Rust core you can inspect on GitHub",
] as const;

function PhoneFrame({
  children,
  className = "",
}: {
  children: React.ReactNode;
  className?: string;
}) {
  return (
    <div
      className={`overflow-hidden bg-[#0B0B0D] shadow-[0_28px_60px_-24px_rgba(11,11,13,0.45),0_10px_24px_-12px_rgba(11,11,13,0.28)] ring-1 ring-black/10 dark:shadow-[0_32px_70px_-24px_rgba(0,0,0,0.75)] dark:ring-white/[0.12] ${className}`}
      style={{ borderRadius: "14% / 6.5%" }}
    >
      {children}
    </div>
  );
}

export function LaunchHome() {
  return (
    <div className="min-h-dvh bg-[var(--whisp-ground)] px-3 py-3 text-[var(--whisp-ink)] sm:px-4 sm:py-4">
      <div className="mx-auto flex w-full max-w-[1320px] flex-col gap-3">
        {/* Minimal top bar */}
        <header className="flex items-center justify-between px-2 py-1.5 sm:px-3">
          <Link
            href="/"
            className="inline-flex items-center gap-2.5 text-[var(--whisp-ink)] transition-opacity duration-150 hover:opacity-80 focus-visible:outline-2 focus-visible:outline-offset-4 focus-visible:outline-[var(--whisp-ink)]"
          >
            <Logo className="size-6" />
            <span className="text-base font-semibold">whisp</span>
          </Link>

          <nav
            aria-label="Primary"
            className="flex items-center gap-2 sm:gap-3"
          >
            <a
              href={URLS.GITHUB}
              target="_blank"
              rel="noopener noreferrer"
              className="inline-flex h-9 items-center gap-2 rounded-full px-3 text-sm text-[var(--whisp-ink-2)] transition-colors duration-150 hover:text-[var(--whisp-ink)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--whisp-ink)]"
            >
              <GitHub className="size-4" aria-hidden="true" />
              <span className="hidden sm:inline">GitHub</span>
            </a>
            <a
              href={URLS.DISCORD}
              target="_blank"
              rel="noopener noreferrer"
              className="inline-flex h-9 items-center gap-2 rounded-full px-3 text-sm text-[var(--whisp-ink-2)] transition-colors duration-150 hover:text-[var(--whisp-ink)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--whisp-ink)]"
            >
              <Discord className="size-4" aria-hidden="true" />
              <span className="hidden sm:inline">Discord</span>
            </a>
            <ThemeSwitch />
          </nav>
        </header>

        <main className="flex flex-col gap-3">
          {/* Hero: words pane + live burn-away stage */}
          <section
            aria-label="whisp"
            className="grid gap-3 lg:min-h-[640px] lg:grid-cols-[minmax(360px,0.92fr)_minmax(0,1.08fr)]"
          >
            <div className="flex flex-col justify-between gap-10 rounded-[18px] bg-[var(--whisp-pane)] p-7 ring-1 ring-inset ring-[var(--whisp-line)] sm:p-10 lg:p-12">
              <div className="my-auto flex flex-col gap-6 py-2">
                <h1 className="max-w-[14ch] text-balance text-4xl font-medium leading-[1.06] sm:text-5xl">
                  Ephemeral messaging that doesn&apos;t suck
                </h1>
                <p className="max-w-[38ch] text-pretty text-base leading-relaxed text-[var(--whisp-ink-2)] sm:text-[17px]">
                  Share moments that vanish. Privacy-first photo and video
                  messaging for your closest friends.
                </p>

                <div className="flex flex-wrap items-center gap-2.5 pt-2">
                  <a
                    href={URLS.APP_STORE}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex h-11 items-center gap-2.5 rounded-full bg-[var(--whisp-btn)] px-5 text-sm font-medium text-[var(--whisp-on-btn)] transition-[opacity,transform] duration-150 ease-out hover:opacity-90 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--whisp-ink)] active:scale-[0.97]"
                  >
                    <AppleIcon className="size-4" />
                    Download on iOS
                  </a>
                  <a
                    href={URLS.GOOGLE_PLAY}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex h-11 items-center gap-2.5 rounded-full bg-[var(--whisp-soft)] px-5 text-sm font-medium text-[var(--whisp-ink)] transition-[background-color,transform] duration-150 ease-out hover:bg-[var(--whisp-soft-hover)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--whisp-ink)] active:scale-[0.97]"
                  >
                    <GooglePlayIcon className="size-4" />
                    Get it on Android
                  </a>
                </div>
              </div>

              <div className="flex flex-wrap gap-x-5 gap-y-1 font-mono text-xs text-[var(--whisp-ink-3)]">
                <span>iOS 26</span>
                <span>Android</span>
                <span>Open source</span>
              </div>
            </div>

            <div className="relative overflow-hidden rounded-[18px] bg-[#101014] ring-1 ring-inset ring-white/[0.08]">
              <BurnStage />
            </div>
          </section>

          {/* Chapter 1: Native on iPhone and Android */}
          <section
            aria-labelledby="native-heading"
            className="grid gap-3 lg:grid-cols-[minmax(0,1.45fr)_minmax(320px,1fr)]"
          >
            <div className="flex items-center justify-center rounded-[18px] bg-[var(--whisp-stage)] p-7 ring-1 ring-inset ring-[var(--whisp-line)] sm:p-10 lg:p-12">
              <div className="grid w-full max-w-[560px] grid-cols-2 items-end gap-4 sm:gap-7">
                <figure className="flex flex-col items-center gap-3">
                  <PhoneFrame className="aspect-[606/1310] w-full">
                    <img
                      src="/showcase/ios-friends-dark.webp"
                      alt="whisp Friends screen on iOS 26 in dark mode"
                      width={606}
                      height={1310}
                      loading="lazy"
                      className="hidden h-full w-full object-cover dark:block"
                    />
                    <img
                      src="/showcase/ios-friends-light.webp"
                      alt="whisp Friends screen on iOS 26 in light mode"
                      width={606}
                      height={1310}
                      loading="lazy"
                      className="block h-full w-full object-cover dark:hidden"
                    />
                  </PhoneFrame>
                  <figcaption className="font-mono text-xs text-[var(--whisp-ink-3)]">
                    iOS
                  </figcaption>
                </figure>

                <figure className="flex flex-col items-center gap-3">
                  <PhoneFrame className="aspect-[606/1314] w-full">
                    <img
                      src="/showcase/android-history-dark.webp"
                      alt="whisp receipt history screen on Android in dark mode"
                      width={606}
                      height={1314}
                      loading="lazy"
                      className="hidden h-full w-full object-cover dark:block"
                    />
                    <img
                      src="/showcase/android-history-light.webp"
                      alt="whisp receipt history screen on Android in light mode"
                      width={606}
                      height={1314}
                      loading="lazy"
                      className="block h-full w-full object-cover dark:hidden"
                    />
                  </PhoneFrame>
                  <figcaption className="font-mono text-xs text-[var(--whisp-ink-3)]">
                    Android
                  </figcaption>
                </figure>
              </div>
            </div>

            <div className="flex flex-col justify-center gap-5 rounded-[18px] bg-[var(--whisp-pane)] p-7 ring-1 ring-inset ring-[var(--whisp-line)] sm:p-10 lg:p-12">
              <div className="max-w-[32ch] text-pretty text-xl font-medium leading-[1.35]">
                <h2 id="native-heading" className="inline">
                  Built native for both phones.
                </h2>{" "}
                <p className="inline font-normal text-[var(--whisp-ink-3)]">
                  SwiftUI and Liquid Glass on iPhone. Jetpack Compose and
                  Material 3 Expressive on Android.
                </p>
              </div>
              <p className="max-w-[44ch] text-pretty text-[15px] leading-relaxed text-[var(--whisp-ink-2)]">
                Both apps share a calm monochrome palette that picks up your
                personal accent color from Discord. Photos show up red, videos
                show up purple, and every whisp opens straight from your Friends
                list.
              </p>
            </div>
          </section>

          {/* Chapter 2: Camera markup + Friends & groups */}
          <section className="grid gap-3 md:grid-cols-2">
            <article className="flex flex-col justify-between gap-7 rounded-[18px] bg-[var(--whisp-pane)] p-7 ring-1 ring-inset ring-[var(--whisp-line)] sm:p-10">
              <div className="max-w-[34ch] text-pretty text-[19px] font-medium leading-[1.35]">
                <h2 className="inline">Snap, mark it up, send.</h2>{" "}
                <p className="inline font-normal text-[var(--whisp-ink-3)]">
                  Add a caption, draw over a shot, or drop a 7TV emote from the
                  thumb dock before it goes out.
                </p>
              </div>
              <div className="flex justify-center rounded-2xl bg-[var(--whisp-stage)] px-6 py-7 sm:py-9">
                <PhoneFrame className="aspect-[606/1310] w-full max-w-[260px]">
                  <img
                    src="/showcase/ios-editor-dark.webp"
                    alt="whisp photo review screen with curved Liquid Glass editor dock in dark mode"
                    width={606}
                    height={1310}
                    loading="lazy"
                    className="hidden h-full w-full object-cover dark:block"
                  />
                  <img
                    src="/showcase/ios-editor-light.webp"
                    alt="whisp photo review screen with curved Liquid Glass editor dock in light mode"
                    width={606}
                    height={1310}
                    loading="lazy"
                    className="block h-full w-full object-cover dark:hidden"
                  />
                </PhoneFrame>
              </div>
            </article>

            <article className="flex flex-col justify-between gap-7 rounded-[18px] bg-[var(--whisp-pane)] p-7 ring-1 ring-inset ring-[var(--whisp-line)] sm:p-10">
              <div className="max-w-[34ch] text-pretty text-[19px] font-medium leading-[1.35]">
                <h2 className="inline">One friend or the whole group.</h2>{" "}
                <p className="inline font-normal text-[var(--whisp-ink-3)]">
                  Send to a handful of friends or a group thread at once, keep
                  streaks going, and see when someone opens or replays it.
                </p>
              </div>
              <div className="flex justify-center rounded-2xl bg-[#101014] px-6 py-7 sm:py-9">
                <PhoneFrame className="aspect-[606/1316] w-full max-w-[260px]">
                  <img
                    src="/showcase/ios-send-dark.webp"
                    alt="whisp Send To sheet showing recent friends and groups"
                    width={606}
                    height={1316}
                    loading="lazy"
                    className="h-full w-full object-cover"
                  />
                </PhoneFrame>
              </div>
            </article>
          </section>

          {/* Chapter 3: Privacy stated plainly */}
          <section
            aria-labelledby="privacy-heading"
            className="grid items-center gap-8 rounded-[18px] bg-[#111115] p-7 text-[#EFEFF3] ring-1 ring-inset ring-white/[0.08] sm:p-10 lg:grid-cols-[minmax(0,1fr)_minmax(0,1.05fr)] lg:gap-14 lg:p-14"
          >
            <div className="flex flex-col gap-5">
              <div className="max-w-[32ch] text-pretty text-xl font-medium leading-[1.35]">
                <h2 id="privacy-heading" className="inline">
                  Private before it leaves your phone.
                </h2>{" "}
                <p className="inline font-normal text-[#9696A2]">
                  Every photo and video is end-to-end encrypted in Rust before
                  upload.
                </p>
              </div>
              <p className="max-w-[46ch] text-pretty text-[15px] leading-relaxed text-[#B2B2BC]">
                whisp has no algorithmic feed, no ads, and no cloud photo
                history. Once everyone opens a whisp, the encrypted media is
                removed from our servers.
              </p>
              <div className="flex flex-wrap gap-x-6 gap-y-2 pt-1 text-sm">
                <a
                  href={URLS.GITHUB}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="text-[#EFEFF3] underline decoration-white/30 underline-offset-4 transition-colors duration-150 hover:decoration-white"
                >
                  Read the source on GitHub
                </a>
                <Link
                  href="/privacy"
                  className="text-[#B2B2BC] underline decoration-white/25 underline-offset-4 transition-colors duration-150 hover:text-[#EFEFF3] hover:decoration-white"
                >
                  Read the privacy policy
                </Link>
              </div>
            </div>

            <ul className="divide-y divide-white/10 border-y border-white/10 text-[15px] text-[#C8C8D2]">
              {PRIVACY_FACTS.map((fact) => (
                <li key={fact} className="py-3.5 leading-snug">
                  {fact}
                </li>
              ))}
            </ul>
          </section>

          {/* Closing download band */}
          <section
            aria-labelledby="get-heading"
            className="flex flex-col justify-between gap-6 rounded-[18px] bg-[var(--whisp-pane)] p-7 ring-1 ring-inset ring-[var(--whisp-line)] sm:flex-row sm:items-center sm:p-10 lg:px-12"
          >
            <div className="max-w-[34ch] text-pretty text-xl font-medium leading-[1.35]">
              <h2 id="get-heading" className="inline">
                Ready when your friends are.
              </h2>{" "}
              <p className="inline font-normal text-[var(--whisp-ink-3)]">
                Free on iPhone and Android. Sign in with Discord.
              </p>
            </div>

            <div className="flex flex-wrap items-center gap-2.5">
              <a
                href={URLS.APP_STORE}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex h-11 items-center gap-2.5 rounded-full bg-[var(--whisp-btn)] px-5 text-sm font-medium text-[var(--whisp-on-btn)] transition-[opacity,transform] duration-150 ease-out hover:opacity-90 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--whisp-ink)] active:scale-[0.97]"
              >
                <AppleIcon className="size-4" />
                iOS
              </a>
              <a
                href={URLS.GOOGLE_PLAY}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex h-11 items-center gap-2.5 rounded-full bg-[var(--whisp-soft)] px-5 text-sm font-medium text-[var(--whisp-ink)] transition-[background-color,transform] duration-150 ease-out hover:bg-[var(--whisp-soft-hover)] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--whisp-ink)] active:scale-[0.97]"
              >
                <GooglePlayIcon className="size-4" />
                Android
              </a>
            </div>
          </section>
        </main>

        {/* Quiet footer */}
        <footer className="flex flex-wrap items-center justify-between gap-4 px-2 py-4 text-xs text-[var(--whisp-ink-3)] sm:px-3 sm:text-sm">
          <div className="flex items-center gap-2">
            <Logo className="size-5" />
            <span>
              whisp by{" "}
              <a
                href={URLS.WHISP_LABS}
                target="_blank"
                rel="noopener noreferrer"
                className="underline underline-offset-4 transition-colors duration-150 hover:text-[var(--whisp-ink)]"
              >
                whisp labs LLC
              </a>
            </span>
          </div>

          <nav
            aria-label="Footer"
            className="flex flex-wrap items-center gap-5"
          >
            <Link
              href="/privacy"
              className="transition-colors duration-150 hover:text-[var(--whisp-ink)]"
            >
              Privacy
            </Link>
            <Link
              href="/terms"
              className="transition-colors duration-150 hover:text-[var(--whisp-ink)]"
            >
              Terms
            </Link>
            <a
              href={URLS.GITHUB}
              target="_blank"
              rel="noopener noreferrer"
              className="transition-colors duration-150 hover:text-[var(--whisp-ink)]"
            >
              GitHub
            </a>
            <a
              href={URLS.DISCORD}
              target="_blank"
              rel="noopener noreferrer"
              className="transition-colors duration-150 hover:text-[var(--whisp-ink)]"
            >
              Discord
            </a>
            <a
              href={URLS.TWITTER}
              target="_blank"
              rel="noopener noreferrer"
              aria-label="Twitter"
              className="inline-flex items-center transition-colors duration-150 hover:text-[var(--whisp-ink)]"
            >
              <Twitter className="size-3.5" aria-hidden="true" />
            </a>
          </nav>
        </footer>
      </div>
    </div>
  );
}
