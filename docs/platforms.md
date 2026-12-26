# Platform support

Each KitePDF artifact builds for its own set of Kotlin Multiplatform targets. This page lists them. [Getting started](getting-started.md) shows how to add each artifact.

## Targets

The seven format modules (`kitepdf`, `kitepdf-core`, `kitepdf-pdf`, `kitepdf-epub`, `kitepdf-cbz`, `kitepdf-svg` and `kitepdf-xps`) share one set of targets. The other artifacts build for fewer targets. Check this table before you add an artifact to a shared source set.

| Target | Format modules | `-net` | `-javascript` | `-compose-viewer` | `-media` | `-native-renderer` | `-skia-renderer` |
| --- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| Android | yes | yes | yes | yes | yes | yes | yes |
| JVM | yes | yes | yes | yes | yes | yes | yes |
| iOS arm64, simulator arm64 | yes | yes | yes | yes | yes | yes | yes |
| iOS x64 | yes | yes | yes | no | no | yes | yes |
| macOS arm64 | yes | yes | yes | yes | no | yes | yes |
| tvOS arm64, simulator arm64 | yes | yes | no | no | no | yes | yes |
| watchOS arm64, device arm64, simulator arm64 | yes | yes | no | no | no | no | no |
| Linux x64, arm64 | yes | yes | yes | no | no | no | yes |
| Windows (mingwX64) | yes | yes | yes | no | no | no | no |
| Android Native arm32, arm64, x86, x64 | yes | no | no | no | no | no | no |
| JS | browser, Node | browser, Node | browser, Node | browser | no | browser | browser |
| wasmJs | browser, Node | browser, Node | browser, Node | browser | no | no | browser |
| wasmWasi | Node | no | no | no | no | no | no |

No artifact builds for Intel macOS, tvOS x64, watchOS x64 or watchOS arm32, because Kotlin removed those targets.

On the JVM and Android, every artifact is Java 11 bytecode (class file version 55), as ImageKodec and KiteJS are, so an app needs Java 11 or newer. The consumer check builds against Java 11.

### Scripts on the desktop JVM

`kitepdf-javascript` runs scripts with QuickJS, a native library that KiteJS brings in its jar. On the JVM, scripts run on these desktop and server systems:

| System | x64 | arm64 |
| --- | :---: | :---: |
| Linux with glibc, such as Debian and Fedora | yes | yes |
| Linux with musl, such as Alpine | yes | yes |
| macOS | yes | yes |
| Windows | yes | yes |

On any other system the document opens and shows, but its scripts do not run, and the `failures` of the runner say that the engine did not open.

## Why the targets differ

- `kitepdf-compose-viewer` builds for every target that Compose Multiplatform publishes.
- `kitepdf-media` builds for the targets of KitePlayer, the media player that it uses.
- `kitepdf-javascript` builds for the targets of KiteJS, the script engine that it uses.
- `kitepdf-skia-renderer` builds for the targets of Skiko, the Kotlin binding for Skia. Skiko has no build for Windows native or watchOS.
- `kitepdf-native-renderer` draws with the 2D API of each platform: `Graphics2D` on the JVM, `android.graphics.Canvas` on Android, CoreGraphics on Apple platforms and Canvas2D in the browser. On wasmJs, use the Skia renderer.

## Apple apps

The Apple artifacts on Maven Central are klibs, which only a Kotlin Multiplatform build reads. There is no framework, Swift package or CocoaPods spec to download, and the releases attach none.

- A Kotlin Multiplatform app adds the coordinates to its shared module, as [Getting started](getting-started.md#1-add-the-dependency) shows, and can export a framework of its own to Swift code. The iOS sample, `sample-ios`, is an app of this kind, written in Kotlin.
- A Swift-only app links frameworks from a checkout of this repository. `scripts/apple_frameworks.py` runs the Kotlin/Native compiler on the klibs that `./kotlin build` writes. It needs a Mac with Xcode, because it calls `lipo` and `xcodebuild`.

Build the klibs of each platform first:

```bash
./kotlin build -p iosArm64 -p iosSimulatorArm64 -p iosX64
```

Then link a release XCFramework, here of the PDF module:

```bash
python3 scripts/apple_frameworks.py --platforms iosArm64,iosSimulatorArm64,iosX64 --framework KitePDF
```

The XCFramework lands in `<module>/build/XCFrameworks/release/<Name>.xcframework`, and the per-platform frameworks in `<module>/build/bin/<platform>/releaseFramework/`. Leave out `--framework` to link all ten, add `--build-type debug` for debug frameworks, and `--no-xcframework` to skip the merge. The frameworks are `KitePDFBundle` (`kitepdf`), `KitePDFCore`, `KitePDF` (`kitepdf-pdf`), `KitePDFEpub`, `KitePDFCbz`, `KitePDFXps`, `KitePDFSvg`, `KitePDFJavaScript`, `KitePDFCompose` (no iOS x64) and `KitePDFNativeRenderer`. The klibs keep their KDoc, so the framework headers carry the docs.

## Android minimum API levels

Each artifact needs its own minimum API level. The `minSdk` of your app must be at least the highest level of the artifacts that it adds.

| Artifact | `minSdk` | Reason |
| --- | :---: | --- |
| Format modules, `-net`, `-javascript` | 21 | |
| `kitepdf-compose-viewer` | 24 | Compose needs API 24. |
| `kitepdf-skia-renderer` | 24 | Skiko needs API 24. |
| `kitepdf-media` | 26 | KitePlayer needs API 26. |
| `kitepdf-native-renderer` | 29 | Blend modes need `Paint.setBlendMode`, which came in API 29. |

The Skia renderer on Android also needs an extra Maven repository. See [Skia on every platform](rendering.md#skia-on-every-platform).

## What CI tests

CI compiles every target in the table on each push and pull request. It runs the tests on these targets:

| Target | Tests that CI runs |
| --- | --- |
| JVM | All artifacts, plus the pixel comparisons with MuPDF and PDFium, and the font, shaping and signature oracle tests against MuPDF's fonts, `hb-shape` and `pdfsig` |
| Android | Host tests on the JVM for the format modules, `-javascript`, `-compose-viewer` and `-native-renderer`. On an emulator at API 29 and 37: pages drawn with `AndroidPdfBitmapRenderer` of `-native-renderer`, and a video and an audio clip played through `-media` |
| iOS simulator arm64 | The format modules, `kitepdf`, `-javascript`, `-net`, `-media`, `-skia-renderer`, and the common tests of `-compose-viewer` and `-native-renderer` |
| macOS arm64 | The format modules, `kitepdf`, `-javascript`, `-net`, `-native-renderer`, `-compose-viewer` and `-skia-renderer` |
| JS | The format modules, `-javascript` and `-net` on Node, and `-native-renderer` in headless Chrome |
| Linux x64 | The format modules, `-javascript`, `-net` and `-skia-renderer` |
| Windows x64 | The format modules, `kitepdf`, `-javascript` and `-net` |
| wasmJs | The format modules, `-javascript` and `-net` on Node, and `-compose-viewer` in headless Chrome |
| wasmWasi | The format modules on Node |

CI also runs the tests of a PDF form with calculated fields on the JVM of Alpine Linux, on x64 and arm64, and of Windows for Arm.

CI compiles an artifact that a row does not name, but it does not test that artifact on that target. The other targets (iOS x64, tvOS, watchOS, Linux arm64 and Android Native) are compiled but not tested.
