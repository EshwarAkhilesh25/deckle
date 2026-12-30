import type { ReactNode } from "react";

/** The rough lower edge of handmade paper. A deckle is the frame that causes it. */
const EDGE = Array.from({ length: 61 }, (_, i) => {
  const wave = Math.sin(i * 1.7) * 2.1 + Math.sin(i * 0.63 + 2) * 2.4 + Math.sin(i * 4.3) * 1.2;
  return `${(i * 100) / 60},${(6 + wave).toFixed(2)}`;
}).join(" ");

export function Sheet({ children }: { children: ReactNode }) {
  return (
    <div className="sheet">
      <div className="paper">{children}</div>
      <svg className="edge" viewBox="0 0 100 12" preserveAspectRatio="none" aria-hidden="true">
        <polygon points={`0,0 ${EDGE} 100,0`} />
      </svg>
    </div>
  );
}
