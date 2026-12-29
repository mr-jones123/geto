# Architecture

Technical design documents for Geto's on-device Android runtime (`llama.cpp` + `ggml-hexagon` + Jetpack Compose):

| Document | Covers |
| --- | --- |
| [system-architecture.md](system-architecture.md) | End-to-end app design: agent loop, JNI session, device routing, preview server, shell, downloads |
| [looped-transformers-on-mobile-npus.md](looped-transformers-on-mobile-npus.md) | Looped transformers (`Nanbeige4.3-3B`, `Ouro-1.4B`), two-gear HVX/HMX cliff, anchored carry-over & `w16s3` lookahead |
| [spotlight-compaction.md](spotlight-compaction.md) | Zero-generation `NativeSpotlight` attention compaction in `spotlight_jni.cpp` (adapted from [openspotlight-mini](https://github.com/alfredosdpiii/openspotlight-mini/tree/main)) |
| [tool-call-schema.md](tool-call-schema.md) | Native chat-template tool rendering and token-id parsing in `llama.cpp` v1.2.0 |
| [d1-navigator.md](d1-navigator.md) | Single-pass `d1-2B` decision path and UI tree serializer |
