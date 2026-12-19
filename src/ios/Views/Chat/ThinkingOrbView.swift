//
//  ThinkingOrbView.swift
//  Minis
//
//  灰度圆点 3D 小球「正在思考」动画（Grok 质感）。
//  算法源自 ThinkingOrbs（MIT，github.com/haplollc/ThinkingOrbs，
//  其 globe 模式：经纬点阵球面 + 旋转倾斜投影 + 深度明暗 + z 排序），
//  在此精简改写，参数与安卓 ThinkingOrb.kt 一致。
//

import SwiftUI

/// 小球 + 「正在思考」灰字流光，无气泡。
struct ThinkingOrbLabel: View {
    var body: some View {
        HStack(spacing: 7) {
            ThinkingOrbView()
                .frame(width: 18, height: 18)
            TimelineView(.animation) { context in
                let t = context.date.timeIntervalSinceReferenceDate
                let phase = (sin(t * 2.2) + 1) / 2
                Text("正在思考")
                    .font(.system(size: 15, weight: .medium))
                    .foregroundStyle(
                        LinearGradient(
                            colors: [
                                Color.gray.opacity(0.45 + 0.35 * phase),
                                Color.gray.opacity(0.95),
                                Color.gray.opacity(0.45 + 0.35 * (1 - phase)),
                            ],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                    )
            }
        }
    }
}

struct ThinkingOrbView: View {
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        TimelineView(.animation) { context in
            Canvas { ctx, size in
                let t = context.date.timeIntervalSinceReferenceDate
                draw(ctx: ctx, size: size, t: t)
            }
        }
    }

    private func draw(ctx: GraphicsContext, size: CGSize, t: Double) {
        let side = Double(min(size.width, size.height))
        let cx = side / 2
        let cy = side / 2
        let radius = (side / 2) * 0.82
        let spin = 0.5
        let yaw = t * spin
        let tilt = 0.4 + 0.06 * sin(t * 0.35)
        let scan = t * (spin + (1.7 - spin) * 1.0)
        let rs = pow(side / 300, 0.6)
        let st = sin(tilt)
        let ct = cos(tilt)
        let sy = sin(yaw)
        let cyw = cos(yaw)

        struct Dot { let x: Double; let y: Double; let z: Double; let r: Double; let white: Double }
        var dots: [Dot] = []
        let latRings = 9.0
        let lonDensity = 18.0
        for li in 0...Int(latRings) {
            let lat = -Double.pi / 2 + (Double(li) / latRings) * Double.pi
            let cosLat = cos(lat)
            let sinLat = sin(lat)
            let lonCount = max(1, Int((abs(cosLat) * lonDensity + 0.5).rounded(.down)))
            for lj in 0..<lonCount {
                let lon = (Double(lj) / Double(lonCount)) * 2 * Double.pi
                let x = cosLat * cos(lon)
                let y = sinLat
                let z = cosLat * sin(lon)
                let x1 = x * cyw + z * sy
                let z1 = -x * sy + z * cyw
                let y1 = y * ct - z1 * st
                let z2 = y * st + z1 * ct
                let depth = (z2 + 1) / 2
                let d = atan2(sin(lon + t * spin - scan), cos(lon + t * spin - scan))
                let boost = exp(-(d * d) / 0.18) * max(0, z2)
                dots.append(Dot(
                    x: cx + x1 * radius,
                    y: cy - y1 * radius,
                    z: z2,
                    r: max(0.25, (0.5 + 1.1 * depth + 0.7 * boost) * rs),
                    white: 0.78 - 0.38 * depth
                ))
            }
        }
        dots.sort { $0.z < $1.z }
        for dot in dots {
            // white 为灰度值：浅色模式深点、深色模式反转为亮点
            let v = colorScheme == .dark ? 1 - dot.white : dot.white
            let rect = CGRect(x: dot.x - dot.r, y: dot.y - dot.r, width: dot.r * 2, height: dot.r * 2)
            ctx.fill(Path(ellipseIn: rect), with: .color(Color(white: v)))
        }
    }
}
