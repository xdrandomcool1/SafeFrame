#!/usr/bin/env python3
"""ONNX Runtime A/B for the app's session options on the shipped model (PC-side, CPU EP).

Builds sessions the way OrtSessionFactory does (ALL optimizations, memory pattern, arena,
sequential, 2 intra-op threads, 1 inter-op thread, no spinning) and compares variants on the
two-lane pattern the app runs: two sessions, one tile each, in parallel. Runs are interleaved
(A, B, B, A, ...) so thermal and turbo drift hit both sides alike. Input is uniform noise.

  fixed : batch/height/width pinned to 1/320/320 (setSymbolicDimensionValue in the app)
  spin  : session.intra_op.allow_spinning = 1 (owner decision; burns CPU while waiting)
  --model-b : the same session options on a candidate model (3.4.0, INT8 evaluation)

Runtime A/B (3.4.0): two ONNX Runtime versions cannot live in one process, so each version runs
in its own venv with --dump (the app's options as shipped, fixed dims included), several rounds
alternating A, B, A, B, and --compare reads the dumps: pair wall/CPU p50/p90 per version and the
max |diff| of the outputs on the same input (uniform noise and a screen-like pattern).

Examples:
    python tools/eval/onnx_benchmark.py                     # today vs fixed dims, 150 ms between pairs
    python tools/eval/onnx_benchmark.py --variant spin --gap 0
    venv-1.17.0/Scripts/python tools/eval/onnx_benchmark.py --dump a1.npz --pairs 150
    venv-1.32.0/Scripts/python tools/eval/onnx_benchmark.py --dump b1.npz --pairs 150
    python tools/eval/onnx_benchmark.py --compare a1.npz a2.npz --to b1.npz b2.npz
    python tools/eval/onnx_benchmark.py --model-b _tmp_int8/safeframe_vision_320_qdq_head_minmax.onnx
"""
import argparse
import os
import tempfile
import threading
import time

import numpy as np
import onnxruntime as ort

MODEL = 'SafeFrame-Android/app/ai/model/safeframe_vision_320.onnx'


def session(path, fixed=False, spin=False, threads=2):
    so = ort.SessionOptions()
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    so.enable_mem_pattern = True
    so.enable_cpu_mem_arena = True
    so.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    so.intra_op_num_threads = threads
    so.inter_op_num_threads = 1
    so.add_session_config_entry('session.intra_op.allow_spinning', '1' if spin else '0')
    if fixed:
        so.add_free_dimension_override_by_name('batch', 1)
        so.add_free_dimension_override_by_name('height', 320)
        so.add_free_dimension_override_by_name('width', 320)
    return ort.InferenceSession(path, so, providers=['CPUExecutionProvider'])


def graph_nodes(path, fixed):
    """Node count of the optimized graph (EXTENDED level, which can still be saved as ONNX)."""
    import onnx
    so = ort.SessionOptions()
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED
    with tempfile.TemporaryDirectory() as d:
        so.optimized_model_filepath = os.path.join(d, 'opt.onnx')
        if fixed:
            for name, v in (('batch', 1), ('height', 320), ('width', 320)):
                so.add_free_dimension_override_by_name(name, v)
        ort.InferenceSession(path, so, providers=['CPUExecutionProvider'])
        return len(onnx.load(so.optimized_model_filepath).graph.node)


def screen_like():
    """The app's warm-up pattern (ModelRuntime.fillWarmupPattern): gradient plus three blocks."""
    n = 320
    y = np.arange(n, dtype=np.float32)[:, None]
    x = np.arange(n, dtype=np.float32)[None, :]
    v = 0.15 + 0.70 * y / (n - 1) + 0.15 * x / (n - 1)
    img = np.stack([v, v * 0.8, v * 0.65]).astype(np.float32)
    for (x0, y0, x1, y1), rgb in (((32, 32, 160, 200), (0.08, 0.09, 0.12)),
                                  ((176, 40, 288, 168), (0.86, 0.68, 0.58)),
                                  ((60, 216, 140, 292), (0.95, 0.95, 0.95))):
        for c in range(3):
            img[c, y0:y1, x0:x1] = rgb[c]
    return img[None]


def pair_timer(ss, feed):
    th = threading.Thread(target=ss[1].run, args=(None, feed))
    t, c = time.perf_counter(), time.process_time()
    th.start()
    ss[0].run(None, feed)
    th.join()
    return (time.perf_counter() - t) * 1000, (time.process_time() - c) * 1000


def dump(a):
    """One runtime, the app's options as shipped (fixed dims): timings + outputs into an .npz."""
    noise = np.random.default_rng(0).random((1, 3, 320, 320), dtype=np.float32)
    ss = [session(a.model, fixed=True), session(a.model, fixed=True)]
    for _ in range(10):
        for s in ss:
            s.run(None, {'images': noise})
    out_noise = ss[0].run(None, {'images': noise})[0]
    out_screen = ss[0].run(None, {'images': screen_like()})[0]
    times = []
    for _ in range(a.pairs):
        times.append(pair_timer(ss, {'images': noise}))
        if a.gap:
            time.sleep(a.gap)
    np.savez(a.dump, version=ort.__version__, times=np.array(times), noise=out_noise, screen=out_screen)
    r = np.array(times)
    print(f'{ort.__version__}: pair wall p50 {np.median(r[:, 0]):.2f} ms p90 {np.percentile(r[:, 0], 90):.2f} ms')


def compare(paths_a, paths_b):
    sides = []
    for group in (paths_a, paths_b):
        ds = [np.load(p) for p in group]
        sides.append((str(ds[0]['version']), np.concatenate([d['times'] for d in ds]), ds[0]))
    for ver, t, _ in sides:
        print(f'{ver:8s} n={len(t):4d} pair wall p50 {np.median(t[:, 0]):6.2f} ms  p90 {np.percentile(t[:, 0], 90):6.2f} ms | '
              f'CPU p50 {np.median(t[:, 1]):6.2f} ms  p90 {np.percentile(t[:, 1], 90):6.2f} ms')
    (va, ta, da), (vb, tb, db) = sides
    for q, label in ((50, 'p50'), (90, 'p90')):
        print(f'{vb} vs {va}: wall {label} {100 * (np.percentile(tb[:, 0], q) / np.percentile(ta[:, 0], q) - 1):+.1f} %, '
              f'CPU {label} {100 * (np.percentile(tb[:, 1], q) / np.percentile(ta[:, 1], q) - 1):+.1f} %')
    for key in ('noise', 'screen'):
        d = np.abs(da[key] - db[key])
        print(f'outputs ({key}): bit-identical {np.array_equal(da[key], db[key])}, max |diff| {d.max():.2e}, '
              f'max |diff| on class scores {d[0, 4:].max():.2e}')


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--model', default=MODEL)
    ap.add_argument('--variant', choices=('fixed', 'spin', 'fixed+spin'), default='fixed')
    ap.add_argument('--model-b', help='compare this model with --model, both with the app options of --variant')
    ap.add_argument('--pairs', type=int, default=300)
    ap.add_argument('--gap', type=float, default=0.15, help='seconds between tile pairs (0.15 ~ 5 FPS idle gap)')
    ap.add_argument('--dump', help='runtime A/B: write this runtime timings and outputs to an .npz')
    ap.add_argument('--compare', nargs='+', help='runtime A/B: the A side dumps (with --to)')
    ap.add_argument('--to', nargs='+', help='runtime A/B: the B side dumps')
    a = ap.parse_args()
    if a.compare:
        if not a.to:
            raise SystemExit('--compare A.npz [...] --to B.npz [...]')
        return compare(a.compare, a.to)
    if a.dump:
        return dump(a)

    x = np.random.default_rng(0).random((1, 3, 320, 320), dtype=np.float32)
    feed = {'images': x}
    kw = dict(fixed='fixed' in a.variant, spin='spin' in a.variant)
    if a.model_b:
        lanes = {'model': [session(a.model, **kw), session(a.model, **kw)],
                 'model-b': [session(a.model_b, **kw), session(a.model_b, **kw)]}
    else:
        lanes = {'today': [session(a.model), session(a.model)], a.variant: [session(a.model, **kw), session(a.model, **kw)]}
    outs = {}
    for name, ss in lanes.items():
        for _ in range(10):
            for s in ss:
                outs[name] = s.run(None, feed)[0]
    names = list(lanes)
    same = np.array_equal(outs[names[0]], outs[names[1]])
    diff = float(np.abs(outs[names[0]] - outs[names[1]]).max())

    res = {n: [] for n in names}
    for i in range(a.pairs):
        order = names if i % 2 == 0 else names[::-1]
        for n in order:
            res[n].append(pair_timer(lanes[n], feed))
            if a.gap:
                time.sleep(a.gap)
    for n in names:
        r = np.array(res[n])
        print(f'{n:12s} pair wall p50 {np.median(r[:, 0]):6.2f} ms  p90 {np.percentile(r[:, 0], 90):6.2f} ms | '
              f'CPU p50 {np.median(r[:, 1]):6.2f} ms')
    ra, rb = np.array(res[names[0]]), np.array(res[names[1]])
    print(f'{names[1]} vs {names[0]}: wall p50 {100 * (np.median(rb[:, 0]) / np.median(ra[:, 0]) - 1):+.1f} %, '
          f'CPU p50 {100 * (np.median(rb[:, 1]) / np.median(ra[:, 1]) - 1):+.1f} %')
    print(f'outputs bit-identical: {same} (max |diff| {diff:.2e})')
    if kw['fixed'] and not a.model_b:
        print(f'optimized graph nodes: today {graph_nodes(a.model, False)}, fixed {graph_nodes(a.model, True)}')


if __name__ == '__main__':
    main()
