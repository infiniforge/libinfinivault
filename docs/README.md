# libinfinivault documentation index

Archive and filesystem-image readers, writers, and mounted resource providers.

## Start here

- [Project overview and standalone build](../README.md).
- [Repository-specific agent guidance](../AGENTS.md).
- [InfiniForge ecosystem map](ECOSYSTEM.md) — generated from the organization manifest; do not edit this copy.

## API, architecture, and implementation documentation

- [README.md](../README.md) — public API overview, build instructions, and supported boundary.
- [CAPABILITIES.md](../CAPABILITIES.md) — runtime capability registration and discovery contract.
- [dependencies.md](dependencies.md) — API, architecture, or behavior details.
- [SOURCE_PROVENANCE.md](../SOURCE_PROVENANCE.md) — source history, provenance, license, and attribution records.

- [Bounded selected-entry import and positional NRG input](dependencies.md#bounded-selected-entry-import).

- [Portable NRG and cdrdao disc metadata/normalization](../README.md#portable-disc-metadata-and-import).

- [CloneCD metadata and CUE preparation](../README.md#clonecd-sets).

`disc-core` exposes `DiscFavoriteExport` for optional conversion of complete private Mode-1/CDDA single-BIN CUE/TOC sets into ISO/audio/CUE ZIPs. Audio encoding is supplied through a public callback, keeping codecs in Sound. Track extents, stored/synthetic pregaps and indices are retained; unsupported data modes and nonstandard sectors are rejected. No external storage or source mutation is performed.

Track-wise disc export with caller-owned positional source readers is documented in [dependencies](dependencies.md).

[Positional archive reads and bounded in-memory ranges](../README.md#non-extracting-streaming-views).
