//
//  ChatColors.swift
//  Minis - chat page (AIChatView)
//
//  ChatColors: the chat UI's color palette (system colors, light / dark).
//
//  Map of the AIChatView files: AIChatView/AIChatView.swift.
//

import AVFoundation
import AVKit
import Combine
import PhotosUI
import QuickLook
import QuickLook
import SwiftUI
import UIKit
import UniformTypeIdentifiers
import WebKit

// MARK: - Skin presets [SKIN-261230]

/// iOS mirror of Android's ThemePreset: same six skins, same authored colours,
/// classic default unchanged. Stored by string id under "themePreset" (same
/// key name as Android's pref) so inserting a skin later cannot shift a
/// saved choice. Unknown values fall back to classic.
enum SkinPreset: String, CaseIterable, Identifiable {
    case classic, obsidian, paper, bamboo, neon, mono

    static let storageKey = "themePreset"

    static var current: SkinPreset {
        SkinPreset(rawValue: UserDefaults.standard.string(forKey: storageKey) ?? "") ?? .classic
    }

    var id: String { rawValue }

    var name: String {
        switch self {
        case .classic: return "经典"
        case .obsidian: return "曜石"
        case .paper: return "宣纸"
        case .bamboo: return "青竹"
        case .neon: return "霓虹"
        case .mono: return "纯粹"
        }
    }

    var tagline: String {
        switch self {
        case .classic: return "原版配色，升级后外观不变"
        case .obsidian: return "冷调靛蓝 · 深色最耐看"
        case .paper: return "米白宣纸 · 朱砂点点"
        case .bamboo: return "护眼青绿 · 久看不累"
        case .neon: return "紫调赛博 · 年轻带劲"
        case .mono: return "黑白无彩 · 极简到底"
        }
    }

    // Authored colours as (light, dark) hex, identical to Android SkinSpec.
    private var accentHex: (UInt32, UInt32) {
        switch self {
        case .classic: return (0x19B3BF, 0x6A94CE)
        case .obsidian: return (0x3B5BDB, 0x8CA0FF)
        case .paper: return (0xA63A2B, 0xE2917E)
        case .bamboo: return (0x2C7A56, 0x6FD39E)
        case .neon: return (0x6126F0, 0xA868FF)
        case .mono: return (0x111111, 0xF5F5F5)
        }
    }

    private var bgHex: (UInt32, UInt32) {
        switch self {
        case .classic: return (0xF2F2F7, 0x000000)
        case .obsidian: return (0xF6F7FB, 0x0A0B0F)
        case .paper: return (0xFBF7F0, 0x14110D)
        case .bamboo: return (0xF4F8F4, 0x08130E)
        case .neon: return (0xF4F1FC, 0x07060C)
        case .mono: return (0xFFFFFF, 0x000000)
        }
    }

    private var cardHex: (UInt32, UInt32) {
        switch self {
        case .classic: return (0xFFFFFF, 0x1C1C1E)
        case .obsidian: return (0xFFFFFF, 0x14161D)
        case .paper: return (0xFFFDF8, 0x1E1A14)
        case .bamboo: return (0xFFFFFF, 0x122019)
        case .neon: return (0xFFFFFF, 0x131022)
        case .mono: return (0xF7F7F7, 0x141414)
        }
    }

    private var textHex: (UInt32, UInt32) {
        switch self {
        case .classic: return (0x000000, 0xFFFFFF)
        case .obsidian: return (0x14161C, 0xF2F4FA)
        case .paper: return (0x221D18, 0xF3ECE1)
        case .bamboo: return (0x12201A, 0xEAF4EE)
        case .neon: return (0x1A1526, 0xF4F1FF)
        case .mono: return (0x0A0A0A, 0xFAFAFA)
        }
    }

    private var bubbleHex: (UInt32, UInt32) {
        switch self {
        case .classic: return (0x787880, 0x2F3A5C)
        case .obsidian: return (0xE6EAFB, 0x232A47)
        case .paper: return (0xF0E4D2, 0x332A1F)
        case .bamboo: return (0xDCEFE3, 0x1E3A2C)
        case .neon: return (0xE7DEFB, 0x2A1A52)
        case .mono: return (0xEFEFEF, 0x262626)
        }
    }

    private static func uiColor(_ hex: UInt32, alpha: CGFloat = 1) -> UIColor {
        UIColor(
            red: CGFloat((hex >> 16) & 0xFF) / 255,
            green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255,
            alpha: alpha
        )
    }

    /// Dynamic light/dark colour for an authored pair.
    private func dynamic(_ pair: (UInt32, UInt32), alpha: CGFloat = 1) -> Color {
        Color(UIColor { traits in
            Self.uiColor(traits.userInterfaceStyle == .dark ? pair.1 : pair.0, alpha: alpha)
        })
    }

    var accent: Color { dynamic(accentHex) }

    /// Black or white for content sitting ON the accent, picked by actual
    /// WCAG contrast ratio (mirrors Android ThemePreset.contentOn; a fixed
    /// luminance cutoff chose white over several dark-mode accents).
    var onAccent: Color {
        Color(UIColor { traits in
            let hex = traits.userInterfaceStyle == .dark ? self.accentHex.1 : self.accentHex.0
            func luminance(_ hex: UInt32) -> CGFloat {
                func linear(_ channel: UInt32) -> CGFloat {
                    let v = CGFloat(channel) / 255
                    return v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
                }
                return 0.2126 * linear((hex >> 16) & 0xFF)
                    + 0.7152 * linear((hex >> 8) & 0xFF)
                    + 0.0722 * linear(hex & 0xFF)
            }
            let bg = luminance(hex)
            let blackContrast = (bg + 0.05) / 0.05
            let whiteContrast = 1.05 / (bg + 0.05)
            return blackContrast >= whiteContrast ? .black : .white
        })
    }
    var background: Color { dynamic(bgHex) }
    var card: Color { dynamic(cardHex) }
    var text: Color { dynamic(textHex) }
    var bubble: Color { dynamic(bubbleHex) }

    /// Fixed (non-dynamic) swatch colours for the settings picker.
    func swatches(dark: Bool) -> [Color] {
        [bgHex, cardHex, accentHex].map { Color(Self.uiColor(dark ? $0.1 : $0.0)) }
    }
}

// MARK: - Color Palette (clean light theme)

enum ChatColors {
    private static var skin: SkinPreset { SkinPreset.current }
    private static var isClassic: Bool { skin == .classic }

    static var background: Color {
        isClassic ? Color(UIColor.systemBackground) : skin.background
    }
    static var secondaryBg: Color {
        isClassic ? Color(UIColor.secondarySystemBackground) : skin.card
    }
    static var inputIconBg: Color {
        isClassic ? Color(UIColor.secondarySystemBackground) : skin.card
    }
    static var inputIconBorder: Color {
        isClassic
            ? Color(UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0.35, alpha: 1) : UIColor(white: 0, alpha: 0) })
            : skin.text.opacity(0.12)
    }
    static var inputBg: Color {
        isClassic
            ? Color(UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0.12, alpha: 1) : .white })
            : skin.card
    }
    static var inputBorder: Color {
        isClassic ? Color(UIColor.separator) : skin.text.opacity(0.16)
    }
    static var primaryText: Color {
        isClassic ? Color(UIColor.label) : skin.text
    }
    static var secondaryText: Color {
        isClassic ? Color(UIColor.secondaryLabel) : skin.text.opacity(0.62)
    }
    static var tertiaryText: Color {
        isClassic ? Color(UIColor.tertiaryLabel) : skin.text.opacity(0.38)
    }
    static var userBubble: Color {
        isClassic ? Color(UIColor.tertiarySystemFill) : skin.bubble
    }
    static var toolBg: Color {
        isClassic ? Color(UIColor.tertiarySystemGroupedBackground) : skin.card
    }
    static var toolBorder: Color {
        isClassic ? Color(UIColor.separator).opacity(0.5) : skin.text.opacity(0.10)
    }
    static var accent: Color {
        isClassic ? Color(UIColor.label) : skin.accent
    }
    /// Foreground on accent/sendButton backgrounds. Classic keeps the
    /// systemBackground inverse; skins use WCAG-picked black/white.
    static var onAccent: Color {
        isClassic ? Color(UIColor.systemBackground) : skin.onAccent
    }
    static var sendButton: Color {
        isClassic ? Color(UIColor.label) : skin.accent
    }
    static var sendButtonDisabled: Color {
        isClassic ? Color(UIColor.quaternaryLabel) : skin.text.opacity(0.18)
    }
}
