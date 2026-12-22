import Metal
import QuartzCore
import SwiftUI
import simd

// Draws the aura (AuraLight.swift): the website's fragment shader (web/static/aura.js) on a
// CAMetalLayer. The shader is compiled on the phone at first use, so no build (Xcode, CI, xtool) needs
// the Metal toolchain. A frame is drawn only when something changed: the arrival (1.5 s), one wave
// (1.3 s), a new size. At rest and while scrolling nothing runs: the layer keeps its last picture.

struct AuraLook: Equatable {
    var mood: AuraMood
    var reach: CGFloat
    var radius: CGFloat
    var spread: CGFloat
}

struct AuraSurface: UIViewRepresentable {
    let look: AuraLook
    let wave: Int
    let still: Bool

    func makeUIView(context: Context) -> AuraMetalView { AuraMetalView(look: look, wave: wave, still: still) }
    func updateUIView(_ view: AuraMetalView, context: Context) { view.update(look: look, wave: wave, still: still) }
    static func dismantleUIView(_ view: AuraMetalView, coordinator: ()) { view.stop() }
}

@MainActor
final class AuraMetalView: UIView {
    override class var layerClass: AnyClass { CAMetalLayer.self }
    /// The light is soft: one pixel per point is plenty (the site draws even less).
    private static let pixels: CGFloat = 1

    private var look: AuraLook
    private var wave: Int
    private var still: Bool
    /// 0...1 since the light came up; 0...1 of the running wave, nil at rest.
    private var arrival: Double
    private var pulse: Double?
    private var link: CADisplayLink?
    private var last: CFTimeInterval = 0
    /// The layer holds a picture of the current look and size.
    private var drawn = false

    init(look: AuraLook, wave: Int, still: Bool) {
        self.look = look
        self.wave = wave
        self.still = still
        arrival = still ? 1 : 0
        super.init(frame: .zero)
        isOpaque = false
        isUserInteractionEnabled = false
        backgroundColor = .clear
        if let layer = layer as? CAMetalLayer {
            layer.device = AuraRenderer.shared?.device
            layer.pixelFormat = .bgra8Unorm
            layer.colorspace = CGColorSpace(name: CGColorSpace.sRGB)
            layer.isOpaque = false
            layer.framebufferOnly = true
        }
        NotificationCenter.default.addObserver(self, selector: #selector(wake), name: UIApplication.didBecomeActiveNotification, object: nil)
    }

    @available(*, unavailable) required init?(coder: NSCoder) { fatalError("not used") }

    func update(look: AuraLook, wave: Int, still: Bool) {
        if wave != self.wave, !still { pulse = 0 }
        let changed = look != self.look || still != self.still || pulse != nil
        self.look = look
        self.wave = wave
        self.still = still
        if still { arrival = 1; pulse = nil }
        if changed { wake() }
    }

    func stop() { link?.invalidate(); link = nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard let layer = layer as? CAMetalLayer else { return }
        layer.contentsScale = Self.pixels
        let size = CGSize(width: max(bounds.width * Self.pixels, 1).rounded(), height: max(bounds.height * Self.pixels, 1).rounded())
        // Layout also runs without a new size (every pass around it): only a new size needs a new picture.
        guard layer.drawableSize != size || !drawn else { return }
        layer.drawableSize = size
        wake()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil { stop() } else { wake() }
    }

    /// Asks for frames until nothing moves any more.
    @objc private func wake() {
        guard window != nil, link == nil else { return }
        let l = CADisplayLink(target: self, selector: #selector(tick))
        l.preferredFrameRateRange = CAFrameRateRange(minimum: 30, maximum: 60, preferred: 60)
        l.add(to: .main, forMode: .common)
        link = l
        last = 0
    }

    @objc private func tick(_ l: CADisplayLink) {
        let dt = last == 0 ? 1.0 / 60 : min(l.timestamp - last, 0.05)
        last = l.timestamp
        guard UIApplication.shared.applicationState != .background else { return stop() }
        // Still compiling: the arrival has not started, ask again on the next frame.
        guard let renderer = AuraRenderer.shared, let pipeline = renderer.pipeline else {
            if AuraRenderer.shared?.failed != false { stop() }
            return
        }
        if arrival < 1 { arrival = min(arrival + dt / 1.5, 1) }
        if let p = pulse { pulse = p + dt / 1.3 >= 1 ? nil : p + dt / 1.3 }
        draw(renderer, pipeline)
        if arrival >= 1, pulse == nil { stop() }
    }

    private func draw(_ renderer: AuraRenderer, _ pipeline: MTLRenderPipelineState) {
        guard bounds.width > 1, let layer = layer as? CAMetalLayer, let drawable = layer.nextDrawable(),
              let buffer = renderer.queue.makeCommandBuffer() else { return }
        let pass = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = drawable.texture
        pass.colorAttachments[0].loadAction = .clear
        pass.colorAttachments[0].clearColor = MTLClearColor(red: 0, green: 0, blue: 0, alpha: 0)
        pass.colorAttachments[0].storeAction = .store
        guard let encoder = buffer.makeRenderCommandEncoder(descriptor: pass) else { return }
        // Out expo-like ease, as every other entrance.
        let t = 1 - pow(1 - arrival, 3)
        var u = AuraUniforms(core: look.mood.core.simd, glow: look.mood.glow.simd, far: look.mood.far.simd,
                             size: SIMD2(Float(bounds.width), Float(bounds.height)), scale: Float(Self.pixels),
                             reach: Float(look.reach), radius: Float(look.radius), spread: Float(look.spread),
                             flow: Float(1.9 + 1.3 * t), power: Float(t), pulse: Float(pulse ?? 1))
        encoder.setRenderPipelineState(pipeline)
        encoder.setFragmentBytes(&u, length: MemoryLayout<AuraUniforms>.stride, index: 0)
        encoder.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 3)
        encoder.endEncoding()
        buffer.present(drawable)
        buffer.commit()
        drawn = true
    }
}

/// The device, the queue and the compiled shader, once per app. Nil without a GPU.
@MainActor
final class AuraRenderer {
    static let shared = AuraRenderer()

    let device: MTLDevice
    let queue: MTLCommandQueue
    private(set) var pipeline: MTLRenderPipelineState?
    private(set) var failed = false

    private init?() {
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue() else { return nil }
        self.device = device
        self.queue = queue
        Task {
            do { pipeline = try await Self.compile(device) } catch { failed = true }
        }
    }

    nonisolated private static func compile(_ device: MTLDevice) async throws -> MTLRenderPipelineState {
        let library = try await device.makeLibrary(source: auraShaderSource, options: nil)
        let d = MTLRenderPipelineDescriptor()
        d.vertexFunction = library.makeFunction(name: "sfAuraVertex")
        d.fragmentFunction = library.makeFunction(name: "sfAuraFragment")
        d.colorAttachments[0].pixelFormat = .bgra8Unorm
        return try await device.makeRenderPipelineState(descriptor: d)
    }
}

/// The same layout as the struct in the shader source.
private struct AuraUniforms {
    var core: SIMD4<Float>
    var glow: SIMD4<Float>
    var far: SIMD4<Float>
    var size: SIMD2<Float>
    var scale: Float
    var reach: Float
    var radius: Float
    var spread: Float
    var flow: Float
    var power: Float
    var pulse: Float
    var pad: Float = 0
}

private extension Color {
    var simd: SIMD4<Float> {
        var (r, g, b, a): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
        UIColor(self).getRed(&r, green: &g, blue: &b, alpha: &a)
        return SIMD4(Float(r), Float(g), Float(b), Float(a))
    }
}

/// The view is the card's box grown by `reach` on every side. The light hugs the rounded box, folds
/// into a few veils and is gone before the view's edge, so nothing is ever cut off. Output is light only
/// (premultiplied, alpha = its strongest channel): the page shows through.
private let auraShaderSource = """
#include <metal_stdlib>
using namespace metal;

struct AuraUniforms {
    float4 core; float4 glow; float4 far;
    float2 size;
    float scale; float reach; float radius; float spread; float flow; float power; float pulse; float pad;
};

static float sfHash(float2 p) {
    p = fract(p * float2(0.1031, 0.1130));
    p += dot(p, p.yx + 33.33);
    return fract((p.x + p.y) * p.x);
}

static float sfNoise(float2 p) {
    float2 i = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(sfHash(i), sfHash(i + float2(1, 0)), f.x),
               mix(sfHash(i + float2(0, 1)), sfHash(i + float2(1, 1)), f.x), f.y);
}

static float sfFold(float2 p) {
    return sfNoise(p) * 0.6 + sfNoise(p * 2.1 + 7.0) * 0.28 + sfNoise(p * 4.3 + 3.0) * 0.12;
}

/// Signed distance to a rounded box around the origin.
static float sfBox(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - halfSize + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

vertex float4 sfAuraVertex(uint id [[vertex_id]]) {
    return float4(id == 1 ? 3.0 : -1.0, id == 2 ? 3.0 : -1.0, 0.0, 1.0);
}

fragment float4 sfAuraFragment(float4 at [[position]], constant AuraUniforms &u [[buffer(0)]]) {
    float reach = u.reach, radius = u.radius, spread = u.spread, flow = u.flow, power = u.power, pulse = u.pulse;
    float2 position = at.xy / u.scale;
    float2 halfSize = max(u.size * 0.5 - reach, 1.0);
    float2 p = position - u.size * 0.5;
    float r = min(radius, min(halfSize.x, halfSize.y));
    float S = spread;

    float2 q = (p + 400.0) / (S * 1.5 + 60.0);
    float2 w = float2(sfFold(q + float2(flow * 0.31, -flow * 0.23)),
                      sfFold(q + float2(5.2 - flow * 0.27, 1.3 + flow * 0.19))) - 0.5;
    float raw = sfBox(p, halfSize, r);
    float d = sfBox(p + w * S * 0.9, halfSize, r);
    float e = max(min(d, raw + S * 0.35), 0.0);

    float rim = exp(-max(raw, 0.0) / (S * 0.055 + 2.0));
    float veil = smoothstep(0.22, 0.78, sfFold(q * 1.7 + w * 2.2 + float2(-flow * 0.4, flow * 0.33)));
    float g1 = exp(-e / (S * 0.26));
    float g2 = exp(-e / (S * 0.62));
    float g3 = exp(-e / (S * 1.5));
    float3 g = u.core.rgb * (rim * 0.95 + g1 * g1 * (0.25 + 0.6 * veil))
             + u.glow.rgb * (g1 * 0.55 + g2 * (0.18 + 0.8 * veil))
             + u.far.rgb * g3 * (0.5 + 0.75 * (1.0 - veil));

    // One wave of light leaving the box; pulse runs 0...1 and rests at 1.
    if (pulse > 0.0 && pulse < 1.0) {
        float x = (raw - (1.0 - pow(1.0 - pulse, 2.4)) * reach) / (12.0 + reach * 0.16 * pulse);
        g += mix(u.core.rgb, u.glow.rgb, 0.5) * exp(-x * x) * pow(1.0 - pulse, 1.7) * 0.9;
    }

    // Nearly dark inside the box: a ring of light, like the edge of an eclipse.
    g *= power * mix(0.05, 1.0, smoothstep(-S * 0.22 - 8.0, 0.0, raw));
    // Out before the edge of the view.
    float2 edge = u.size * 0.5 - abs(p);
    float out = clamp(min(edge.x, edge.y) / (reach * 0.95), 0.0, 1.0);
    g *= out * out * (3.0 - 2.0 * out);

    float3 light = 1.0 - exp(-g);
    float a = max(light.r, max(light.g, light.b));
    // Grain keeps the slow gradients free of bands; none where there is no light.
    light = clamp(light + (sfHash(at.xy) - 0.5) * 0.03 * smoothstep(0.0, 0.08, a), 0.0, 1.0);
    a = max(a, max(light.r, max(light.g, light.b)));
    return float4(light, a);
}
"""
