/** The Electron shell resolves "system" once per launch. The server inherits
 * LH_LANG and renders the same language on <html> before client modules run.
 * A language change relaunches the shell, including plugin backends. */
export const UI_LANGUAGES = ["system", "zh", "en"] as const;
export type UiLanguage = (typeof UI_LANGUAGES)[number];
type Language = Exclude<UiLanguage, "system">;
export const isUiLanguage = (v: unknown): v is UiLanguage => v === "system" || v === "zh" || v === "en";

export function resolveUiLanguage(preference: UiLanguage, locale: string): Language {
	if (preference !== "system") return preference;
	return /^zh(?:[-_]|$)/i.test(locale) ? "zh" : "en";
}

export function uiLanguage(): Language {
	const docLang = typeof document !== "undefined" ? document.documentElement?.lang : "";
	if (docLang) return resolveUiLanguage("system", docLang);
	return typeof process !== "undefined" && process.env?.LH_LANG === "zh" ? "zh" : "en";
}

/** Keep the source wording beside the translation, including placeholders. */
export function tr<T>(zh: T, en: T): T {
	return uiLanguage() === "zh" ? zh : en;
}
