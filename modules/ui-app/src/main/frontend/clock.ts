/*
 * The header clock.
 *
 * Formatting happens in the browser so the clock shows the user's own time zone
 * without a server round trip every second, matching the timestamps in the
 * tables. The server starts it through the ClockJs definition, which keeps the
 * JavaScript in this file instead of a string, so a strict Content Security
 * Policy can run it.
 */

export function startClock(element: HTMLElement): void {
  const formatter = new Intl.DateTimeFormat(undefined, {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
  const tick = (): void => {
    element.textContent = formatter.format(new Date());
  };
  tick();
  setInterval(tick, 1000);
}
