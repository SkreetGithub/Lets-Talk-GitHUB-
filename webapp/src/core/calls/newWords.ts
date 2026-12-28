// Which words were not sent yet. The recognizer hands over everything heard since it started (up to a minute) and
// often changes an earlier word, a capital or a comma. Comparing whole texts then sent the full minute again: the
// other person heard it all twice and we paid for it twice. So compare word by word and send from the first real change.

interface Token { key: string; at: number }

// Japanese and Chinese have no spaces: there every character counts as a word.
const TOKEN = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]|[^\s\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]+/gu;

function tokens(text: string): Token[] {
  const out: Token[] = [];
  for (const m of text.matchAll(TOKEN)) {
    const key = m[0].normalize("NFC").toLowerCase().replace(/\p{P}/gu, "");
    if (key) out.push({ key, at: m.index ?? 0 });
  }
  return out;
}

export function newWords(sent: string, text: string): string {
  const a = tokens(sent), b = tokens(text);
  let i = 0;
  while (i < a.length && i < b.length && a[i].key === b[i].key) i++;
  return i < b.length ? text.slice(b[i].at).trim() : "";
}
