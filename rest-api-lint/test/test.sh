#!/usr/bin/env bash
# good.yaml and swagger2.yaml must lint clean; bad.yaml must produce exactly the findings in
# expected.txt ("<rule> <severity> <json path>" per line, repeats counted), so a rule that stops
# firing, fires elsewhere, fires twice or changes severity fails.
set -euo pipefail
cd "$(dirname "$0")"
spectral=(npx --yes --ignore-scripts @stoplight/spectral-cli@6.17.1 lint --ruleset ../octopus-rest.spectral.yaml --fail-severity=hint)

"${spectral[@]}" good.yaml
# Without the flag Spectral reports unrecognized-format, which is the intended default.
"${spectral[@]}" --ignore-unknown-format swagger2.yaml

out=$(mktemp)
trap 'rm -f "$out"' EXIT
"${spectral[@]}" --format json --output "$out" bad.yaml || true

node -e '
const fs = require("fs");
const [out, expectedFile] = process.argv.slice(1);
const severity = ["error", "warn", "info", "hint"];
const actual = JSON.parse(fs.readFileSync(out, "utf8")).map(r => `${r.code} ${severity[r.severity]} ${r.path.join(".")}`);
const expected = fs.readFileSync(expectedFile, "utf8").split("\n").filter(l => l && !l.startsWith("#"));
const minus = (a, b) => { const rest = [...b]; return a.filter(l => { const i = rest.indexOf(l); if (i < 0) return true; rest.splice(i, 1); return false; }); };
const missing = minus(expected, actual);
const extra = minus(actual, expected);
for (const l of missing) console.error("MISSING: " + l);
for (const l of extra) console.error("UNEXPECTED: " + l);
if (missing.length || extra.length) process.exit(1);
console.log(`ok: ${actual.length} findings match expected.txt`);
' "$out" expected.txt
