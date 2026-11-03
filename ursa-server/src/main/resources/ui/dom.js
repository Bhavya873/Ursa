// Small helpers shared by the page scripts.

// Creates an element. attrs may include text (set with textContent, never innerHTML).
export function el(tag, attrs, children) {
  const node = document.createElement(tag);
  for (const name in attrs || {}) {
    if (name === "text") node.textContent = attrs[name];
    else node.setAttribute(name, attrs[name]);
  }
  for (const child of children || []) {
    node.append(child);
  }
  return node;
}

export function clear(node) {
  node.replaceChildren();
}

export function formatMs(ms) {
  return ms < 10 ? Number(ms).toFixed(1) + " ms" : Math.round(ms) + " ms";
}

export function plural(count, word) {
  return count + " " + word + (count === 1 ? "" : "s");
}
