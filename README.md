# libinfinivault

## Reproducible standalone build

Install JDK 17 or 21, Python 3, Android SDK platform 36/build tools 35.0.0,
and (for JNI modules) NDK 27.2.12479018/CMake 3.22.1. Set `ANDROID_HOME` or
this checkout's untracked `local.properties`. The checked-in Gradle 9.7.1 wrapper
is verified by its distribution SHA-256.

```sh
python3 scripts/fetch-dependencies.py
./gradlew :vault-android:testDebugUnitTest :vault-android:assembleDebug
```

The lock includes only this library's required source dependencies, including
transitive dependencies. Fetching checks pin agreement and refuses to overwrite
local changes. `python3 scripts/fetch-dependencies.py --check` checks revisions.
No application checkout is required. CI uses the same commands from a fresh clone.


Runtime discovery: [handler schema, registration, linked dependencies and limits](CAPABILITIES.md).

Structural extraction from gretchycat/infinifolder at 9233495.
Implementation ownership and validation are recorded in SOURCE_PROVENANCE.md.

Build using JDK 17+ and Gradle 9.7.1. Android adapters need SDK 36/min API 26.
Run `gradle :vault-android:testDebugUnitTest` and the relevant assemble task.

Source dependencies are pinned in `dependencies.lock.json` and fetched inside this checkout. No sibling source directories are used.

Original libinfinivault code is licensed under MIT; bundled components keep their own terms. The extraction did not rewrite the original implementation.

## Current boundary

`vault-android` owns archive readers/writers, mounted archive/image providers, nested image filesystems, compression, private mutation batches and ext/lwext4 JNI source builds. Store supplies resource access and publication services; it never depends on this module. VaultStreams exposes lazy entry SourceResources and translates common positional sources to existing parsers. Sequential decompression does not claim positional access; parser staging/index limitations remain explicit and unchanged. Mount/write callbacks, revision verification/recovery and read-only format restrictions are preserved.

Mounted filesystem metadata reports total volume bytes from validated on-disk
geometry for ext, FAT, HFS, NTFS and UFS images. Available bytes are reported for
FAT and ext when their allocation metadata provides them; the read-only HFS,
NTFS and UFS readers do not estimate free space.

JNI classes/load names, native CMake/Termux scripts and third-party notices follow the code. Desktop/iOS portability of all parsers is future work; this is the existing Android-compatible implementation. Existing 7-Zip AAR and zstd packaging require an F-Droid source-build review; no additional opaque native blobs were introduced.

The common-source entry adapter negotiates from the actual opened handle. It preserves positional access into existing parsers when available, and uses a bounded replay prefix for sequential sources. Detected container signatures select the parser even when the filename is misleading; original name/provenance and known entry warnings remain available. Positional identification has a bounded two-second probe budget and a few KiB of requested data; it never stages a large positional source just for identification. The existing Android mounted-provider compatibility path retains its format and mutation semantics during migration.

`ArchiveStorageProvider` lets the host choose a reusable cache root through
`cacheRootProvider`; Vault defaults to its private app cache and does not select
public shared-storage paths. Isolated `customCacheDir` values remain for
transaction scratch and tests.

The `ArchiveReader` compatibility path also checks content when the extension is
already recognized, so a real ZIP named `.tar` reaches the ZIP reader. Detected
outer gzip/bzip2/xz/zstd/Unix-compress compression is retained in the parser hint;
compressed ZIP streams use the corresponding decompressor before the ZIP reader.
Other archive/compression combinations retain their existing parser restrictions.
This selects parsers without changing the host's displayed MIME identity or icon.
Malformed input still fails in the real reader; detection does not fabricate a
successful browse result or add write support. Remote/reopen costs and device
browse acceptance remain separate checks.

Playlist-container compatibility names now live alongside ArchiveReader in Vault and delegate to Sound's small audio-api module. Store no longer needs a media-library dependency; no playlist/CDDB algorithm or public package name changed.

## Leased ZIP resource expansion

`VaultZipExtraction.extract(File, directory, output, cancellation)` owns the
existing EPUB viewer's explicit ZIP-to-directory compatibility path. The host
supplies capacity-checked output streams (InfiniFolder uses DiskCache.Lease),
retains staging/resource leases and publishes the completed directory only after
successful parsing. The helper closes archive, entry and output handles, checks
cancellation during entry copying and reports copied files/bytes and skipped
unsafe paths. Canonical containment prevents extraction outside the destination;
unsafe entries never reach the output factory. Cache policy and publication are
not duplicated in Vault. This path still expands the complete package, and does
not claim lazy archive resource serving or portable ZIP packaging on every OS.

Six new focused cases cover ordinary/empty resources, confinement, output-capacity
failures, cancellation before/during copy and invalid archives. The current
standalone Vault suite has nine passing cases; InfiniFolder's separate full
storage suite retains its documented pre-existing failures.

## Non-extracting streaming views

For a small member behind a large file in the same solid 7z LZMA block, Vault
uses the bundled native decoder with seekable input. The managed parser still
checks the archive header before decoding. The native path verifies the member
length and CRC, uses up to 1 MiB for its result, and observes the decoder
dictionary limit. Solid blocks still require decoding their preceding bytes.

`ArchiveStorageProvider.openStreamingSeekable(ref)` returns only an existing
native entry view (for example stored ZIP or a filesystem/partition slice). It
returns Unsupported when that would require entry extraction, including nested
parents without native views. The legacy `openSeekable` extraction fallback is
retained for existing callers. Video uses native views where available and
reopenable entry streams for compressed ZIP input. Outer-container and other
format-specific caching limits remain unchanged.

## Native entry windows

The optional Store `NativeRandomAccessProvider` contract returns native slices
without extraction. Stored ZIP, uncompressed AR/TAR/CPIO and supported image
filesystem members can expose direct offset reads; compressed entries remain
sequential. Nested sources propagate unsupported direct access rather than
silently materializing an enclosing entry. Built-in sequential and 7z entry reads
return owned streams, keeping their parser alive until close instead of making a
whole-entry byte array. Consumers must close these streams.

Core's shared `DecoderMemory` limits XZ/LZMA and built-in Commons 7z decoder
RAM. Its dictionary allowance is one eighth of heap, clamped to 16–64 MiB.
With the codec-overhead fix it adds 1 MiB of working space (17–65 MiB total);
this requires a Core revision containing that fix. Larger requirements still
fail with a memory-limit error. This is separate from disk-cache capacity. Unsupported
native writes retain the existing archive publication/read-only rules.

## Separation audit update

Document-only ZIP expansion (VaultZipExtraction) moved to libinfiniscribe:scribe-office. It uses standard Java ZIP input; consumer apps do not acquire the archive/filesystem engine to read ebooks. The original class/package name is retained in the document library for source compatibility.

## Archive browsing regression checks

`ArchiveFormatMatrixTest` generates and reads ZIP/CBZ, 7z/CB7, CPIO, ar/deb,
TAR/CBT and gzip/bzip2/XZ/LZMA TAR aliases. Each lists and opens an entry through
both local and stream sources; 7z fixtures deliberately omit timestamps.
Run `:vault-android:testDebugUnitTest`.

The RAR/ARJ/CAB binding is initialized through explicit Android library loading
and the public `SevenZip.initLoadedLibraries()` API. Its old platform-JAR
auto-loader supplies an already decorated filename to Android's loadLibrary.
No third-party binding files are patched.

`NativeArchiveAndroidTest` checks generated Zstandard TAR/standalone payloads and
uses a generated stored RAR fixture to check RAR,
CBR and extensionless sources through both source paths. Build it with
`:vault-android:assembleDebugAndroidTest`, then run
`:vault-android:connectedDebugAndroidTest` on an Android device. The packaged old
Android binding cannot be validated by opening archives under Termux OpenJDK:
its callback lookup aborts the process there, even in a plain standalone JVM.
Instrumentation compilation is not a claim of Android test execution.

7z directory enumeration uses the archive's header entries, without opening or
skipping each payload decoder. Encoded headers may still require their own
bounded decoder. Opening an entry retains payload/CRC validation and the shared
memory cap. A damaged payload can therefore be listed but fails when read.

Read-only archive catalogs use native backend random access (range reads) and avoid destination write-capability probes. `ArchiveStorageProvider.listReadOnly` and `statReadOnly` expose metadata-only access to selection gateways. ZIP catalogs read the central directory and selected descriptors through positional handles; no whole-archive working copy is requested merely to list them. Sequential/compressed sources retain format-specific scanning limits.

Native RAR/ARJ/CAB catalogs inspect headers without a full payload integrity pass. `ArchiveReader.openEntryStreaming` offers bounded extraction with cancellation and CRC/length failure before successful EOF; consumers must discard partial output on failure. Default verified entry-copy APIs retain their preverification behavior. `ArchiveStorageProvider.openOnDemandSeekable` exposes native slices or demand-decoded ranges through a positional handle. Sequential decompression keeps up to 4 MiB of requested blocks and 8 MiB of recently passed blocks in memory, and lazily spools up to 512 MiB of the decoded prefix to the host-selected cache directory, subject to a 256 MiB free-space reserve and a 1 GiB aggregate open-handle budget. It does not materialize the whole entry up front; already decoded ranges can be reread without replaying extraction. Sequential/solid formats still need to decode the prefix before first access to a distant sector.

`ArchiveReader.buildTree(metadataOnly=true)` refuses implicit whole-archive staging for indexed archives/images when the backing provider supplies no positional handle. Known indexed formats are rejected before opening the sequential stream. Sequential formats retain their inherent scan requirements. Folder’s metadata listing uses this mode.

## Portable disc metadata and import

`disc-core` is a Java 17 library with no Android, Store or Sound dependency. Build
and test it independently with `./gradlew -p disc-core test`.
Consumers may include `disc-core/` directly as a composite build, without loading
the Android module or its storage dependencies. Coordinate:
`io.github.gretchycat.libinfinivault:disc-core:0.1.0`.

`org.infiniforge.vault.disc.NrgImage.inspect(File)` validates NERO/NER5 footers
and bounded DAOI/DAOX/ETNF/ETN2 track tables. `normalize(source,destination,budget)`
creates per-track BIN files and a CUE in a new destination directory; source
bytes are never changed. Existing destinations are rejected. Conversion checks
space and byte budgets, honors thread interruption, and removes failed output.

Supported: single-session CD layouts with Mode 1/2048, Mode 1/2352, Mode 2/2336,
Mode 2/2352 and CD audio/2352 tracks, including stored DAO pregaps and standard 150-frame TAO inter-track
gaps. Unsupported modes (including subchannel-bearing sectors and cooked Mode
2/2048), multisession tables, CUE-only metadata and malformed extents fail
explicitly. This is track import, not DVD emulation or a universal Nero decoder;
CD-TEXT, extra track indices, ISRC/catalog and copy/pre-emphasis flags are not exported. The API does
not mount images in Folder or choose the target console. Format facts were
checked against [libMirage](https://github.com/cdemu/cdemu/tree/master/libmirage/images/image-nrg)
and [libcdio](https://github.com/libcdio/libcdio/blob/master/lib/driver/image/nrg.h);
no source code was copied. Generated fixtures test old/new table variants, mixed
audio/data, gaps, unsigned offsets above 4 GiB, malformed input, budgets and
existing-destination preservation. Real Nero game images remain unverified.

### cdrdao track descriptors

`CdrdaoToc.recognizes(text)` and `parse(text)` detect the `CD_ROM`, `CD_DA` and
`CD_ROM_XA` syntax independently of a misleading `.cue` suffix. The immutable
layout exposes distinct source references, byte offsets/lengths, track modes,
pregaps and extra indices (up to 99 tracks). `normalize(text, sourceDirectory,
destination, budget)` consumes already-private copies and creates per-track BIN
files and a standard CUE. It never opens public URIs or chooses storage.

Supported raw layouts: AUDIO, MODE1, MODE1_RAW, MODE2 and MODE2_RAW; one raw
file segment per track, optional byte offsets and MSF/scalar positions/lengths,
leading ZERO (including an explicit matching mode), SILENCE/PREGAP, stored
pregaps, extra indices, catalog and copy/pre-
emphasis flags. Synthetic leading gaps become CUE PREGAP; stored pregaps retain
INDEX 00/01. Cdrdao raw audio is big endian, so normalization swaps sample bytes
for CUE BINARY CDDA; data sectors remain byte exact. Original sources are preserved.

WAVE TOC segments, concatenated file segments within a track, mixed synthetic and
stored pregaps, CD-TEXT, subchannel modes, FIFO and unknown directives fail
explicitly. This is a bounded raw-TOC subset, not a replacement for an audio
decoder or the archive/storage owner. Unsafe paths, symlink escapes, unaligned or
out-of-range extents, existing destinations and exceeded budgets are rejected;
failed output is removed. Format semantics follow the [cdrdao manual](https://github.com/cdrdao/cdrdao/blob/master/dao/cdrdao.man).

Generated tests cover the reported 43-track geometry (ending at byte 767377632),
99/100-track boundaries, offsets, byte order, both pregap forms, indices, source
preservation, output preservation and bounds. Run `./gradlew -p disc-core test`.

### CloneCD sets

`CloneCd.parse(descriptorName, text)` reads bounded CCD v2/v3 single-session TOCs,
including files with no optional `[TRACK n]` sections. It exposes the implicit
same-basename IMG/SUB companions, track controls, INDEX 1 sector positions and
lead-out. `CloneCd.prepare(layout, privateImg, privateSub, permitUnrepresentedSubchannels)`
validates the matching 2352-byte/96-byte sector counts and data-sector headers,
recovers ordinary indices and stored pregaps from deinterleaved Q records, and
returns standard CUE text referencing the unchanged IMG. No image/audio copy or
byte-order conversion is needed. Up to 99 tracks, data modes 1/2 and stereo
CDDA are supported. The caller owns private output creation and public storage
access; this module performs no source mutation or file selection.

The default `cueText` API requires standard Q records and no R-W content.
The explicit preparation option is for cores without raw subchannel input:
nonrepresentable R-W and skipped damaged/nonstandard Q records are counted in
the result, while original SUB bytes stay with the working set. This does not
implement CD+G, CD-TEXT, LibCrypt or other raw-subchannel protection playback.
Multisession, scrambled tracks, missing/truncated companions, unsupported modes,
unsafe names, contradictory metadata and invalid extents fail explicitly.

Format fields were checked against the [PSX-SPX CloneCD documentation](https://psx-spx.consoledev.net/cdromfileformats/#cdrom-disk-images-ccdimgsub-clonecd).
Tests use generated data/Q records and sanitized 17-track metadata geometry;
no proprietary game or BIOS payload is included.

`disc-core` exposes `DiscFavoriteExport` for optional conversion of complete private Mode-1/CDDA single-BIN CUE/TOC sets into ISO/audio/CUE ZIPs. Audio encoding is supplied through a public callback, keeping codecs in Sound. Track extents, stored/synthetic pregaps and indices are retained; unsupported data modes and nonstandard sectors are rejected. No external storage or source mutation is performed.

`CdrdaoToc.plan` returns validated track source windows and CUE metadata without materializing source payloads; raw AUDIO retains big-endian bytes through CUE MOTOROLA. `NrgImage.cueText` exports metadata from a bounded inspected layout, allowing hosts to supply positional track windows. Existing normalize/export APIs continue to write explicit copies.

CHD optical encoding uses the pinned standalone MAME chdman source submodule.
The Android build packages its PIE encoder and C++ runtime. CHD CD-FLAC retains
audio samples and subchannel bytes. Native source adaptations are generated in
`build/chd-source`; the upstream checkout remains unchanged.
