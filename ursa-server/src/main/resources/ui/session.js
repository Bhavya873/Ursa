// What the person has done on this page, so the walkthrough can describe it.
//   search:  { query, res }  the last successful search (res is the /api/search response)
//   example: { name, browserMs, serverMs, nameTokens, tokens }  the last example that was added
export const session = { search: null, example: null };
