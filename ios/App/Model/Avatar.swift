import Foundation
import UIKit

/// A square of at most 512 px, oriented, and a JPEG of at most 256 KB.
enum Avatar {
    struct Invalid: Error {}

    static func crop(_ data: Data) throws -> UIImage {
        guard let source = UIImage(data: data), source.size.width > 0, source.size.height > 0 else { throw Invalid() }
        let size = min(source.size.width, source.size.height)
        let side = min(512, size)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(x: 0, y: 0, width: side, height: side))
            let scale = side / size
            let width = source.size.width * scale, height = source.size.height * scale
            // UIImage.draw applies the EXIF orientation.
            source.draw(in: CGRect(x: (side - width) / 2, y: (side - height) / 2, width: width, height: height))
        }
    }

    static func jpeg(_ image: UIImage) throws -> Data {
        var quality: CGFloat = 0.92
        while quality >= 0.32 {
            if let data = image.jpegData(compressionQuality: quality), data.count <= 256 * 1024 { return data }
            quality -= 0.1
        }
        throw Invalid()
    }
}
