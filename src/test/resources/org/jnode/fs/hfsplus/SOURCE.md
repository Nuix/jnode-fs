# HFS+ fixtures

| Fixture | Origin | Licence |
|---|---|---|
| `multi-leaf-root.dmg.gz` | Made for this project on macOS (2026-12-15) with `hdiutil create -size 16m -fs HFS+ -volname T`: 300 two-byte files `afile<n>.txt` and `Zfile<n>.txt`, and `orig.txt` (12 bytes) with a hard link `link.txt`, all in the root folder, so that the root folder's 304 records span many leaf nodes (about 25) of a two-level catalog B-tree. MD5 of the uncompressed image: `12a376407284d482efabfac8eeed3416`. | Made for this project; no third-party content |

The other images in this directory predate this file and are described in the tests that use them.
