// Every request to the Ursa server lives here.

const TIMEOUT_MS = 8000;

// Searches and demo requests share one "current" request. Starting a new one cancels the old
// one, so a slow old answer can never replace a newer one.
let currentRequest = null;

export function startRequest() {
  if (currentRequest) currentRequest.abort();
  currentRequest = new AbortController();
  return currentRequest.signal;
}

// True when we cancelled the request ourselves (not a failure to show to the person).
export function wasCancelled(err) {
  return err.name === "AbortError";
}

// fetch with a timeout. Errors get a .status (HTTP code, or "timeout") for describeError().
async function request(url, options = {}) {
  const controller = new AbortController();
  let timedOut = false;
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, TIMEOUT_MS);
  if (options.signal) {
    if (options.signal.aborted) controller.abort();
    options.signal.addEventListener("abort", () => controller.abort());
  }
  try {
    const response = await fetch(url, { ...options, signal: controller.signal });
    let body = null;
    try {
      body = await response.json();
    } catch (e) {
      if (e.name === "AbortError") throw e;
      // the body was not JSON; the status check below still reports the problem
    }
    if (!response.ok) {
      const error = new Error(body && body.error ? body.error : "request failed");
      error.status = response.status;
      error.retryAfter = response.headers.get("Retry-After");
      throw error;
    }
    return body;
  } catch (err) {
    if (timedOut) {
      const error = new Error("timeout");
      error.status = "timeout";
      throw error;
    }
    throw err;
  } finally {
    clearTimeout(timer);
  }
}

// Plain wording for a failed request.
export function describeError(err) {
  if (err.status === 429) {
    return "Too many requests. Try again in about " + (err.retryAfter || "60") + " seconds.";
  }
  if (err.status === "timeout" || err.status === 503) return "The server took too long to answer.";
  if (err.status === 400) return "That request was not accepted. Try different words.";
  if (err.status === 413) return "That is more than the server accepts. Use a shorter input.";
  return "Could not reach the server.";
}

export function searchApi(query, options = {}) {
  const mode = options.mode || "and";
  let url = "/api/search?q=" + encodeURIComponent(query) + "&k=" + (options.k || 8) + "&mode=" + mode;
  return request(url, { signal: options.signal });
}

export function relatedApi(term, signal) {
  return request("/api/related?term=" + encodeURIComponent(term), { signal });
}

function healthApi() {
  return request("/api/health");
}

// Health is read once per page load. Resolves to null when the server cannot be reached.
let healthPromise = null;
export function cachedHealth() {
  if (!healthPromise) healthPromise = healthApi().catch(() => null);
  return healthPromise;
}

export function demoStatusApi() {
  return request("/api/demo/status");
}

export function demoAddApi(name, signal) {
  return request("/api/demo/add", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ name }),
    signal
  });
}

// The pipeline explorer: raw code text in, tokens, postings, gaps and encoded bytes out.
export function explainApi(text, signal) {
  return request("/api/explain", {
    method: "POST",
    headers: { "Content-Type": "text/plain" },
    body: text,
    signal
  });
}

export function fileApi(repo, path, q) {
  return request("/api/file?" + new URLSearchParams({ repo, path, q }).toString());
}

export function usagesApi(cls) {
  return request("/api/usages?" + new URLSearchParams({ class: cls, k: 10 }).toString());
}
