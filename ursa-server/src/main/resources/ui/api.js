// All requests to the Ursa server.
export class ApiError extends Error {
  constructor(message, status) {
    super(message);
    this.status = status;
  }
}

export function isAbort(err) {
  return err && err.name === "AbortError";
}

async function request(url, options) {
  const response = await fetch(url, options);
  let body = null;
  try {
    body = await response.json();
  } catch (e) {
    // not json: fall through to the status check
  }
  if (!response.ok) {
    throw new ApiError(body && body.error ? body.error : "request failed", response.status);
  }
  return body;
}

// One search or demo operation is current at a time. Starting a new one cancels the previous
// request, so an older, slower response can never overwrite a newer view.
let current = null;
export function newOperation() {
  if (current) current.abort();
  current = new AbortController();
  return current.signal;
}

export function search(query, { k = 8, mode = "and", lang = "", signal } = {}) {
  let url = "/api/search?q=" + encodeURIComponent(query) + "&k=" + k + "&mode=" + mode;
  if (lang) url += "&lang=" + lang;
  return request(url, { signal });
}

export function health() {
  return request("/api/health");
}

export function demoStatus() {
  return request("/api/demo/status");
}

export function demoAdd(name, signal) {
  return request("/api/demo/add", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ name }),
    signal
  });
}
