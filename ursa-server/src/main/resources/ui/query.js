// The query text and the page address. The lang:, repo: and path: filters live in the query text itself,
// so the search box, the filter controls and a shared address always say the same thing.
// Words and quoted phrases are split and filters read as parseQuery in Searcher.scala does.

const FILTER_KEYS = ["lang", "repo", "path"];

// A quoted phrase stays one word, spacing included: it opens at the start of a word and closes before
// white space or the end. The same pattern as wordPattern in Searcher.scala.
const WORD = /(?<![^ \t\n\v\f\r])"[^]*?"(?![^ \t\n\v\f\r])|[^ \t\n\v\f\r]+/g;

export function wordsOf(q) {
  return q.match(WORD) || [];
}

// Quotes with something in them.
function isPhrase(word) {
  return word.length >= 2 && word.startsWith('"') && word.endsWith('"') && word.slice(1, -1).trim() !== "";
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
  return "/search.html" + (text ? "?" + text : "");
}

// Searches when q or the mode differs from the search on screen. When they do not, the box can still
// hold text that was never submitted, so reflect puts the query on screen back into it.
export function applySearch(screen, q, mode, { search, reflect }) {
  const next = { q: normaliseQuery(q), mode };
  if (next.q !== screen.q || next.mode !== screen.mode) search(next);
  else reflect(next.q);
}

const filesText = (n) => n.toLocaleString("en-US") + (n === 1 ? " file" : " files");

// The offers under an empty result: close words, then filters to remove, each with its number of files.
// A close word may only work without some filter, so the note says which one its query leaves out.
export function helpRows(q, data) {
  const asked = readFilters(q);
  const close = data.suggestions.map(({ query, total }) => {
    const kept = readFilters(query);
    const dropped = FILTER_KEYS.filter((key) => asked[key] && !kept[key]).map((key) => key + ":" + asked[key]);
    return { query, note: filesText(total) + (dropped.length ? ", without " + dropped.join(" ") : "") };
  });
  const remove = data.withoutFilter.map(({ query, removed, total }) => ({ query, removed, note: filesText(total) }));
  return { close, remove };
}

// What to say when a search returns nothing. terms are the words the server searched for: it drops
// some, such as "x" or "===", so none left does not mean the query was filters alone.
export function emptyNote(q, terms, mode) {
  const words = wordsOf(q);
  if (words.length && words.every(filterOf)) {
    return { text: "Add a word to search for. Filters only narrow a search.", anyWord: false };
  }
  if (!terms.length) return { text: "No files match.", anyWord: false };
  const filters = readFilters(q);
  const phrase = words.some(isPhrase);
  // words beside a phrase are already optional, so there is no "any word" to try
  const allWords = !phrase && mode === "and" && terms.length > 1;
  let text = filters.lang || filters.repo || filters.path ? "No files match with these filters."
    : phrase ? "The quoted text was not found."
      : allWords ? "No files match all words." : "No files match.";
  if (filters.repo && !filters.repo.includes("/")) text += " Repository takes the full owner/name.";
  return { text, anyWord: allWords };
}
