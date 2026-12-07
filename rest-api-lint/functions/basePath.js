// 1.1: the URL an operation is served at (server URL + path key) starts with /rest/api/{n}.
// Operation servers override path servers, which override root servers. An empty or missing
// list falls back to the level above, and to "/" at the root. A server variable takes its default.
// ponytail: other enum values of a variable and relative URLs against the document's own location
// are not resolved; add them if a service's spec relies on either.
const METHODS = ['get', 'put', 'post', 'delete', 'options', 'head', 'patch', 'trace', 'query'];
const pick = (...lists) => lists.find((l) => l?.length) ?? [{ url: '/' }];

export default function basePath(doc) {
  const results = [];
  for (const [key, item] of Object.entries(doc.paths ?? {})) {
    if (!key.startsWith('/')) continue;
    const ops = METHODS.filter((m) => item?.[m]).map((m) => item[m]);
    const lists = ops.length ? ops.map((op) => pick(op.servers, item.servers, doc.servers)) : [pick(item?.servers, doc.servers)];
    const bad = lists.flat().map((server) => {
      const url = server.url.replace(/\{([^}]+)\}/g, (m, v) => server.variables?.[v]?.default ?? m);
      return new URL(url, 'http://host/').pathname.replace(/\/$/, '') + key;
    }).find((full) => !/^\/rest\/api\/\d+(\/|$)/.test(full));
    if (bad) results.push({ message: `${bad} is not under /rest/api/{api-version}`, path: ['paths', key] });
  }
  return results;
}
