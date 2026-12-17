# Dependencies and native source builds

The extraction retains Commons Compress/XZ (through the current Store module),
7-Zip-JBinding-4Android and zstd runtime packaging. The original ext/lwext4 source
and its license are retained under vault-android/src/main/cpp/third_party/lwext4;
the packaged license is under src/main/assets/licenses. JNI class/load names and
CMake/Termux build paths are unchanged in semantics. No precompiled .so is added
by this extraction.

7-Zip and zstd use the existing upstream AAR packaging. F-Droid source-build and
all ABI/toolchain review remain required; native compilation was exercised only
with the available Termux ARM64 toolchain. Android-compatible parser/mount APIs
still use Android Uri and Store's current Android contracts. Desktop/iOS migration
must preserve metadata, random access and mutation/recovery semantics.
Original libinfinivault code is licensed under MIT (LICENSE.md). Bundled
lwext4 code retains its GPL-2.0 license and notice.

## Archive cache location

`ArchiveStorageProvider` accepts an optional host-supplied `cacheRootProvider`
for the reusable archive cache. Without one, Vault uses a private
`context.cacheDir/archive-cache` directory. The isolated `customCacheDir`
parameter remains reserved for transaction scratch and tests; it is not the
application's reusable cache policy.

## Bounded selected-entry import

`ArchiveReader.catalogForImport` lists members without expanding every native
RAR/ARJ/CAB payload for integrity verification. It retains header warnings;
`openImportEntry(..., maxBytes, ..., device)` verifies the selected native member
and checks each extracted block against the budget before staging it. Other
readers return bounded owned streams. Skip also counts toward the byte budget;
mark/reset is disabled. Existing browser catalog/verification behavior is unchanged.
Callers must close streams and own catalog/whole-set limits and scratch cleanup.
Actual positional block devices can be passed for archive indexing and reads;
`getEntryBlockDevice` exposes native entry windows where supported, without
claiming random access for decompressed entries. Source handles remain caller-owned
when supplied through a non-owning wrapper.

The portable disc module's `NrgImage.Source` accepts known size plus positional
`readAt` without an Android dependency. Inspection reads footer/metadata rather
than scanning track data, and normalization copies selected track extents to new
files. Caller retains source ownership. Output budget includes generated CUE;
failed new output is removed. See README for supported Nero CD modes and limits.

Raw AR/TAR/CPIO entry windows use the consumed physical input position after
buffering. In Commons Compress 1.27.1 the CPIO parser's own byte count omits
filename NUL terminators; it must not be used as an archive offset. Regression
fixtures cover the second member in all four CPIO header encodings, including
alignment and checksum handling.

`DiscFavoriteExport.convert` accepts an optional caller-owned `SourceReader` that opens a bounded `(File identity, offset, length)` stream. File identities may be sparse metadata scaffolds; the caller owns storage resolution. Conversion reads one raw track to scratch, reports `Reading track N of T`, encodes/extracts it, and releases that raw scratch before reading the next track. TOC conversion uses metadata-only windows and swaps big-endian CDDA samples before encoding. The original local-file overload remains available. No external source is written.

`DiscFavoriteExport.DataReady` receives the complete CUE and exact `PendingAudio` frame counts after every data track is atomically complete, before audio encoding. Conversion processes data first while preserving physical track numbering and the original CUE order/indices. Each generated media file publishes from `.part` by atomic rename so readers never see half an encoded track. The caller owns early playback registration and cancellation cleanup.

7z entry streaming opens the indexed member directly and batches adjacent remote compressed reads. A solid block can still require decoding its preceding members. The seekable view for sequential archive members streams decoded output through a bounded-memory pipe and keeps up to a 512 MiB decoded prefix in a temporary host-selected cache file, with a 1 GiB aggregate budget and free-space reserve. Later random reads within that prefix use the spool instead of replaying decompression; the first distant read still has to decode preceding data. The portable CloneCD adapter also offers a TOC-only CUE conversion using the declared indices and IMG geometry, for consumers that can omit SUB.

DiscFavoriteExport now retains raw Mode-1/Mode-2 sector bytes and sector modes
when splitting data and CDDA. CUE inputs can reference several source files.
The generated ZIP uses STORE entries with explicit CRC and length. Descriptor
metadata, track numbers, indexes and declared gaps are carried into the new CUE.
Unsupported sector layouts fail conversion so the host can retain the original.

CHD encoding uses CharlesThobe/chdman at the exact third_party/chdman gitlink
(64e7213902c24e02f44ff9c3cf66ac8c4a8fdc05, MAME 0.238). Its bundled FLAC,
zlib, LZMA, Expat and utf8proc sources are built with the encoder. App-owned
source-view rules remove the desktop libutil link and compile FLAC with O2.
Upstream licensing and corresponding source remain in the submodule. The
encoder reads host-owned scratch files and verifies each completed CHD.
