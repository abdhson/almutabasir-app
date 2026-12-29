import { tableOf } from "../lib/i18n";
import type { Lang } from "../lib/locales";

const CONTACTS = [
  { label: "telegram", href: "https://t.me/master_abdo" },
  { label: "tiktok", href: "https://www.tiktok.com/@abdlsamea" },
  { label: "facebook", href: "https://www.facebook.com/bdalsmyhajmhmd" },
] as const;

export function ContactLinks({ compact = false, lang }: { compact?: boolean; lang: Lang }) {
  const T = tableOf(lang);
  return (
    <section className={compact ? "mt-4 border-t border-line pt-3" : "mt-5 rounded-xl border border-line bg-panel-2 p-4"} aria-label={T.contact.title}>
      <div className="flex flex-wrap items-center gap-1.5">
        <strong className="text-[13px]">{T.contact.name}</strong>
        <span aria-label={T.contact.verified} title={T.contact.verified} className="inline-grid h-4 w-4 place-items-center rounded-full text-[10px] font-bold text-white" style={{ backgroundColor: "#1D9BF0" }}>✓</span>
        <span className="sub">{T.contact.title}</span>
      </div>
      {!compact && <p className="sub mb-3 mt-1">{T.contact.intro}</p>}
      <div className="flex flex-wrap gap-2">
        {CONTACTS.map(({ label, href }) => (
          <a key={label} className="btn sm force-ltr" dir="ltr" href={href} target="_blank" rel="noopener noreferrer">{T.contact[label]}</a>
        ))}
        <a className="btn sm force-ltr" dir="ltr" href="https://github.com/abdhson/almutabasir-app" target="_blank" rel="noopener noreferrer">{T.contact.repository}</a>
        <a className="btn sm force-ltr" dir="ltr" href="https://github.com/abdhson/almutabasir-app/issues" target="_blank" rel="noopener noreferrer">{T.contact.issues}</a>
        <a className="btn sm force-ltr" dir="ltr" href="/app/privacy/">{T.contact.privacy}</a>
      </div>
    </section>
  );
}
