/** Arabic is the default; an explicit admin choice is persisted for the console. */

import { createContext, useContext } from "react";
import { ar, en, zh, type Lang, type Strings } from "./locales";

export const LANG_KEY = "nm.admin.lang";

export const initialLang = (): Lang => {
  const stored = localStorage.getItem(LANG_KEY);
  if (stored === "ar" || stored === "zh" || stored === "en") return stored;
  return "ar";
};

export const applyDocumentLanguage = (lang: Lang): void => {
  if (typeof document === "undefined") return;
  document.documentElement.lang = lang === "zh" ? "zh-CN" : lang;
  document.documentElement.dir = lang === "ar" ? "rtl" : "ltr";
};

export const tableOf = (lang: Lang): Strings => (lang === "zh" ? zh : lang === "ar" ? ar : en);

export const LangContext = createContext<{ lang: Lang; setLang: (l: Lang) => void }>({ lang: "zh", setLang: () => undefined });

export const useLang = () => useContext(LangContext);
export const useT = (): Strings => tableOf(useContext(LangContext).lang);
export const useZh = (): boolean => useContext(LangContext).lang === "zh";

/** A label from a {key: label} map, falling back to the key. */
export const nameOf = (map: Record<string, string>, key: string | null | undefined): string => (key ? map[key] || key : "");
