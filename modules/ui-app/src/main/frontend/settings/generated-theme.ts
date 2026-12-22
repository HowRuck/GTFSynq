/*
 * Injects the theme the settings page generated into this browser tab, so the
 * whole console re-themes on the spot. A page reload returns to the standard
 * theme. Repeated applies replace the one style element instead of stacking.
 * The server applies it through the GeneratedThemeJs definition, which keeps
 * the JavaScript in this file instead of a string, so a strict Content Security
 * Policy can run it.
 */

const STYLE_ELEMENT_ID = 'gtfsynq-generated-theme';

export function applyGeneratedTheme(css: string): void {
  let style = document.getElementById(STYLE_ELEMENT_ID);
  if (!style) {
    style = document.createElement('style');
    style.id = STYLE_ELEMENT_ID;
    document.head.appendChild(style);
  }
  style.textContent = css;
}
