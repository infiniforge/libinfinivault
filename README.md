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

Native RAR/ARJ/CAB catalogs inspect headers without a full payload integrity pass. `ArchiveReader.openEntryStreaming` offers bounded extraction with cancellation and CRC/length failure before successful EOF; consumers must discard partial output on failure. Default verified entry-copy APIs retain their preverification behavior. `ArchiveStorageProvider.openOnDemandSeekable` exposes native slices or a demand-decoded ranges with a bounded 4 MiB requested-block cache through a positional handle; opening does not materialize the whole selected entry, and closing releases the cache. Sequential/solid formats can still require decoding preceding content to satisfy a distant read.

`ArchiveReader.buildTree(metadataOnly=true)` refuses implicit whole-archive staging for indexed archives/images when the backing provider supplies no positional handle. Known indexed formats are rejected before opening the sequential stream. Sequential formats retain their inherent scan requirements. Folder’s metadata listing uses this mode.
