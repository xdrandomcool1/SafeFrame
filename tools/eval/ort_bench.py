#!/usr/bin/env python3
"""ONNX Runtime A/B for the app's session options on the shipped model (PC-side, CPU EP).

Builds sessions the way OrtSessionFactory does (ALL optimizations, memory pattern, arena,
sequential, 2 intra-op threads, 1 inter-op thread, no spinning) and compares variants on the
two-lane pattern the app runs: two sessions, one tile each, in parallel. Runs are interleaved
(A, B, B, A, ...) so thermal and turbo drift hit both sides alike. Input is uniform noise.

  fixed : batch/height/width pinned to 1/320/320 (setSymbolicDimensionValue in the app)
  spin  : session.intra_op.allow_spinning = 1 (owner decision; burns CPU while waiting)

Examples:
    python tools/eval/ort_bench.py                     # today vs fixed dims, 150 ms between pairs
    python tools/eval/ort_bench.py --variant spin --gap 0
"""
import argparse
import os
import tempfile
import threading
import time

import numpy as np
import onnxruntime as ort

MODEL = 'SafeFrame-Android/app/src/main/assets/models/safeframe_vision_320.onnx'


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


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--model', default=MODEL)
    ap.add_argument('--variant', choices=('fixed', 'spin', 'fixed+spin'), default='fixed')
    ap.add_argument('--pairs', type=int, default=300)
    ap.add_argument('--gap', type=float, default=0.15, help='seconds between tile pairs (0.15 ~ 5 FPS idle gap)')
    a = ap.parse_args()

    x = np.random.default_rng(0).random((1, 3, 320, 320), dtype=np.float32)
    feed = {'images': x}
    kw = dict(fixed='fixed' in a.variant, spin='spin' in a.variant)
    lanes = {'today': [session(a.model), session(a.model)], a.variant: [session(a.model, **kw), session(a.model, **kw)]}
    outs = {}
    for name, ss in lanes.items():
        for _ in range(10):
            for s in ss:
                outs[name] = s.run(None, feed)[0]
    names = list(lanes)
    same = np.array_equal(outs[names[0]], outs[names[1]])
    diff = float(np.abs(outs[names[0]] - outs[names[1]]).max())

    def pair(ss):
        th = threading.Thread(target=ss[1].run, args=(None, feed))
        t, c = time.perf_counter(), time.process_time()
        th.start()
        ss[0].run(None, feed)
        th.join()
        return (time.perf_counter() - t) * 1000, (time.process_time() - c) * 1000

    res = {n: [] for n in names}
    for i in range(a.pairs):
        order = names if i % 2 == 0 else names[::-1]
        for n in order:
            res[n].append(pair(lanes[n]))
            if a.gap:
                time.sleep(a.gap)
    for n in names:
        r = np.array(res[n])
        print(f'{n:12s} pair wall p50 {np.median(r[:, 0]):6.2f} ms  p90 {np.percentile(r[:, 0], 90):6.2f} ms | '
              f'CPU p50 {np.median(r[:, 1]):6.2f} ms')
    ra, rb = np.array(res[names[0]]), np.array(res[names[1]])
    print(f'{names[1]} vs today: wall p50 {100 * (np.median(rb[:, 0]) / np.median(ra[:, 0]) - 1):+.1f} %, '
          f'CPU p50 {100 * (np.median(rb[:, 1]) / np.median(ra[:, 1]) - 1):+.1f} %')
    print(f'outputs bit-identical: {same} (max |diff| {diff:.2e})')
    if kw['fixed']:
        print(f'optimized graph nodes: today {graph_nodes(a.model, False)}, fixed {graph_nodes(a.model, True)}')


if __name__ == '__main__':
    main()
