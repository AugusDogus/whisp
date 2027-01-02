"use client";

import { useId, useState } from "react";

import { ChevronDown } from "lucide-react";

interface PrivacyFaqItem {
  id: string;
  question: string;
  answer: string;
}

const PRIVACY_FAQ_ITEMS: readonly PrivacyFaqItem[] = [
  {
    id: "encryption",
    question:
      "Post-quantum end-to-end encryption on every 1:1 and group thread",
    answer:
      "Every photo, video, and caption is encrypted on your phone with post-quantum MLS before upload. Because whisp never holds the keys, we cannot view, scan, or analyze what you send.",
  },
  {
    id: "ephemeral",
    question:
      "View-once media deleted after opening, with one replay inside two minutes",
    answer:
      "Encrypted media is removed from our servers as soon as everyone opens it, or after 90 days if left unread. Direct 1:1 whisps allow one replay within two minutes, and you can turn that off anytime via Allow replays in Profile settings. Group whisps are always view-once.",
  },
  {
    id: "logs",
    question:
      "No session IP addresses or user-agent logs stored on our servers",
    answer:
      "Session records never store your IP address or user-agent string, and crash reports strip media, captions, keys, and search terms. For direct threads, only a 90-day delivery log of sent, opened, and replayed times is kept without any media.",
  },
  {
    id: "open-source",
    question: "Open-source iOS, Android, and encryption core on GitHub",
    answer:
      "Both native apps and the shared encryption core are public on GitHub. Anyone can read the code and verify how whisps are encrypted, delivered, and deleted.",
  },
];

export function PrivacyFaq() {
  const [openId, setOpenId] = useState<string | null>(null);
  const baseId = useId();

  return (
    <div className="divide-y divide-white/10 border-y border-white/10">
      {PRIVACY_FAQ_ITEMS.map((item) => {
        const isOpen = openId === item.id;
        const buttonId = `${baseId}-${item.id}-trigger`;
        const panelId = `${baseId}-${item.id}-panel`;

        return (
          <div key={item.id}>
            <button
              id={buttonId}
              type="button"
              aria-expanded={isOpen}
              aria-controls={panelId}
              onClick={() => setOpenId(isOpen ? null : item.id)}
              className="flex w-full items-center justify-between gap-4 py-4 text-left text-[15px] leading-snug text-[#D6D6DF] transition-colors duration-150 hover:text-white focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white"
            >
              <span>{item.question}</span>
              <ChevronDown
                className={`size-4 shrink-0 text-[#8E8E9B] transition-transform duration-200 ease-out motion-reduce:transition-none ${
                  isOpen ? "rotate-180 text-[#EFEFF3]" : ""
                }`}
                aria-hidden="true"
              />
            </button>

            <div
              id={panelId}
              role="region"
              aria-labelledby={buttonId}
              className={`grid transition-[grid-template-rows,opacity] duration-200 ease-out motion-reduce:transition-none ${
                isOpen
                  ? "grid-rows-[1fr] opacity-100"
                  : "grid-rows-[0fr] opacity-0"
              }`}
            >
              <div className="overflow-hidden">
                <p className="pb-4 pr-7 text-sm leading-relaxed text-[#9C9CA8]">
                  {item.answer}
                </p>
              </div>
            </div>
          </div>
        );
      })}
    </div>
  );
}
