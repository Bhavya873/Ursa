// Colouring for Java and Scala: comments, strings and keywords. A small line-by-line lexer, not a parser.
// highlighter(lang) returns a function to call with each line of one file, in order. It gives the
// [start, end, kind] ranges of that line, kind being "com", "str" or "kw". Open comments and strings carry over.

const words = (text) => new Set(text.split(" "));

const KEYWORDS = {
  java: words("abstract assert boolean break byte case catch char class const continue default do double else enum"
    + " extends false final finally float for goto if implements import instanceof int interface long native new null"
    + " package private protected public return short static strictfp super switch synchronized this throw throws"
    + " transient true try var void volatile while"),
  scala: words("abstract case catch class def do else enum extends false final finally for forSome given if implicit"
    + " import lazy match new null object override package private protected return sealed super then this throw"
    + " trait true try type val var while with yield")
};

const WORD = /[\p{L}\p{Nd}_$]+/uy;
const CHAR = /'(?:\\u+[0-9a-fA-F]{4}|\\[0-7]{1,3}|\\.|[^\\'])'/uy;

function match(pattern, line, at) {
  pattern.lastIndex = at;
  const found = pattern.exec(line);
  return found ? found[0] : null;
}

export function highlighter(lang) {
  const keywords = KEYWORDS[lang];
  if (!keywords) return () => [];
  const scala = lang === "scala";
  // What is open, innermost last: a block comment, a string, or the code inside ${ } of a Scala string.
  const open = [];

  return (line) => {
    const spans = [];
    const add = (start, end, kind) => {
      if (end <= start) return;
      const last = spans[spans.length - 1];
      if (last && last[1] === start && last[2] === kind) last[1] = end;
      else spans.push([start, end, kind]);
    };
    let i = 0;
    while (i < line.length) {
      const top = open[open.length - 1];
      const from = i;
      if (top && top.type === "comment") {
        if (line.startsWith("*/", i)) {
          i += 2;
          open.pop();
        } else if (scala && line.startsWith("/*", i)) { // Scala block comments nest, Java's do not
          i += 2;
          open.push({ type: "comment" });
        } else {
          i += 1;
        }
        add(from, i, "com");
      } else if (top && top.type === "string") {
        if (top.triple && line.startsWith('"""', i)) {
          i += 3;
          while (line[i] === '"') i += 1; // extra quotes belong to the string
          open.pop();
        } else if (!top.triple && line[i] === '"') {
          i += 1;
          open.pop();
        } else if (line[i] === "\\" && !(top.triple && scala)) {
          i += 2;
        } else if (top.interpolated && line.startsWith("$$", i)) {
          i += 2;
        } else if (top.interpolated && line.startsWith("${", i)) {
          i += 2;
          open.push({ type: "code", braces: 0 });
        } else {
          i += 1;
        }
        add(from, Math.min(i, line.length), "str");
      } else if (line.startsWith("//", i)) {
        add(i, line.length, "com");
        break;
      } else if (line.startsWith("/*", i)) {
        i += 2;
        open.push({ type: "comment" });
        add(from, i, "com");
      } else if (line[i] === '"') {
        const triple = line.startsWith('"""', i);
        // an identifier right before the quote makes it an interpolated string: s"..", f"..", raw".."
        const interpolated = scala && i > 0 && /[\p{L}\p{Nd}_]/u.test(line[i - 1]);
        i += triple ? 3 : 1;
        open.push({ type: "string", triple, interpolated });
        add(from, i, "str");
      } else if (line[i] === "'") {
        const literal = match(CHAR, line, i);
        i += literal ? literal.length : 1; // a lone quote is a Scala symbol or a mistake: left plain
        if (literal) add(from, i, "str");
      } else if (line[i] === "`") {
        const close = line.indexOf("`", i + 1);
        i = close < 0 ? line.length : close + 1;
      } else if (top && (line[i] === "{" || line[i] === "}")) {
        if (line[i] === "{") top.braces += 1;
        else if (top.braces > 0) top.braces -= 1;
        else {
          open.pop();
          add(i, i + 1, "str");
        }
        i += 1;
      } else {
        const word = match(WORD, line, i);
        if (word) {
          i += word.length;
          if (keywords.has(word) && !(scala && line[from - 1] === ".")) add(from, i, "kw");
        } else {
          i += 1;
        }
      }
    }
    // an ordinary string cannot run past its line, so an unclosed one ends here
    const single = open.findIndex((s) => s.type === "string" && !s.triple);
    if (single >= 0) open.length = single;
    return spans;
  };
}
