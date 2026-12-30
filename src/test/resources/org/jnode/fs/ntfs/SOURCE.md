# NTFS fixtures from third parties

| Fixture | Origin | Licence |
|---|---|---|
| `xways-sample.mft.gz` | `MFT.Test/TestFiles/xw/$MFT` from <https://github.com/EricZimmerman/MFT>, a sample `$MFT` written by X-Ways. MD5 of the uncompressed file: `d91e0fcff6efa739bb8d9beaf38bcb7e`. | MIT, Copyright (c) Eric R. Zimmerman 2027 (as given in the repository's `LICENSE`) |

`nist-hacking-case.mft.gz` is described in `NTFSMasterFileTableSweepTest`. The `$LogFile` fixtures are described in
`logfile/SOURCE.md`.

`ntfs-dedup.raw.gz` and `ntfs-dedup.sha256` are not from a third party: `scripts/build-dedup.py` makes them.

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
