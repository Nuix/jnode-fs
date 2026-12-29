# HFS+ fixtures

| Fixture | Origin | Licence |
|---|---|---|
| `multi-leaf-root.dmg.gz` | Made for this project on macOS (2026-12-15) with `hdiutil create -size 16m -fs HFS+ -volname T`: 300 two-byte files `afile<n>.txt` and `Zfile<n>.txt`, and `orig.txt` (12 bytes) with a hard link `link.txt`, all in the root folder, so that the root folder's 304 records span many leaf nodes (about 25) of a two-level catalog B-tree. MD5 of the uncompressed image: `12a376407284d482efabfac8eeed3416`. | Made for this project; no third-party content |
| `fork-compressed-chunks.dmg.gz` | Made for this project on macOS (2026-12-29) with `hdiutil create -size 8m -fs HFS+ -volname forkchunks -layout NONE`: generated numbered text and random bytes, compressed in the resource fork. `lzvn-*` were compressed by `ditto --hfsCompression` (decmpfs type 8); `zlib-*` (type 4) were written by a script, with incompressible chunks stored uncompressed behind a 0xff marker. macOS reads all four back with the MD5s in `ForkCompressionReadTest`. MD5 of the uncompressed image: `44bcc2206918ccd54cb1c9f16233740d`. | Made for this project; no third-party content |
| `lzvn-fork-short-tails.dmg.gz` | Made for this project on macOS (2026-12-29) with `hdiutil create -size 2m -fs HFS+ -volname forktails -layout NONE`: generated text of 64 KiB and 1, 3, 6 or 7 bytes, compressed by `ditto --hfsCompression` (decmpfs type 8), so that the last chunk of each file holds only those bytes. macOS reads all four back with the MD5s in `LzvnForkShortTailTest`. MD5 of the uncompressed image: `445f414e2b8b0e8cf196104b38d56439`. | Made for this project; no third-party content |

The other images in this directory predate this file and are described in the tests that use them.
