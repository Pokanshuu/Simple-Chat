//! Image header sniffing / media-type legality / dimension guard migrated from
//! data/ApiImage.kt (pure JVM-testable parts).
//!
//! Rust owns:
//! - `detect`: JPEG/PNG/GIF87a/89a/WEBP(RIFF..WEBP)/BMP/TIFF(II*/MM*)/ISO-BMFF
//!   HEIF+AVIF brands; unknown otherwise; service-supported formats expose a
//!   MIME (jpeg/png/gif/webp), unsupported-but-decodable formats map to null.
//! - `media_type_of`: detected MIME, else the declared MIME if it is one of the
//!   four legal values, else image/jpeg.
//! - `legal_media_type`: trim+lowercase; only jpeg/png/gif/webp pass, fallback
//!   image/jpeg (protocol enum guard).
//! - `exceeds_dimension_limit`: width/height ≤0 → true; side >4096 → true;
//!   width*height (Long) > 30,000,000 → true.
//! Android `prepare` (bounded Bitmap decode + JPEG encode) stays in Kotlin; it
//! still validates actual pixel data/profiles/container features.

pub const API_IMAGE_MAX_SIDE: i32 = 1600;
pub const MAX_IMAGE_SIDE: i32 = 4096;
pub const MAX_IMAGE_PIXELS: i64 = 30_000_000;

const DECLARED_MIMES: &[&str] = &["image/jpeg", "image/png", "image/gif", "image/webp"];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImageFormat {
    Jpeg,
    Png,
    Gif,
    Webp,
    Bmp,
    Tiff,
    Heif,
    Avif,
    Unknown,
}

impl ImageFormat {
    pub fn name(self) -> &'static str {
        match self {
            ImageFormat::Jpeg => "JPEG",
            ImageFormat::Png => "PNG",
            ImageFormat::Gif => "GIF",
            ImageFormat::Webp => "WEBP",
            ImageFormat::Bmp => "BMP",
            ImageFormat::Tiff => "TIFF",
            ImageFormat::Heif => "HEIF",
            ImageFormat::Avif => "AVIF",
            ImageFormat::Unknown => "UNKNOWN",
        }
    }

    pub fn mime(self) -> Option<&'static str> {
        match self {
            ImageFormat::Jpeg => Some("image/jpeg"),
            ImageFormat::Png => Some("image/png"),
            ImageFormat::Gif => Some("image/gif"),
            ImageFormat::Webp => Some("image/webp"),
            _ => None,
        }
    }
}

fn starts_with(bytes: &[u8], at: usize, needle: &[u8]) -> bool {
    bytes.len() >= at + needle.len() && &bytes[at..at + needle.len()] == needle
}

pub fn detect(bytes: &[u8]) -> ImageFormat {
    if bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
        return ImageFormat::Jpeg;
    }
    if bytes.len() >= 8 && bytes[0] == 0x89 && starts_with(bytes, 1, b"PNG") {
        return ImageFormat::Png;
    }
    if bytes.len() >= 6 && (starts_with(bytes, 0, b"GIF87a") || starts_with(bytes, 0, b"GIF89a")) {
        return ImageFormat::Gif;
    }
    if bytes.len() >= 12 && starts_with(bytes, 0, b"RIFF") && starts_with(bytes, 8, b"WEBP") {
        return ImageFormat::Webp;
    }
    if bytes.len() >= 2 && starts_with(bytes, 0, b"BM") {
        return ImageFormat::Bmp;
    }
    if bytes.len() >= 4 && (starts_with(bytes, 0, b"II*\0") || starts_with(bytes, 0, b"MM\0*")) {
        return ImageFormat::Tiff;
    }
    if bytes.len() >= 12 && starts_with(bytes, 4, b"ftyp") {
        let brand = &bytes[8..12];
        if matches!(
            brand,
            b"heic" | b"heix" | b"hevc" | b"hevx" | b"heim" | b"heis" | b"mif1" | b"msf1"
        ) {
            return ImageFormat::Heif;
        }
        if matches!(brand, b"avif" | b"avis") {
            return ImageFormat::Avif;
        }
    }
    ImageFormat::Unknown
}

pub fn legal_media_type(mime: &str) -> &'static str {
    let normalized = mime.trim().to_lowercase();
    match DECLARED_MIMES.iter().find(|candidate| **candidate == normalized) {
        Some(found) => found,
        None => "image/jpeg",
    }
}

pub fn media_type_of(bytes: &[u8], declared: &str) -> &'static str {
    if let Some(mime) = detect(bytes).mime() {
        return mime;
    }
    legal_media_type(declared)
}

pub fn exceeds_dimension_limit(width: i32, height: i32) -> bool {
    if width <= 0 || height <= 0 {
        return true;
    }
    if width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE {
        return true;
    }
    (width as i64) * (height as i64) > MAX_IMAGE_PIXELS
}

#[cfg(test)]
mod tests {
    use super::*;

    fn png() -> Vec<u8> {
        vec![0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D]
    }

    fn jpeg() -> Vec<u8> {
        vec![0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46]
    }

    fn webp() -> Vec<u8> {
        b"RIFF\0\0\0\0WEBP".to_vec()
    }

    fn iso_bmff(brand: &[u8; 4]) -> Vec<u8> {
        let mut out = vec![0, 0, 0, 0x18];
        out.extend_from_slice(b"ftyp");
        out.extend_from_slice(brand);
        out.extend_from_slice(&[0, 0, 0, 0]);
        out
    }

    #[test]
    fn detects_service_formats_and_unsupported_containers() {
        assert_eq!(detect(&jpeg()), ImageFormat::Jpeg);
        assert_eq!(detect(&png()), ImageFormat::Png);
        assert_eq!(detect(b"GIF87a...."), ImageFormat::Gif);
        assert_eq!(detect(b"GIF89a...."), ImageFormat::Gif);
        assert_eq!(detect(&webp()), ImageFormat::Webp);
        assert_eq!(detect(b"BM...."), ImageFormat::Bmp);
        assert_eq!(detect(b"II*\0"), ImageFormat::Tiff);
        assert_eq!(detect(b"MM\0*"), ImageFormat::Tiff);
        assert_eq!(detect(&iso_bmff(b"heic")), ImageFormat::Heif);
        assert_eq!(detect(&iso_bmff(b"mif1")), ImageFormat::Heif);
        assert_eq!(detect(&iso_bmff(b"avif")), ImageFormat::Avif);
        assert_eq!(detect(b"not an image"), ImageFormat::Unknown);
        assert_eq!(detect(&[]), ImageFormat::Unknown);
        assert_eq!(detect(b"\x89PN"), ImageFormat::Unknown);
        // JPEG requires all three leading bytes; PNG requires the full 8-byte probe.
        assert_eq!(detect(b"\xFF\xD8"), ImageFormat::Unknown);
        assert_eq!(detect(b"\x89PNG"), ImageFormat::Unknown);
        assert_eq!(ImageFormat::Jpeg.mime(), Some("image/jpeg"));
        assert_eq!(ImageFormat::Heif.mime(), None);
    }

    #[test]
    fn media_type_follows_content_then_declared_then_jpeg() {
        assert_eq!(media_type_of(&png(), "image/jpeg"), "image/png");
        assert_eq!(media_type_of(&jpeg(), ""), "image/jpeg");
        assert_eq!(media_type_of(&webp(), "image/png"), "image/webp");
        // Unknown content falls back to declared when legal, else jpeg.
        assert_eq!(media_type_of(b"raw", "  IMAGE/GIF "), "image/gif");
        assert_eq!(media_type_of(b"raw", "image/heic"), "image/jpeg");
        assert_eq!(media_type_of(b"raw", ""), "image/jpeg");
        // Supported-but-unsupported-container content falls back to declared (then legal guard).
        assert_eq!(media_type_of(b"BM....", "image/png"), "image/png");
        assert_eq!(media_type_of(b"BM....", "image/bmp"), "image/jpeg");
        assert_eq!(legal_media_type("image/jpg"), "image/jpeg");
        assert_eq!(legal_media_type(" IMAGE/WEBP "), "image/webp");
        assert_eq!(legal_media_type("image/gif"), "image/gif");
        assert_eq!(legal_media_type("image/png"), "image/png");
        assert_eq!(legal_media_type(""), "image/jpeg");
    }

    #[test]
    fn dimension_limits_include_overflow_and_nonpositive() {
        assert!(!exceeds_dimension_limit(4096, 1));
        assert!(!exceeds_dimension_limit(1, 4096));
        assert!(exceeds_dimension_limit(4097, 1));
        assert!(exceeds_dimension_limit(1, 4097));
        assert!(!exceeds_dimension_limit(4096, 4096)); // max legal square (16.7M pixels)
        assert!(exceeds_dimension_limit(4096, 4097));
        assert!(exceeds_dimension_limit(0, 100));
        assert!(exceeds_dimension_limit(100, 0));
        assert!(exceeds_dimension_limit(-1, 100));
        // 32-bit overflow in width*height must not hide an oversized image.
        assert!(exceeds_dimension_limit(1_000_000, 1_000_000));
        assert!(exceeds_dimension_limit(i32::MAX, i32::MAX));
    }
}
