/** Every locale carries the same complete key tree and value kinds. */

import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { ar, en, zh } from "./locales";

type Tree = Record<string, unknown>;
type Locale = { id: string; values: Map<string, unknown> };

const walk = (tree: Tree, prefix = ""): Map<string, unknown> => {
  const out = new Map<string, unknown>();
  for (const [key, value] of Object.entries(tree)) {
    const fullKey = prefix ? `${prefix}.${key}` : key;
    if (value && typeof value === "object") {
      for (const [nestedKey, nestedValue] of walk(value as Tree, fullKey)) out.set(nestedKey, nestedValue);
    } else out.set(fullKey, value);
  }
  return out;
};

const locales: Locale[] = [
  { id: "ar", values: walk(ar as unknown as Tree) },
  { id: "en", values: walk(en as unknown as Tree) },
  { id: "zh", values: walk(zh as unknown as Tree) },
];

describe("locales", () => {
  const [base, ...others] = locales;

  it("has the same recursive keys in ar, en, and zh", () => {
    for (const locale of others) {
      expect([...locale.values.keys()].filter((key) => !base.values.has(key)), `keys only in ${locale.id}`).toEqual([]);
      expect([...base.values.keys()].filter((key) => !locale.values.has(key)), `keys missing in ${locale.id}`).toEqual([]);
    }
  });

  it("has matching value types and function arities for every recursive key", () => {
    const wrong: string[] = [];
    for (const locale of others) {
      for (const [key, value] of base.values) {
        const other = locale.values.get(key);
        if (typeof value !== typeof other) wrong.push(`${locale.id}.${key}: ${typeof other}, expected ${typeof value}`);
        else if (typeof value === "function" && (value as (...args: unknown[]) => unknown).length !== (other as (...args: unknown[]) => unknown).length) wrong.push(`${locale.id}.${key}: function arity differs`);
      }
    }
    expect(wrong).toEqual([]);
  });

  it("leaves no string empty", () => {
    const empty = locales.flatMap(({ id, values }) => [...values].filter(([, value]) => typeof value === "string" && !value.trim()).map(([key]) => `${id}.${key}`));
    expect(empty).toEqual([]);
  });

  it("keeps the retired brand out of visible translations", () => {
    const visible = locales.flatMap(({ values }) => [...values.values()]).filter((value): value is string => typeof value === "string").join("\n");
    expect(visible).not.toMatch(/nano ?muse/i);
    expect(ar.app).toContain("ALMUTABASIR");
    expect(en.app).toContain("ALMUTABASIR");
    expect(zh.app).toContain("ALMUTABASIR");
    expect(ar.lock.hint).toContain("ALMUTABASIR");
  });

  it("carries no em dash and no exclamation mark", () => {
    const source = readFileSync(new URL("./locales.ts", import.meta.url), "utf8");
    const literals: string[] = source.match(/"(?:[^"\\]|\\.)*"|`(?:[^`\\]|\\.)*`/g) ?? [];
    expect(literals.filter((literal) => /[—!！]/.test(literal))).toEqual([]);
  });
});
