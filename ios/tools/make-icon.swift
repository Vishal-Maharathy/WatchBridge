// Renders the iOS app icon: swift tools/make-icon.swift WatchBridge/Assets.xcassets/AppIcon.appiconset/AppIcon.png
import AppKit
import CoreGraphics

let size = 1024
let out = CommandLine.arguments[1]
let cs = CGColorSpace(name: CGColorSpace.sRGB)!
let ctx = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0,
                    space: cs, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
// Flip to a top-left origin and map the watch icon's 108-unit canvas (cropped to 16…92) onto 1024 px.
ctx.translateBy(x: 0, y: CGFloat(size)); ctx.scaleBy(x: 1, y: -1)
func c(_ hex: UInt32, _ a: CGFloat = 1) -> CGColor {
    CGColor(srgbRed: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255, alpha: a)
}

// Background: deep radial gradient.
let bg = CGGradient(colorsSpace: cs, colors: [c(0x2C2C38), c(0x0A0A0E)] as CFArray, locations: [0, 1])!
ctx.drawRadialGradient(bg, startCenter: CGPoint(x: 512, y: 380), startRadius: 0,
                       endCenter: CGPoint(x: 512, y: 380), endRadius: 820, options: [.drawsAfterEndLocation])

let s: CGFloat = 1024 / 86, o: CGFloat = 11
func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: (x - o) * s, y: (y - o - 0.5) * s) }

// Faint activity-ring arcs behind the heart (lime, pink, cyan).
for (i, col) in [c(0xB4FF39, 0.55), c(0xFF4F70, 0.55), c(0x39DCFF, 0.55)].enumerated() {
    let r = CGFloat(440 - i * 42)
    ctx.setStrokeColor(col.copy(alpha: 0.10)!); ctx.setLineWidth(26)
    ctx.addArc(center: CGPoint(x: 512, y: 512), radius: r, startAngle: 0, endAngle: .pi * 2, clockwise: false)
    ctx.strokePath()
    ctx.setStrokeColor(col); ctx.setLineWidth(26); ctx.setLineCap(.round)
    ctx.addArc(center: CGPoint(x: 512, y: 512), radius: r, startAngle: -.pi / 2,
               endAngle: -.pi / 2 + .pi * 2 * [0.78, 0.62, 0.48][i], clockwise: false)
    ctx.strokePath()
}

// Heart (same curve as the watch launcher icon).
let heart = CGMutablePath()
heart.move(to: p(54, 76))
heart.addCurve(to: p(31, 46), control1: p(54, 76), control2: p(31, 62))
heart.addCurve(to: p(43.6, 33), control1: p(31, 38.5), control2: p(36.8, 33))
heart.addCurve(to: p(54, 39.4), control1: p(48.2, 33), control2: p(52, 35.6))
heart.addCurve(to: p(64.4, 33), control1: p(56, 35.6), control2: p(59.8, 33))
heart.addCurve(to: p(77, 46), control1: p(71.2, 33), control2: p(77, 38.5))
heart.addCurve(to: p(54, 76), control1: p(77, 62), control2: p(54, 76))
heart.closeSubpath()

// Glow, then a vertical gradient fill.
ctx.saveGState()
ctx.setShadow(offset: .zero, blur: 90, color: c(0xFF3B5C, 0.75))
ctx.addPath(heart); ctx.setFillColor(c(0xFF3B5C)); ctx.fillPath()
ctx.restoreGState()
ctx.saveGState()
ctx.addPath(heart); ctx.clip()
let hg = CGGradient(colorsSpace: cs, colors: [c(0xFF6A7F), c(0xE8173F)] as CFArray, locations: [0, 1])!
ctx.drawLinearGradient(hg, start: p(54, 33), end: p(54, 76), options: [])
ctx.restoreGState()

// Pulse line.
let pulse = CGMutablePath()
pulse.move(to: p(34, 52))
[p(45, 52), p(49, 44), p(55, 60), p(59, 50), p(74, 50)].forEach { pulse.addLine(to: $0) }
ctx.addPath(pulse)
ctx.setStrokeColor(c(0xFFFFFF)); ctx.setLineWidth(3.4 * s); ctx.setLineCap(.round); ctx.setLineJoin(.round)
ctx.strokePath()

let img = ctx.makeImage()!
let rep = NSBitmapImageRep(cgImage: img)
try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: out))
print("wrote \(out)")
