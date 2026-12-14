# STARFORGE DNG compatibility

## Decoder stack

STARFORGE uses LibRaw 0.22.3 for RAW/DNG decoding. The Android build enables:

- libjpeg-turbo 3.1.3 for JPEG/lossy-compressed DNG payloads.
- zlib for Deflate-compressed DNG payloads.
- 16-bit RGB output with a linear transfer curve for calibration and stacking.

DNG routing checks the display filename, the provider MIME type, and the TIFF IFD0 DNGVersion tag. This handles Android Storage Access Framework providers that hide the original filename or return a generic MIME type.

## CI compatibility corpus

The DNG decoder smoke test checks:

- Synthetic 12-bit Bayer DNG.
- Ricoh GR III camera-native Bayer DNG.
- DJI Mavic 3 Pro DNG.
- Apple iPhone 12 Pro ProRAW linear DNG.

The CI smoke test verifies that LibRaw returns a non-empty 16-bit RGB bitmap. It does not prove identical color rendering to the camera vendor's software, and it does not cover every manufacturer, compression mode, or DNG revision.

## Known limits

No application can honestly promise support for every file carrying a .dng extension. DNG allows multiple encodings and optional extensions. LibRaw documents support for common Bayer/linear, 16-bit integer and floating-point DNG, with zlib and libjpeg needed for Deflate and lossy compression.

DNG 1.7 JPEG-XL compression and Enhanced DNG frames require Adobe DNG SDK 1.7.x / 1.6+ integration in LibRaw. The SDK is not bundled in this repository because its separate Adobe license must be reviewed before redistribution. Rare 8-bit or application-generated intermediate DNG variants may also need that SDK.

When a file is not decodable, STARFORGE should report a clear decoder error rather than silently treating it as an ordinary bitmap. Add new CC0 camera samples to the CI corpus when compatibility gaps are reported.
