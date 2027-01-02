import type { Metadata } from "next";
import Link from "next/link";

import Footer from "~/app/components/home/footer";
import Header from "~/app/components/home/header";
import { CanaryDocument } from "~/lib/canary";
import { URLS } from "~/lib/urls";

export const metadata: Metadata = {
  title: "Warrant canary | whisp",
  description:
    "PGP-signed warrant canary and transparency statements for whisp.",
};

export const dynamic = "force-dynamic";

function StatusLabel({ doc }: { doc: CanaryDocument }) {
  if (doc.status === "pending_signature") {
    return (
      <span className="inline-flex items-center gap-2 rounded-full border border-border bg-secondary px-3 py-1 text-xs font-medium text-foreground">
        <span className="size-2 rounded-full bg-amber-500" aria-hidden="true" />
        Awaiting initial PGP signature
      </span>
    );
  }

  if (doc.expired) {
    return (
      <span className="inline-flex items-center gap-2 rounded-full border border-destructive/40 bg-destructive/10 px-3 py-1 text-xs font-medium text-destructive">
        <span
          className="size-2 rounded-full bg-destructive"
          aria-hidden="true"
        />
        Canary expired
      </span>
    );
  }

  return (
    <span className="inline-flex items-center gap-2 rounded-full border border-border bg-secondary px-3 py-1 text-xs font-medium text-foreground">
      <span className="size-2 rounded-full bg-emerald-500" aria-hidden="true" />
      PGP signed and current
    </span>
  );
}

export default function CanaryPage() {
  const doc = CanaryDocument.load();

  return (
    <div className="flex min-h-dvh flex-col bg-background text-foreground">
      <Header />

      <main className="flex-1 pb-24 pt-28 sm:pt-36">
        <div className="mx-auto max-w-4xl px-6">
          <div className="space-y-4">
            <StatusLabel doc={doc} />
            <h1 className="text-balance text-3xl font-semibold sm:text-4xl">
              whisp warrant canary
            </h1>
            <p className="max-w-2xl text-pretty text-base leading-relaxed text-muted-foreground">
              A warrant canary is a regularly re-signed statement confirming
              that whisp has not received secret surveillance orders, gag
              orders, or demands to weaken its encryption. Each update includes
              a recent Bitcoin block hash to prove it was not pre-signed.
            </p>
          </div>

          <div className="mt-8 flex flex-wrap gap-x-6 gap-y-2 text-sm">
            <a
              href="/canary.asc.txt"
              className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
            >
              Raw canary.asc.txt
            </a>
            <a
              href="/pgp.asc"
              className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
            >
              PGP public key (pgp.asc)
            </a>
            <a
              href={URLS.GITHUB_CANARY_HISTORY}
              target="_blank"
              rel="noopener noreferrer"
              className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
            >
              Git commit history
            </a>
            <Link
              href="/privacy"
              className="text-foreground underline decoration-border underline-offset-4 transition-colors duration-150 hover:decoration-foreground"
            >
              Privacy policy
            </Link>
          </div>

          {doc.status === "signed" && (
            <dl className="mt-10 divide-y divide-border rounded-xl border border-border bg-secondary/30 px-5">
              {doc.publishedAt && (
                <div className="flex flex-col justify-between gap-1 py-3 sm:flex-row sm:items-baseline">
                  <dt className="text-sm text-muted-foreground">Published</dt>
                  <dd className="font-mono text-xs tabular-nums text-foreground sm:text-sm">
                    {doc.publishedAt}
                  </dd>
                </div>
              )}
              {doc.expiresAt && (
                <div className="flex flex-col justify-between gap-1 py-3 sm:flex-row sm:items-baseline">
                  <dt className="text-sm text-muted-foreground">Valid until</dt>
                  <dd className="font-mono text-xs tabular-nums text-foreground sm:text-sm">
                    {doc.expiresAt}
                  </dd>
                </div>
              )}
              {doc.bitcoinBlock && (
                <div className="flex flex-col justify-between gap-1 py-3 sm:flex-row sm:items-baseline">
                  <dt className="text-sm text-muted-foreground">
                    Bitcoin block proof
                  </dt>
                  <dd className="break-all font-mono text-xs tabular-nums text-foreground sm:text-right sm:text-sm">
                    {doc.bitcoinBlock}
                  </dd>
                </div>
              )}
              {doc.keyFingerprint && (
                <div className="flex flex-col justify-between gap-1 py-3 sm:flex-row sm:items-baseline">
                  <dt className="text-sm text-muted-foreground">
                    Signing key fingerprint
                  </dt>
                  <dd className="break-all font-mono text-xs tabular-nums text-foreground sm:text-right sm:text-sm">
                    {doc.keyFingerprint}
                  </dd>
                </div>
              )}
            </dl>
          )}

          <section className="mt-10">
            <h2 className="text-lg font-semibold">Current statement</h2>
            <pre className="mt-3 overflow-x-auto rounded-xl border border-border bg-secondary/40 p-5 font-mono text-xs leading-relaxed text-foreground sm:text-sm">
              {doc.raw}
            </pre>
          </section>

          <section className="mt-12 grid gap-8 border-t border-border pt-10 sm:grid-cols-2">
            <div className="space-y-3">
              <h2 className="text-base font-semibold">How to verify</h2>
              <p className="text-pretty text-sm leading-relaxed text-muted-foreground">
                Import whisp&apos;s public key once, then verify the raw
                clearsigned file with GnuPG. Compare the signature timestamp and
                Bitcoin block hash against public chain data.
              </p>
              <pre className="overflow-x-auto rounded-lg border border-border bg-secondary/40 p-4 font-mono text-xs leading-relaxed text-foreground">
                {`curl -fsSL https://whisp.chat/pgp.asc | gpg --import\ncurl -fsSL https://whisp.chat/canary.asc.txt | gpg --verify`}
              </pre>
            </div>

            <div className="space-y-3">
              <h2 className="text-base font-semibold">
                Schedule and limitations
              </h2>
              <p className="text-pretty text-sm leading-relaxed text-muted-foreground">
                whisp labs LLC re-signs this canary quarterly (January 1, April
                1, July 1, and October 1) with a 95-day validity window, using a
                hardware-backed OpenPGP signing subkey. Every signed update is
                committed to our public GitHub repository so changes remain
                auditable.
              </p>
              <p className="text-pretty text-sm leading-relaxed text-muted-foreground">
                Warrant canaries are a transparency signal, not a legal
                guarantee. Your primary protection is whisp&apos;s open-source
                post-quantum end-to-end encryption and immediate post-view media
                deletion, which prevent us from reading or turning over photos
                and videos even if compelled.
              </p>
            </div>
          </section>
        </div>
      </main>

      <Footer />
    </div>
  );
}
