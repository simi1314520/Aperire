# Changelog

All notable changes to **Aperire** are documented in this file. Subsequent releases after `0.1.0` are generated automatically by [release-please](https://github.com/googleapis/release-please).

This project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.6](https://github.com/sayakaho/Aperire/compare/v0.1.5...v0.1.6) (2026-12-14)


### Features

* **i18n:** add Traditional Chinese (zh-rTW) localization ([3e0c0d8](https://github.com/sayakaho/Aperire/commit/3e0c0d8df2fec48375ad15339e1a50d82d978655))


### Bug Fixes

* **library:** prevent stale loadData snapshot from overwriting observed book updates ([e44b27b](https://github.com/sayakaho/Aperire/commit/e44b27b4c59a64479cc6ebebfe58cc13afa5e044))
* **reader:** latch predictive back progress across chrome, dock sub-panels, and modal sheets ([11e03c1](https://github.com/sayakaho/Aperire/commit/11e03c16396438d9655fbaf6f028734b7dc7f209))
* **reader:** remove scroll content-visibility drift and sync live pagination extent ([11b4f0c](https://github.com/sayakaho/Aperire/commit/11b4f0ccbeff1ed36e459d79b6e97a036b43c693))
* **reader:** synchronize WebView and Compose theme transitions ([65d72ca](https://github.com/sayakaho/Aperire/commit/65d72cabf988756206a0a238db20eab3846133d2))


### Performance Improvements

* **reader:** optimize power usage across WebView lifecycle, ARR refresh rate, and ambient VSync ([102ff17](https://github.com/sayakaho/Aperire/commit/102ff170032ee5715a1014a661e0bd28109b1998))


### Refactoring

* **about:** remove format and license badge row from hero card ([750df2f](https://github.com/sayakaho/Aperire/commit/750df2fc98f9fcb37b03de9a95fb6fbd6689939c))
* **tts:** introduce dual-track backend pipeline and optimize playback loop ([4a1dffd](https://github.com/sayakaho/Aperire/commit/4a1dffd64ca38a15978c3a0e836399a18741a619))

## [0.1.5](https://github.com/sayakaho/Aperire/compare/v0.1.4...v0.1.5) (2026-12-13)


### Features

* **category:** refine auto-rule editor UI, multi-select chips, and compiled matching ([6ff0f85](https://github.com/sayakaho/Aperire/commit/6ff0f85b1969ca8fefbe17ece2e95c77ee629d8b))
* **designsystem:** upgrade number ticker for units, decimals, and sliders ([e2769be](https://github.com/sayakaho/Aperire/commit/e2769be00647f5d8a639cdcb119d5bba8c6908c6))
* **transfer:** redesign summary card with speed ETA, lifecycle states, and Wi-Fi control ([2b06671](https://github.com/sayakaho/Aperire/commit/2b066719ca53d5ad558fc2f167f20acdefaf1f82))


### Bug Fixes

* **import:** derive bookshelf membership from Room fingerprints instead of completed transfer history ([2eefb38](https://github.com/sayakaho/Aperire/commit/2eefb38a2931536d24a4b38c1f8f51315c7e16fc))
* **nightly:** auto-heal audit failures (6f21b1e) ([#24](https://github.com/sayakaho/Aperire/issues/24)) ([7ad89c4](https://github.com/sayakaho/Aperire/commit/7ad89c496710c31d14197f1a0f33e81df2017748))
* **reader:** fix cover page turn clipping, reveal sync, and snapshot lifecycle ([a80675e](https://github.com/sayakaho/Aperire/commit/a80675e6ec7639ea7f2654edad81108aa567314c))
* **reader:** harden TXT chapter splitting, restore first-paragraph indent, and guard WebView pool reuse ([2c76e30](https://github.com/sayakaho/Aperire/commit/2c76e30543b0091b3bbfd08fa63668031c8a8224))
* **reader:** prevent percentage-sized SVG images from collapsing in paged mode ([eaa4358](https://github.com/sayakaho/Aperire/commit/eaa4358a0bb2fe094b7d3e60ee42ea32393241e5))


### Performance Improvements

* **import:** optimize end-to-end book scan, transfer queue, and ingestion pipeline ([7404b64](https://github.com/sayakaho/Aperire/commit/7404b643a3fe797ae3b85e1d739a64f244dab6bf))
* **library:** eliminate idle book card animations and unify cover stage ([6f21b1e](https://github.com/sayakaho/Aperire/commit/6f21b1e161fb89d766c8f024c74c0f4c31a224af))
* **parser:** optimize EPUB/TXT/MOBI/AZW3 parsing pipeline and unify BookSessionPool ([14827a0](https://github.com/sayakaho/Aperire/commit/14827a0f97b60ef3e0c8ede77f434e509346eb45))
* **reader:** tighten chapter chunking limits and scope WebView compositing & cache budgets ([f9ee9e3](https://github.com/sayakaho/Aperire/commit/f9ee9e330f3813088c54d5e92d883ff416a9152f))


### Refactoring

* **build:** extract :core:data Android library module and isolate Room KSP ([d941d1c](https://github.com/sayakaho/Aperire/commit/d941d1c4db1bf4190c8c53efd4357dd9ae9032a0))
* **build:** extract :core:designsystem module and share Compose stability config ([34c25c4](https://github.com/sayakaho/Aperire/commit/34c25c469aa5eef31ce116b0abf7b0977f5e7a0a))
* **build:** extract :core:domain JVM module and multi-module CI foundation ([31af242](https://github.com/sayakaho/Aperire/commit/31af242ea10f7e468caccacac820fb6d3d5aa349))
* **ci:** consolidate release helpers and Bun setup composite action ([688f2ff](https://github.com/sayakaho/Aperire/commit/688f2ffa5f1ae3761168d195f52b6a69c4b1902d))
* **designsystem:** replace discrete ticker slots with continuous mechanical drum ([d3cd930](https://github.com/sayakaho/Aperire/commit/d3cd930d876445ebb6a291bbbedf32c4b8ea2e32))
* **reader:** unify side-edge rail and floating capsule appearance ([77e9adf](https://github.com/sayakaho/Aperire/commit/77e9adfc7d1c4d540af624ad45d71bf7486e7d50))
* **transfer:** generalize CloudTransfer* to Transfer* and optimize queue rendering ([673eee4](https://github.com/sayakaho/Aperire/commit/673eee44a309b9acb15d6845f8e22c00cab9b54e))

## [0.1.4](https://github.com/sayakaho/Aperire/compare/v0.1.3...v0.1.4) (2026-12-12)


### Features

* **bookshelf:** add flat list appearance mode ([b3da7d8](https://github.com/sayakaho/Aperire/commit/b3da7d85804d9a5179d4ad879645400792916ce2))
* **bookshelf:** enhance category assignment, auto-rules and management ([b7a6571](https://github.com/sayakaho/Aperire/commit/b7a657167d85dc19e07315b38bf6dc6f16daad10))
* **designsystem:** add per-digit AperireNumberTicker and adopt in book import ([2151655](https://github.com/sayakaho/Aperire/commit/215165526dde0792088ab215e2065a5692bcae18))
* **ui:** add AperireTickerText and adopt number ticker across stats and counters ([010a5c1](https://github.com/sayakaho/Aperire/commit/010a5c16131549a1840068776ad4793c0118e7f6))
* **update:** add automatic background update checks with root update sheet host ([c980be9](https://github.com/sayakaho/Aperire/commit/c980be9662f96c51e7e2979375acac3d7a57fe37))


### Bug Fixes

* **designsystem:** eliminate arc gauge center jitter with directional transition ([91223ba](https://github.com/sayakaho/Aperire/commit/91223bab03226a29ba789850fbf8d224db7cb1b4))
* **reader:** support SAF content URIs for TXT chapter loading via unified BookReadChannel ([1cff9a7](https://github.com/sayakaho/Aperire/commit/1cff9a7cc79d2357f5c138cb2cae43ff055f5868))


### Performance Improvements

* **parser:** optimize EPUB, TXT, MOBI and AZW3 parsing pipelines ([4a02870](https://github.com/sayakaho/Aperire/commit/4a02870f73409a2e3145e93a3d023d4f65e71113))
* **reader:** optimize engine hot paths, eliminate per-frame allocations, and collapse redundant state ([9cd2f87](https://github.com/sayakaho/Aperire/commit/9cd2f875e0b3bc9c6256fc740ac97ef96569dd2d))
* **reader:** optimize reader chrome hot paths and collapse redundant state ([e5e4476](https://github.com/sayakaho/Aperire/commit/e5e44763eb162272138302b007fc921a2c0ffb4b))


### Refactoring

* **appearance:** streamline color engine, theme reveal, picker and settings UI ([6d18882](https://github.com/sayakaho/Aperire/commit/6d18882ba1784cb5b4efad64dbbd60547eeca4d8))
* **reader:** isolate recomposition hosts, decouple adjacent book sorting, and remove duplicate overlays ([51771c6](https://github.com/sayakaho/Aperire/commit/51771c669284a132ef5a6bd53234c9dea148f015))
* **settings:** optimize book management settings UI, SAF permissions and state ([244ef2c](https://github.com/sayakaho/Aperire/commit/244ef2c41e572a818191c8c2ae935a7c8e748077))
* **web-reader:** purge dead layers and optimize layout/highlight hot paths ([3910b52](https://github.com/sayakaho/Aperire/commit/3910b52bdb326ae7ce21924deed5f0f78678ca99))

## [0.1.3](https://github.com/sayakaho/Aperire/compare/v0.1.2...v0.1.3) (2026-12-11)


### Features

* **appearance:** add top bar reset action and merge palette preview into color style group ([34c6240](https://github.com/sayakaho/Aperire/commit/34c62400a9fdf014f981f7f12f850850bf1ea7d7))
* **bookshelf:** add list density, progress styles, solo-group unwrapping, startup category, and new sort modes ([eaa6406](https://github.com/sayakaho/Aperire/commit/eaa640658196dde96415aa437dd0ed59427c3a4e))
* **bookshelf:** split grid and list progress styles and refine list footer layout ([c3d1015](https://github.com/sayakaho/Aperire/commit/c3d101516f739b0b661cb83834ff43fa80be7748))
* **reader:** add side edge brightness rail and chapter flip-peek ([b36e1bf](https://github.com/sayakaho/Aperire/commit/b36e1bf7781fa32deb9cbbe30ef705e4e6e97e21))
* **reader:** unify side-edge slots in page settings mockup with left/right swap ([3205b54](https://github.com/sayakaho/Aperire/commit/3205b542aef79823e429f2528c92b24cdef458f6))
* **settings:** redesign bookshelf settings with live GPU preview and grouped layout ([8b26ae7](https://github.com/sayakaho/Aperire/commit/8b26ae789ef40f9796fe4a66d63c61beca939e84))


### Bug Fixes

* **i18n:** polish localized copy and fix pluralization across locales ([6ac3c49](https://github.com/sayakaho/Aperire/commit/6ac3c49b55912a3d0567906c28f4a1f9624501d7))


### Performance Improvements

* **library:** optimize bookshelf sorting, state pipeline, and rendering hot paths ([98276d9](https://github.com/sayakaho/Aperire/commit/98276d90cccdab04da9e6faf560637d35390b80e))
* **ui:** smooth AperireArcGauge entry reveal and eliminate storage screen entry jank ([1d64425](https://github.com/sayakaho/Aperire/commit/1d64425fb4e9bc12a324d5e6a40126daba94f3dd))


### Refactoring

* **about:** switch update channel selector to dropdown menu ([a7b5f79](https://github.com/sayakaho/Aperire/commit/a7b5f79d16f7b1762f8b2c20aecfbb52f23aa7e3))
* **bookshelf-settings:** unify store mutations, collapse VM state and optimize preview rendering ([b89c988](https://github.com/sayakaho/Aperire/commit/b89c98895a4ea347482d7300e5ce10db7cd5cd7a))
* **library:** split BookDetailScreen and BookshelfScreen into cohesive files ([ce1e575](https://github.com/sayakaho/Aperire/commit/ce1e575ed14e0f14667170b93b5dd01e1b7d77d6))
* resolve detekt complexity and loop jump violations ([c5857b4](https://github.com/sayakaho/Aperire/commit/c5857b4f5b3f52ede330cd5ed177454c716275c1))
* **settings:** replace AboutLibraries with native MD3E licenses screen ([e2e1045](https://github.com/sayakaho/Aperire/commit/e2e10456570afea8fdd4026e5930d88274a0cb90))
* **storage:** overhaul five-category storage breakdown and cleanup workflow ([79e8fa6](https://github.com/sayakaho/Aperire/commit/79e8fa66574ae6f1da123df1e574e79a8b4b2d0a))
* **ui:** unify arc gauge in designsystem kit with non-overlapping tiny slices ([ac46842](https://github.com/sayakaho/Aperire/commit/ac46842892bb359f8fc252a202125ddd1f0e1282))

## [0.1.2](https://github.com/sayakaho/Aperire/compare/v0.1.1...v0.1.2) (2026-12-09)


### Features

* **diagnostics:** add startup crash recovery prompt and GitHub/email reporting ([8d2458c](https://github.com/sayakaho/Aperire/commit/8d2458c1ce836de506dc449c1d1a0443e6460110))
* **discover,sdk:** support cascading filter dependencies and remote option search ([6fa5362](https://github.com/sayakaho/Aperire/commit/6fa5362b3e313179e6d083e22972b1e7e279fdbe))
* **discover:** add Discover UI, extension management, remote book details, and shelf badges ([89a85b4](https://github.com/sayakaho/Aperire/commit/89a85b4cbe67358111c8eedd52fb3528af04abbb))
* **discover:** add pull-to-refresh and reset stale list state on context switch ([03b8a06](https://github.com/sayakaho/Aperire/commit/03b8a066577dc243b300c5ea89ea726fe5b4eba9))
* **discover:** support shelf categories, shelf removal, and cached chapter counts in work detail ([8626b66](https://github.com/sayakaho/Aperire/commit/8626b661891cc496d7f7b714fc3220e42d82b448))
* **extension-engine:** add QuickJS runtime, remote book DB schema, EPUB3 builder, and download pipeline ([6670e9b](https://github.com/sayakaho/Aperire/commit/6670e9b5983bebd0c935964a7d65fd7906b2bc8d))
* **extension:** replace remote icon URLs with inline base64 data URIs ([d0a63a5](https://github.com/sayakaho/Aperire/commit/d0a63a57782f8f04a8c9f3f5de394ee410c9b4ce))
* **extensions:** add cursor pagination and unify paginated getToc contract ([20b17c0](https://github.com/sayakaho/Aperire/commit/20b17c097c29537961a59fc623aeac03ce6fcbe3))
* **extensions:** add official extension SDK, Kakuyomu source, and Gradle bundling ([ecd0c53](https://github.com/sayakaho/Aperire/commit/ecd0c53336c49bdb0cf76853fda700e9a5679fdb))
* **extensions:** cache extension auth status as SSOT and polish detail UI ([79bd77a](https://github.com/sayakaho/Aperire/commit/79bd77ac23061c929d48835e7285accf6d27f57e))
* **extensions:** redesign extension management and native detail settings ([edd7f19](https://github.com/sayakaho/Aperire/commit/edd7f19bf03b95e6035a17a2fd331f79610bea05))
* **history:** add reading history timeline locator and filters ([59c3587](https://github.com/sayakaho/Aperire/commit/59c3587973fbac1ef492b51154ce0096e04d4e1f))
* **library:** add independent book and group pinning on bookshelf ([0a17144](https://github.com/sayakaho/Aperire/commit/0a171447e7b99b84460c0ea98f2ac9de6297aa17))
* **reader:** add online streaming chapters and conservative web-reader preloading ([9eb9fe7](https://github.com/sayakaho/Aperire/commit/9eb9fe7e782d0b0aca7dcd46bb2945ec3c511b47))
* **release:** add nightly build channel and rolling CI/CD pre-release pipeline ([77beca4](https://github.com/sayakaho/Aperire/commit/77beca43a95bcb364f0a66c327088f7d86bc039b))
* **search:** add unified Dock search bar, settings search index, and navigation wiring ([29a7da9](https://github.com/sayakaho/Aperire/commit/29a7da90bb2d91f92307b07eba5bbeb53a80b171))


### Bug Fixes

* **cover:** remove legacy resolveCoverFile and unify coverHash validation ([c0cc08b](https://github.com/sayakaho/Aperire/commit/c0cc08bf874e6001abfe6014daf2fa848f7ea709))
* **discover:** use fixed 16dp corner and subtle tint for selected work rows ([43f16c4](https://github.com/sayakaho/Aperire/commit/43f16c4b561801ab788b3e2df2d7e9d79bd61a34))
* **extension:** make HTTP bridge calls cancellable with transient IO retry and per-dispatch fetch tracking ([1d9a3b2](https://github.com/sayakaho/Aperire/commit/1d9a3b284068474e38a74c489a811e275f845ce8))
* **extensions:** parse Kakuyomu antenna list DOM for following works and reading history ([03320fa](https://github.com/sayakaho/Aperire/commit/03320fa0fa450b8fc8d52404ff5b883e26c0f983))
* **nightly:** auto-heal audit failures (5a4f7c9) ([#16](https://github.com/sayakaho/Aperire/issues/16)) ([ba145f6](https://github.com/sayakaho/Aperire/commit/ba145f68f388de8edd34a0f3a23502714b08e56f))
* **nightly:** auto-heal audit failures (cccd2e3) ([#19](https://github.com/sayakaho/Aperire/issues/19)) ([f2fdba7](https://github.com/sayakaho/Aperire/commit/f2fdba74c4df21e97dba703305f83d76df80156e))
* **ui:** clamp top app bar content offset and lift top edge fade inside pull-to-refresh ([0e7bac6](https://github.com/sayakaho/Aperire/commit/0e7bac6a8539acb62395e9d633053d175eb31da9))
* **ui:** prevent Dock drop-shadow clipping during alpha transitions ([063f28a](https://github.com/sayakaho/Aperire/commit/063f28abead39d2571e4bf48ca3d86b6144127b5))
* **ui:** restore MD3E corner morphing with official chip shapes across AperireChips ([be1e1a9](https://github.com/sayakaho/Aperire/commit/be1e1a9d08414a34db91e50caee6c025de84bd51))


### Performance Improvements

* **import:** batch resilient local book imports and streamline import UI state ([a3fab09](https://github.com/sayakaho/Aperire/commit/a3fab098fc71381fdb08e576c1b7be74f7bf87cc))
* **sync:** unify cloud sync pipeline, parallelize cover delta & collapse accounts state ([880b6dc](https://github.com/sayakaho/Aperire/commit/880b6dc7963838a0197ddec561ebfeea4a24ca3b))


### Refactoring

* **about:** optimize AboutScreen rendering, sheets caching, and update state flow ([117b5e2](https://github.com/sayakaho/Aperire/commit/117b5e2007545c7746e068225b888c632c091d6f))
* **auth:** replace Play Services Auth with open-source OAuth 2.0 PKCE ([862c0ff](https://github.com/sayakaho/Aperire/commit/862c0ff89ad2fe9ce1851ee61073345f9ea5aa46))
* **bookshelf:** optimize bookshelf state flow, drill-down rendering, and item canvas ([b802c51](https://github.com/sayakaho/Aperire/commit/b802c51d0b3921b6b49ce185f731cd140e96cce7))
* **designsystem:** rename and redesign AperireEmptyState with calm canvases and section cards ([af0ece5](https://github.com/sayakaho/Aperire/commit/af0ece5c7a6274755aec5b7c07606db143e1b734))
* **discover:** dock extension login bottom bar and simplify top bar ([c8e0ff8](https://github.com/sayakaho/Aperire/commit/c8e0ff80e2be57f5c11d58148e009f083779c2c3))
* **extensions:** decouple online extensions into external user-managed repositories ([cccd2e3](https://github.com/sayakaho/Aperire/commit/cccd2e38050a8f2ff77245799ae233830b5ca897))
* **search:** derive bookshelf search facets dynamically and unify BookImportOrigin ([b018f0f](https://github.com/sayakaho/Aperire/commit/b018f0f53dd3c35d7166d7ada00de4c67558e426))
* **ui:** unify page and sheet loading states with MD3E LoadingIndicator ([442cf7a](https://github.com/sayakaho/Aperire/commit/442cf7aeae22975f59796831f04e34a642521464))

## [0.1.1](https://github.com/sayakaho/Aperire/compare/v0.1.0...v0.1.1) (2026-12-07)


### Features

* **cloud:** support dual-mode Google Drive scopes and configurable personal releases ([2f748e8](https://github.com/sayakaho/Aperire/commit/2f748e8793a2617ac62ee38d83dc629dfb40d8f3))
* **library:** add long-press drag-to-select for bookshelf ([9f85aa9](https://github.com/sayakaho/Aperire/commit/9f85aa9a40174595d7ed689eea3422ee53503e83))
* **library:** route batch local book imports through transfer queue ([8e9e7ca](https://github.com/sayakaho/Aperire/commit/8e9e7ca0f1cdfa1cb64d966dd8e37ca0f6657dcf))


### Bug Fixes

* **cloud:** use GetSignInWithGoogleOption for explicit Google sign-in ([d84fa1d](https://github.com/sayakaho/Aperire/commit/d84fa1d0629ccb654865c7ee3228e34ec8e94bdf))
* **cloud:** validate and use GoogleIdTokenCredential email for account profile ([299fb50](https://github.com/sayakaho/Aperire/commit/299fb505fc327318e4591ec03b8f3392b2c02d16))
* **epub:** support XML namespace prefixes in OPF, container, NCX, and nav parsing ([d2b6909](https://github.com/sayakaho/Aperire/commit/d2b6909261f2cb7e28e59a02b29c957a5e159162))

## [0.1.0] - 2026-12-07

Initial public release of **Aperire** — a local-first `EPUB`, `MOBI`, `AZW3` & `TXT` reader for Android built with Jetpack Compose, Material 3 Expressive, and a unified TypeScript reading stage.

### Features

- **Unified Web Reading Engine**: Render `EPUB`, `MOBI`, `AZW3`, and `TXT` books inside a persistent TypeScript reading stage (`web-reader`) with paged, continuous vertical scroll, and vertical-RTL layouts.
- **Reading & Study Tools**: Hierarchical TOC tree, illustration gallery, full-text search, bookmarks, text selection actions (copy, search, share, read aloud, and system text actions), right-margin jump trail rail, system Text-to-Speech (TTS), auto page-turn, and Simplified/Traditional Chinese script conversion.
- **Material 3 Expressive UI & Adaptive Layouts**: Dynamic color theming (`material-kolor`), curated light/dark/OLED palettes, custom theme creation, custom font import (`TTF`/`OTF`), Sora-powered custom CSS editor, predictive back, and adaptive medium/expanded screen layouts.
- **Library, Import & Statistics**: Local folder scanning, external **Open with** / **Share** import (`ACTION_VIEW` / `ACTION_SEND`), custom categories and auto-rules, natural & filename sorting, reading history timeline, and reading statistics.
- **Backup & Cloud Sync**: Per-book storage inspector, scheduled local backups (`.aperire`), and optional **Google Drive**, **OneDrive**, **WebDAV**, and **S3-compatible storage** progress sync and cloud directory transfers.
- **Multilingual Support**: English, Simplified Chinese (`zh-rCN`), and Japanese (`ja`).
