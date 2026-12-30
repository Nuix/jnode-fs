# NTFS fixtures from third parties

| Fixture | Origin | Licence |
|---|---|---|
| `xways-sample.mft.gz` | `MFT.Test/TestFiles/xw/$MFT` from <https://github.com/EricZimmerman/MFT>, a sample `$MFT` written by X-Ways. MD5 of the uncompressed file: `d91e0fcff6efa739bb8d9beaf38bcb7e`. | MIT, Copyright (c) Eric R. Zimmerman 2027 (as given in the repository's `LICENSE`) |

`nist-hacking-case.mft.gz` is described in `NTFSMasterFileTableSweepTest`. The `$LogFile` fixtures are described in
`logfile/SOURCE.md`.

`ntfs-dedup.raw.gz` and `ntfs-dedup.sha256` are not from a third party: `scripts/build-dedup.py` makes them.
`dedup-w2025.sha256` lists the hashes from the manifest of an image that is not in this repository, as it has no stated
licence. `NTFSDedupWindowsImageTest` says where to get it.

The short reparse format 0x0201 was checked by hand against the `$MFT` and the chunk store in `TEST` of
<https://github.com/7h3kn0w3r/DedupInspector> (commit `25c1bd5e37d65c8d4e8b055cddc03214bc499903`), which is not in this
repository for the same reason: 165 files, whose reparse points match their CRC-32 and whose 1,412 chunks match their hashes.

## MIT notice for `xways-sample.mft.gz`

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit
persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
