"use client";

import { useCallback, useEffect, useRef, useState } from "react";

type WhispId = "miso" | "weekend" | "liv";

type BurnPhase =
  | { kind: "ready"; whispId: WhispId }
  | { kind: "burning"; whispId: WhispId }
  | { kind: "friends" };

interface WhispSpec {
  src: string;
  sender: string;
  alt: string;
}

const WHISPS: Record<WhispId, WhispSpec> = {
  miso: {
    src: "/showcase/ios-viewer-whisp.webp",
    sender: "miso",
    alt: "Viewing a photo whisp from miso on iPhone",
  },
  weekend: {
    src: "/showcase/ios-viewer-whisp-3.webp",
    sender: "weekend",
    alt: "Viewing a group photo whisp from weekend on iPhone",
  },
  liv: {
    src: "/showcase/ios-viewer-whisp-2.webp",
    sender: "liv",
    alt: "Viewing a photo whisp from liv on iPhone",
  },
};

const WHISP_IDS: readonly WhispId[] = ["miso", "weekend", "liv"];

interface FriendHitTarget {
  id: string;
  whispId: WhispId;
  label: string;
  className: string;
}

/**
 * Hit targets aligned to the real unread avatars and rows in
 * ios-friends-dark.webp / ios-friends-light.webp (606x1310).
 */
const FRIEND_TARGETS: readonly FriendHitTarget[] = [
  {
    id: "rail-miso",
    whispId: "miso",
    label: "Open whisp from miso",
    className: "left-[6.5%] top-[33%] h-[13%] w-[21.5%] rounded-2xl",
  },
  {
    id: "rail-weekend",
    whispId: "weekend",
    label: "Open group whisp from weekend",
    className: "left-[27.5%] top-[33%] h-[13%] w-[21.5%] rounded-2xl",
  },
  {
    id: "rail-liv",
    whispId: "liv",
    label: "Open whisp from liv",
    className: "left-[48.2%] top-[33%] h-[13%] w-[21.5%] rounded-2xl",
  },
  {
    id: "row-weekend",
    whispId: "weekend",
    label: "Open weekend group whisp",
    className: "left-[4.5%] top-[62.5%] h-[10%] w-[91%] rounded-2xl",
  },
  {
    id: "row-miso",
    whispId: "miso",
    label: "Open whisp from miso",
    className: "left-[4.5%] top-[86.5%] h-[7.5%] w-[91%] rounded-2xl",
  },
];

const BURN_DURATION_MS = 1180;
const FRONT_MAX_HEIGHT = 58;
const PAPER_LIFT_PX = 18;
const SPARK_COUNT = 22;

const FIRE_EMBER = "#F96A3E";
const FIRE_FLARE = "#FFB38A";
const FIRE_CHAR = "#2A0E04";

function hash2d(ix: number, iy: number): number {
  const s = Math.sin(ix * 127.1 + iy * 311.7) * 43758.5453123;
  return s - Math.floor(s);
}

function valueNoise(x: number, y: number): number {
  const ix = Math.floor(x);
  const iy = Math.floor(y);
  const fx = x - ix;
  const fy = y - iy;
  const ux = fx * fx * (3 - 2 * fx);
  const uy = fy * fy * (3 - 2 * fy);
  const a = hash2d(ix, iy);
  const b = hash2d(ix + 1, iy);
  const c = hash2d(ix, iy + 1);
  const d = hash2d(ix + 1, iy + 1);
  return a + (b - a) * ux + (c - a) * uy + (a - b - c + d) * ux * uy;
}

/**
 * Computes the single ragged burn front from BurnEffect.swift (3 octaves at
 * scales 70, 18, and 6, climbing from below the frame to above the top edge).
 */
function frontY(x: number, base: number, scale: number): number {
  const sx = x / scale;
  const sy = base / scale;
  const n0 = valueNoise(sx / 70, sy / 70);
  const n1 = valueNoise(sx / 18 + 31, sy / 18);
  const n2 = valueNoise(sx / 6 + 7, sy / 6);
  const relief = (40 * n0 + 14 * n1 + 4 * n2) * scale;
  return base - relief;
}

function traceFrontPath(
  ctx: CanvasRenderingContext2D,
  width: number,
  base: number,
  reach: number,
  scale: number,
  step: number,
) {
  ctx.beginPath();
  ctx.moveTo(0, 0);
  for (let x = 0; x <= width + step; x += step) {
    const cx = Math.min(x, width);
    ctx.lineTo(cx, frontY(cx, base, scale) + reach * scale);
  }
  ctx.lineTo(width, 0);
  ctx.closePath();
}

function renderBurnFrame(
  ctx: CanvasRenderingContext2D,
  image: HTMLImageElement,
  width: number,
  height: number,
  progress: number,
) {
  const scale = width / 390;
  const frontHeight = FRONT_MAX_HEIGHT * scale;
  const base = height + frontHeight - progress * (height + 2 * frontHeight);
  const lift = -PAPER_LIFT_PX * scale * progress;
  const step = Math.max(2, Math.round(2 * scale));

  ctx.clearRect(0, 0, width, height);

  if (progress <= 0) {
    ctx.drawImage(image, 0, 0, width, height);
    return;
  }

  if (progress >= 1) {
    return;
  }

  ctx.save();
  ctx.translate(0, lift);

  // Soft ember glow laid over the Friends screen beneath.
  ctx.save();
  ctx.filter = `blur(${(7 * scale).toFixed(1)}px)`;
  ctx.globalAlpha = 0.82;
  ctx.fillStyle = FIRE_EMBER;
  traceFrontPath(ctx, width, base, 26, scale, step);
  ctx.fill();
  ctx.restore();

  // Additive flare and white-hot leading edge.
  ctx.save();
  ctx.globalCompositeOperation = "lighter";
  ctx.filter = `blur(${(2.2 * scale).toFixed(1)}px)`;
  ctx.fillStyle = FIRE_FLARE;
  traceFrontPath(ctx, width, base, 10, scale, step);
  ctx.fill();

  ctx.filter = `blur(${(0.7 * scale).toFixed(1)}px)`;
  ctx.fillStyle = "#FFFFFF";
  traceFrontPath(ctx, width, base, 6, scale, step);
  ctx.fill();
  ctx.restore();

  // Dark char rim hugging the surviving edge of the photo.
  ctx.save();
  ctx.fillStyle = FIRE_CHAR;
  traceFrontPath(ctx, width, base, 3.5, scale, step);
  ctx.fill();
  ctx.restore();

  // Surviving unburned photo clipped strictly above the ragged front.
  ctx.save();
  traceFrontPath(ctx, width, base, 0, scale, step);
  ctx.clip();
  ctx.drawImage(image, 0, 0, width, height);
  ctx.restore();

  // Deterministic rising sparks peeling off the burn line.
  ctx.save();
  ctx.globalCompositeOperation = "lighter";
  for (let i = 0; i < SPARK_COUNT; i++) {
    const seedX = hash2d(i * 3.1, 1.7);
    const seedPhase = hash2d(i * 7.3, 4.2);
    const age = (progress * 2.2 + seedPhase) % 1;
    const x = seedX * width + Math.sin(age * 7 + i) * 9 * scale;
    const edgeY = frontY(Math.max(0, Math.min(width, x)), base, scale);
    const y = edgeY - age * 54 * scale;
    const alpha = Math.sin(age * Math.PI) * (1 - progress * 0.35);
    if (alpha <= 0.02 || y < 0 || y > height) continue;

    const radius = (1.1 + (i % 3) * 0.55) * scale * (1 - age * 0.45);
    ctx.globalAlpha = alpha;
    ctx.fillStyle =
      age < 0.35 ? "#FFFFFF" : age < 0.7 ? FIRE_FLARE : FIRE_EMBER;
    ctx.beginPath();
    ctx.arc(x, y, radius, 0, Math.PI * 2);
    ctx.fill();
  }
  ctx.restore();

  ctx.restore();
}

export function BurnStage() {
  const [phase, setPhase] = useState<BurnPhase>({
    kind: "ready",
    whispId: "miso",
  });
  const [lastWhispId, setLastWhispId] = useState<WhispId>("miso");
  const [openedIds, setOpenedIds] = useState<readonly WhispId[]>([]);
  const [reducedMotion, setReducedMotion] = useState(false);

  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const imagesRef = useRef<Partial<Record<WhispId, HTMLImageElement>>>({});
  const activeWhispRef = useRef<WhispId>("miso");
  const rafRef = useRef<number | null>(null);
  const progressRef = useRef(0);
  const viewerButtonRef = useRef<HTMLButtonElement | null>(null);

  useEffect(() => {
    const media = window.matchMedia("(prefers-reduced-motion: reduce)");
    setReducedMotion(media.matches);
    const onChange = (e: MediaQueryListEvent) => setReducedMotion(e.matches);
    media.addEventListener("change", onChange);
    return () => media.removeEventListener("change", onChange);
  }, []);

  const drawFrame = useCallback((whispId: WhispId, progress: number) => {
    const canvas = canvasRef.current;
    const image = imagesRef.current[whispId];
    if (!canvas || !image || !image.complete || image.naturalWidth === 0)
      return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    renderBurnFrame(ctx, image, canvas.width, canvas.height, progress);
  }, []);

  useEffect(() => {
    const cleanups: (() => void)[] = [];
    for (const id of WHISP_IDS) {
      const img = new window.Image();
      img.decoding = "async";
      img.src = WHISPS[id].src;
      imagesRef.current[id] = img;
      const handleLoad = () => {
        if (activeWhispRef.current === id) {
          drawFrame(id, progressRef.current);
        }
      };
      if (img.complete) {
        handleLoad();
      } else {
        img.addEventListener("load", handleLoad);
        cleanups.push(() => img.removeEventListener("load", handleLoad));
      }
    }
    return () => {
      for (const cleanup of cleanups) cleanup();
    };
  }, [drawFrame]);

  useEffect(() => {
    return () => {
      if (rafRef.current !== null) {
        cancelAnimationFrame(rafRef.current);
      }
    };
  }, []);

  const startBurn = useCallback(() => {
    if (phase.kind !== "ready") return;
    const whispId = phase.whispId;
    activeWhispRef.current = whispId;

    setOpenedIds((prev) =>
      prev.includes(whispId) ? prev : [...prev, whispId],
    );

    if (reducedMotion) {
      progressRef.current = 1;
      setPhase({ kind: "friends" });
      return;
    }

    setPhase({ kind: "burning", whispId });
    const start = performance.now();

    const tick = (now: number) => {
      if (document.hidden) {
        rafRef.current = requestAnimationFrame(tick);
        return;
      }
      const elapsed = now - start;
      const t = Math.min(1, elapsed / BURN_DURATION_MS);
      const eased = 1 - Math.pow(1 - t, 1.45);
      progressRef.current = eased;
      drawFrame(whispId, eased);

      if (t < 1) {
        rafRef.current = requestAnimationFrame(tick);
      } else {
        rafRef.current = null;
        setPhase({ kind: "friends" });
      }
    };

    rafRef.current = requestAnimationFrame(tick);
  }, [drawFrame, phase, reducedMotion]);

  const openWhisp = useCallback(
    (whispId: WhispId) => {
      if (rafRef.current !== null) {
        cancelAnimationFrame(rafRef.current);
        rafRef.current = null;
      }
      activeWhispRef.current = whispId;
      progressRef.current = 0;
      setLastWhispId(whispId);
      drawFrame(whispId, 0);
      setPhase({ kind: "ready", whispId });
      requestAnimationFrame(() => {
        viewerButtonRef.current?.focus({ preventScroll: true });
      });
    },
    [drawFrame],
  );

  const displayedWhispId =
    phase.kind === "friends" ? lastWhispId : phase.whispId;
  const displayedWhisp = WHISPS[displayedWhispId];
  const isViewerVisible = phase.kind !== "friends";

  const liveStatus =
    phase.kind === "ready"
      ? `Showing whisp from ${displayedWhisp.sender}. Tap the photo to burn it away.`
      : phase.kind === "burning"
        ? `Burning whisp from ${displayedWhisp.sender}.`
        : "Friends screen shown. Tap miso, weekend, or liv to open a whisp.";

  return (
    <div className="flex h-full w-full items-center justify-center px-6 py-7 sm:px-10 sm:py-9">
      <div className="relative w-full max-w-[272px] sm:max-w-[288px]">
        <div
          className="relative aspect-[606/1310] w-full overflow-hidden bg-[#0B0B0D] shadow-[0_36px_80px_-24px_rgba(0,0,0,0.72),0_12px_28px_-12px_rgba(0,0,0,0.45)] ring-1 ring-white/[0.15]"
          style={{ borderRadius: "14% / 6.5%" }}
        >
          {/* Underlying real native Friends screen revealed as the whisp burns away */}
          <img
            src="/showcase/ios-friends-dark.webp"
            alt="whisp Friends screen on iPhone in dark mode"
            width={606}
            height={1310}
            className="hidden h-full w-full select-none object-cover dark:block"
            draggable={false}
          />
          <img
            src="/showcase/ios-friends-light.webp"
            alt="whisp Friends screen on iPhone in light mode"
            width={606}
            height={1310}
            className="block h-full w-full select-none object-cover dark:hidden"
            draggable={false}
          />

          {/* Directly clickable friend avatars and rows inside the Friends screen */}
          {phase.kind === "friends" ? (
            <div
              role="group"
              aria-label="Friends with whisps to open"
              className="absolute inset-0"
            >
              {FRIEND_TARGETS.map((target) => {
                const alreadyOpened = openedIds.includes(target.whispId);
                return (
                  <button
                    key={target.id}
                    type="button"
                    onClick={() => openWhisp(target.whispId)}
                    aria-label={
                      alreadyOpened
                        ? `Replay whisp from ${WHISPS[target.whispId].sender}`
                        : target.label
                    }
                    className={`absolute cursor-pointer transition-colors duration-150 ease-out hover:bg-black/[0.06] focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-white active:bg-black/[0.12] dark:hover:bg-white/[0.08] dark:active:bg-white/[0.14] ${target.className}`}
                  />
                );
              })}
            </div>
          ) : null}

          {/* Interactive burn-away photo whisp canvas */}
          <button
            ref={viewerButtonRef}
            type="button"
            onClick={startBurn}
            disabled={phase.kind !== "ready"}
            tabIndex={phase.kind === "ready" ? 0 : -1}
            aria-hidden={phase.kind === "friends"}
            aria-label={
              phase.kind === "ready"
                ? `Tap to burn whisp from ${displayedWhisp.sender}`
                : `Burning whisp from ${displayedWhisp.sender}`
            }
            className={`absolute inset-0 block h-full w-full p-0 text-left focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-white ${
              phase.kind === "ready" ? "cursor-pointer" : "pointer-events-none"
            } ${
              reducedMotion ? "transition-opacity duration-200 ease-out" : ""
            } ${isViewerVisible ? "opacity-100" : "opacity-0"}`}
          >
            {/* Static fallback image before canvas hydration or while opening */}
            <img
              src={displayedWhisp.src}
              alt={displayedWhisp.alt}
              width={606}
              height={1310}
              fetchPriority="high"
              className={`h-full w-full select-none object-cover ${
                phase.kind === "burning" ? "opacity-0" : "opacity-100"
              }`}
              draggable={false}
            />
            <canvas
              ref={canvasRef}
              width={606}
              height={1310}
              aria-hidden="true"
              className="pointer-events-none absolute inset-0 h-full w-full"
            />
          </button>
        </div>
      </div>

      <span className="sr-only" aria-live="polite">
        {liveStatus}
      </span>
    </div>
  );
}
