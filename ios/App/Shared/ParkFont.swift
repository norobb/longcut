// National Park and the colours, for the app and the widget extension.
import CoreText
import SwiftUI

extension Tone {
    var color: Color {
        Color(uiColor: UIColor { UIColor(hex: hex($0.userInterfaceStyle == .dark)) })
    }
}

extension UIColor {
    convenience init(hex: UInt32) {
        self.init(red: CGFloat(hex >> 16 & 255) / 255, green: CGFloat(hex >> 8 & 255) / 255, blue: CGFloat(hex & 255) / 255, alpha: 1)
    }
}

/// National Park at its size for the standard text setting, not yet scaled, or at a `size` of its own.
func parkFont(_ style: UIFont.TextStyle, _ weight: Int, size: CGFloat? = nil) -> UIFont {
    let base = UIFont.preferredFont(forTextStyle: style, compatibleWith: UITraitCollection(preferredContentSizeCategory: .large)).pointSize
    let descriptor = UIFontDescriptor(fontAttributes: [
        .name: "NationalPark-Regular",
        UIFontDescriptor.AttributeName(rawValue: kCTFontVariationAttribute as String): [0x77676874: weight],  // 'wght'
    ])
    return UIFont(descriptor: descriptor, size: size ?? base)
}
