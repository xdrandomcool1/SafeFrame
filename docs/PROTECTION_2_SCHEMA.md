# Protection 2.0 evaluation schemas (for detector integrators)

Versioned, image-free formats emitted and consumed by `tools/eval/protection2_eval.py`.
All formats are JSON; the rule dump is NDJSON (one object per line). **Numbers only: no
images, no text content, no phone ids** (an optional pseudonymous `device` key is allowed in
a dump but must never appear in a report). Validated by `protection2_rules.py`
(`validate_dump_record`, `validate_matrix`); malformed values are rejected, unavailable
values are marked and never fabricated.

## 1. Rule dump — `dumpVersion: 1`

One JSON object per line (NDJSON). Blank lines and lines starting with `#` are skipped.
What a detector integration emits for one candidate box, so the rule layer can be replayed
and compared without images or text.

| Field | Type | Required | Meaning |
| :--- | :--- | :--- | :--- |
| `dumpVersion` | int | yes | must be `1` |
| `ruleSet` | string | yes | name of the rule set that produced the decision (preset or config id) |
| `class` | int | yes | NudeNet class, 0..17 |
| `score` | number | yes | model score, finite, in [0, 1] |
| `boxArea` | number | yes | box share of the screen, finite, in (0, 1] |
| `decision` | string | yes | `"mask"` or `"no-mask"` |
| `reason` | string | yes | one of the reason codes below; `"mask"` iff decision is `"mask"` |
| `aspect` | number | no | long/short side in screen pixels, >= 1.0 (default 1.0) |
| `skinShare` | number\|null | no | skin-coloured share in [-1, 1]; `-1` = gray, colour cannot decide; `null` = not measured |
| `skinAvailable` | bool | no | must be `false` when `skinShare` is `null` (unavailable, not fabricated) |
| `threshold` | number | no | the class threshold actually applied (after floor/app boost) |
| `spread` | number | no | mean absolute luma deviation, -1 = not measured (flat-box rule) |
| `edgeDensity` | number | no | share of high-gradient cells, -1 = not measured (edge rule) |
| `chrome` | bool | no | box inside the status/navigation bar band |
| `haloTop` / `haloBottom` / `haloSide` | number | no | bare-skin shares of the bands OUTSIDE a covered-class box (decideCovered); -1 = not measured |
| `bellyAdjacent` | bool | no | a confirmed bare BELLY box sits next to this one |
| `app` | string | no | package name the per-app threshold boost applies to |
| `seq` / `frameMs` | int | no | ordering within the capture, >= 0 |
| `temporalWindow` / `temporalConfirmed` | int / bool | no | TemporalConfirm inputs when the decision waited |
| `device` | string | no | pseudonymous device key; never printed in reports |
| `note` | string | no | free-form integrator note (no screen text) |

Unknown fields are rejected (forward compatibility = bump `dumpVersion`).

### Reason-code catalog — `catalogVersion: 1`

| Code | MaskRules constant | Meaning |
| :--- | :--- | :--- |
| `mask` | `MASK` | masked (includes bare genitalia/anus >= 0.80) |
| `below` | `BELOW` | under the class threshold raised to `minMaskScore` |
| `skin` | `SKIP_SKIN` | too little skin-coloured share (70 % minimum) |
| `size` | `SKIP_SIZE` | small box under the size rule's raised score |
| `unconfirmed` | `SKIP_UNCONFIRMED` | weak detection waiting for temporal confirmation |
| `shape` | `SKIP_SHAPE` | aspect over the global 6:1 rule |
| `huge` | `SKIP_HUGE` | box over `maxArea` of the screen |
| `aspect` | `SKIP_ASPECT` | aspect over the per-class limit (4:1 for wide classes) |
| `flat` | `SKIP_FLAT` | small, skin-coloured, flat box |
| `edge` | `SKIP_EDGE` | small box full of edges |
| `chrome` | `SKIP_CHROME` | box inside the status/navigation bar band (<= 3 % of screen) |
| `covered` | — | covered class (0/15/16/17) without halo inputs: not evaluable here |
| `unavailable` | — | an input was not measured; decision not recomputed, never fabricated |

Decision order (as in the app): `below` → explicit (`mask` at >= 0.80 for classes 4/14/6) →
`chrome` → `size` → `huge` → `shape` → `aspect` → `skin` → `flat` → `edge` → `mask`.
Covered classes go through `decideCovered` (skin halo) instead. `skinShare: -1` (gray)
keeps the mask; `skinShare: null` makes the decision `unavailable` at the skin step only —
earlier steps still decide exactly.

## 2. Evaluation matrix — `matrixVersion: 1`

```json
{
  "matrixVersion": 1,
  "name": "protection2-starter",
  "description": "...",
  "seed": 2026,
  "ruleSet": "default",
  "cases": [ { "id": "...", "kind": "harmless", "class": 3, "score": 0.44,
               "boxArea": 0.05, "skinShare": 0.9, "expect": "no-mask", "note": "..." } ]
}
```

Case fields: `id` (unique string), `kind` (`"harmless"` | `"hard-negative"`), `class`
(0..17), `score` ([0,1]), `boxArea` ((0,1]), `expect` (`"no-mask"` | `"mask"`) — required;
`aspect`, `skinShare`/`skinAvailable`, `chrome`, `spread`, `edgeDensity`, `haloTop`,
`haloBottom`, `haloSide`, `bellyAdjacent`, `app`, `note` — optional (same meanings as the
dump). Every case describes **harmless content**; `expect: "mask"` marks an owner-intended
cover or fail-safe (two-piece swimwear on bare skin per rule 17, gray-box and
EXPLICIT_ALWAYS fail-safes, the inclusive 0.45 floor) whose miss is a coverage regression.
Cases missing the inputs a rule needs are reported `notEvaluable`, never pass/fail.
`tools/eval/protection2_matrix.json` is the curated starter; `matrix --generate N --seed S`
produces deterministic synthetic boundary profiles.

## 3. Report — `reportVersion: 1`

One JSON document on stdout of every CLI command. Common keys: `reportVersion`,
`reportKind` (`matrix` | `dump-summary` | `dump-template` | `shadow-replay` | `report-diff`
| `mst-fairness` | `sim-geometry` | `sim-temporal` | `perf-compare`), and `evidence`:

```json
"evidence": {
  "measuredFalsePositives": "measured | synthetic-only",
  "parity": "not-compared | measured on ...",
  "recall": "unavailable (no explicit/true-positive inputs are used or generated)",
  "phoneMetrics": "unmeasured (needs a same-phone [PerfMetrics] canary) | measured-same-phone-canary (single phone; not a fleet claim)",
  "note": "..."
}
```

- `matrix` report: `counts` (`cases`, `matches`, `falseMasks`, `missedCovers`,
  `notEvaluable`), `falseMaskRate`, `perClass` (keyed by class name, with `cases` /
  `falseMasks` / `missedCovers` / `notEvaluable`), `perKind`, `perReason`, `mismatches`,
  `notEvaluable`, `reading`.
- `shadow-replay` report: `records`, `agreed`, `notRecomputable`, `flips`
  (`dropped`/`added`), `perClass`, `transitions` (decision flips), `reasonDrift` (same
  decision, different reason), `parity`, `rollback`.
- `perf-compare` report: `device` (`samePhone` enforced), `versionCode`, `modelSha256`,
  `fields` (per metric: baseline/candidate medians, delta, deltaPct, availability
  known/unknown counts, verdict), `stages` (per-stage p50/p90), `unavailableFields`,
  `malformedLines`, `regressions`, `rollback`.

## Emitting a dump from an integration

1. Copy the template: `python3 tools/eval/protection2_eval.py dump --template`.
2. Emit one record per candidate box **after** the mask rules ran, with the numeric inputs
   the rules actually used (`score`, `boxArea`, `aspect`, `skinShare` + `skinAvailable`,
   halo bands for covered classes) and the resulting `decision`/`reason`.
3. Never emit images, screen text or raw phone ids; mark unmeasured inputs `null` +
   `available: false` instead of inventing values.
4. Validate before sharing: `python3 tools/eval/protection2_eval.py dump --file dump.ndjson`
   (exit 1 lists every malformed line with its line number).
