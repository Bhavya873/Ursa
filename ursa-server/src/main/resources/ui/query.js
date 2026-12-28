// The query text and the page address. The lang:, repo: and path: filters live in the query text itself,
// so the search box, the filter controls and a shared address always say the same thing.
// Words are split and filters read as parseQuery in Searcher.scala does.

const FILTER_KEYS = ["lang", "repo", "path"];

function wordsOf(q) {
  return q.split(/[ \t\n\v\f\r]+/).filter(Boolean);
}

// The filter a word sets, as [key, value], or null when the word is searched for.
function filterOf(word) {
  const colon = word.indexOf(":");
  const key = word.substring(0, colon).toLowerCase();
  const value = word.substring(colon + 1);
  return colon > 0 && FILTER_KEYS.includes(key) && value ? [key, value] : null;
}

// The filters in force, "" for one that is not set. The last of a repeated key wins.
export function readFilters(q) {
  const filters = { lang: "", repo: "", path: "" };
  for (const word of wordsOf(q)) {
    const filter = filterOf(word);
    if (filter) filters[filter[0]] = filter[0] === "lang" ? filter[1].toLowerCase() : filter[1];
  }
  return filters;
}

// q with single spaces and only the filters in force, so the box never shows one that does nothing.
export function normaliseQuery(q) {
  const words = wordsOf(q);
  const keys = words.map((word) => (filterOf(word) || [""])[0]);
  return words.filter((word, i) => !keys[i] || keys.lastIndexOf(keys[i]) === i).join(" ");
}

// q with one filter set to value, in its old place if it had one; "" removes it.
export function withFilter(q, key, value) {
  const words = wordsOf(normaliseQuery(q));
  let at = words.findIndex((word) => (filterOf(word) || [""])[0] === key);
  if (at < 0) at = words.length;
  words.splice(at, 1, ...(value ? [key + ":" + value] : []));
  return words.join(" ");
}

export function withoutFilters(q) {
  return FILTER_KEYS.reduce((text, key) => withFilter(text, key, ""), q);
}

// What the address says: the query and the mode ("and" or "or").
// Older links name the language in lang=; it joins the query unless the query already has one.
export function stateFromSearch(search) {
  const p = new URLSearchParams(search);
  let q = normaliseQuery(p.get("q") || "");
  const lang = p.get("lang");
  if (q && (lang === "java" || lang === "scala") && !readFilters(q).lang) q = withFilter(q, "lang", lang);
  return { q, mode: p.get("mode") === "or" ? "or" : "and" };
}

// Defaults are left out of the address.
export function urlFor(s) {
  const p = new URLSearchParams();
  if (s.q) p.set("q", s.q);
  if (s.q && s.mode === "or") p.set("mode", "or");
  const text = p.toString();
  return "/" + (text ? "?" + text : "");
}
