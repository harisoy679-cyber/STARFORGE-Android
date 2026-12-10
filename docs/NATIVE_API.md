# STARFORGE Native API — Proposed Contract

This document defines the boundary before DSS code is integrated. It is not yet a wrapper around DSS.

## Kotlin-facing operations

Planned JNI operations:

- `createSession(configJson): Long`
- `addLightFrame(session, uriOrPath): Boolean`
- `addDarkFrame(session, uriOrPath): Boolean`
- `addFlatFrame(session, uriOrPath): Boolean`
- `addBiasFrame(session, uriOrPath): Boolean`
- `analyzeFrames(session): String`
- `startStacking(session, outputPath): Boolean`
- `cancel(session): Boolean`
- `getProgress(session): String`
- `destroySession(session): Unit`

The first implementation should avoid returning image buffers across JNI. Use app-private temporary/output files and small JSON status objects.

## Required behavior

- Never block the Android UI thread.
- Run long work on a native worker thread.
- Support cancellation and cleanup after exceptions.
- Report progress in stable stages: loading, star analysis, registration, calibration, integration, writing output.
- Bound memory use and release decoded frames as soon as possible.
- Validate input format and available storage before starting.
- Do not silently downsample source frames.
- Preserve source files; write results to a separate destination.

## Initial output targets

- 16-bit TIFF as the first high-quality output target.
- FITS after confirming the selected DSS output path and CFITSIO Android support.
- JPEG only as an optional preview/export format, not the master output.

## Error model

Return structured error codes and human-readable messages. Never allow C++ exceptions to cross JNI. Catch all exceptions inside the native boundary.
