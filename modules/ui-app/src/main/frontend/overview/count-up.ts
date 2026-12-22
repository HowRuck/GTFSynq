/*
 * The count-up animation of an overview stat card.
 *
 * The animation runs in the browser so it can check the reduced-motion
 * preference; the server only sends the target value. A newer call invalidates
 * the running animation through the token stored on the element. The server
 * starts it through the CountUpJs definition, which keeps the JavaScript in
 * this file instead of a string, so a strict Content Security Policy can run
 * it.
 */

interface CountUpElement extends HTMLElement {
  countUpToken?: number;
}

const DURATION_MS = 450;

export function countUp(element: CountUpElement, from: number, to: number, finalText: string): void {
  const token = (element.countUpToken ?? 0) + 1;
  element.countUpToken = token;
  if (from === to || matchMedia('(prefers-reduced-motion: reduce)').matches) {
    element.textContent = finalText;
    return;
  }
  const start = performance.now();
  const frame = (now: number): void => {
    if (token !== element.countUpToken) {
      return;
    }
    const t = Math.min(1, (now - start) / DURATION_MS);
    const eased = 1 - Math.pow(1 - t, 3);
    element.textContent = t < 1 ? Math.round(from + (to - from) * eased).toLocaleString() : finalText;
    if (t < 1) {
      requestAnimationFrame(frame);
    }
  };
  requestAnimationFrame(frame);
}
