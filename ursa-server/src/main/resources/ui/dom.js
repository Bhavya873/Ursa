// Small DOM helpers. Text always goes in through textContent, never innerHTML.
export function el(tag, attrs, children) {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(attrs || {})) {
    if (name === "text") node.textContent = value;
    else node.setAttribute(name, value);
  }
  for (const child of children || []) {
    node.append(child);
  }
  return node;
}

export function clear(node) {
  node.replaceChildren();
}

export function byId(id) {
  return document.getElementById(id);
}

export function fixed(x, digits = 2) {
  return Number(x).toFixed(digits);
}
