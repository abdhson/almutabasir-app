import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { applyDocumentLanguage, initialLang, LANG_KEY, tableOf } from "./i18n";

function storage() {
  const values = new Map<string, string>();
  return {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => { values.set(key, value); },
    removeItem: (key: string) => { values.delete(key); },
  };
}

beforeEach(() => {
  vi.stubGlobal("localStorage", storage());
  vi.stubGlobal("document", { documentElement: { lang: "", dir: "" } });
});

afterEach(() => vi.unstubAllGlobals());

describe("admin language selection", () => {
  it.each(["en", "zh-CN", "ar", "fr-FR"])('defaults to Arabic for browser language "%s"', (browserLanguage) => {
    vi.stubGlobal("navigator", { language: browserLanguage });
    expect(initialLang()).toBe("ar");
  });

  it.each(["ar", "en", "zh"] as const)("honors the saved %s choice", (language) => {
    localStorage.setItem(LANG_KEY, language);
    expect(initialLang()).toBe(language);
  });

  it("updates document language and direction when switching between languages", () => {
    applyDocumentLanguage("ar");
    expect(document.documentElement.lang).toBe("ar");
    expect(document.documentElement.dir).toBe("rtl");
    applyDocumentLanguage("en");
    expect(document.documentElement.lang).toBe("en");
    expect(document.documentElement.dir).toBe("ltr");
    applyDocumentLanguage("zh");
    expect(document.documentElement.lang).toBe("zh-CN");
    expect(document.documentElement.dir).toBe("ltr");
  });

  it("selects a complete language table for all three choices", () => {
    expect(tableOf("ar").app).toBe("وحدة تحكم ALMUTABASIR");
    expect(tableOf("en").app).toBe("ALMUTABASIR console");
    expect(tableOf("zh").app).toBe("ALMUTABASIR 控制台");
  });
});
