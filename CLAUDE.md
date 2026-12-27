# KitePDF

A Kotlin Multiplatform library for reading and writing PDF, EPUB, CBZ, SVG and XPS/OpenXPS, with one Compose viewer for all of them.

Read `CONTRIBUTING.md` first: it holds the ground rules, the references, and the gate. Where it and the rules below differ, the rules below apply to an agent.

Open work lives in GitHub Issues. There is no private planning file, and there never will be one again. If a plan needs writing, it is a tracking issue.

## Rules for agents

### Git and CI

- Work on the current branch, which is `main`. Do not create or switch branches.
- Write commit subjects in lower case, as Conventional Commits.
- Fetch, then push after each batch of commits. Do not ask first.
- A CI run takes hours. Push one batch, then wait for its run to end before the next push, because a new push cancels the run.
- Add `[skip ci]` to the last commit of a push that only changes docs, removes files or syncs history.
- Never re-run a failed job or start `workflow_dispatch` without the maintainer's yes.
- Write `Fixes #n` in a commit body only when the commit proves the whole "How to check it is done" of the issue, because GitHub closes the issue on push. Otherwise name the issue in the subject.
- Close an issue only when its check is proven. Otherwise post a short comment that names the commit and what is still open.

### Builds and tests

- Before a build, check that `settings.kotlin.version` in `common.module-template.yaml` is 2.4.21 or newer. An older version downloads a Kotlin/Native toolchain of about 10 GB into `~/.konan` again. If it is older, ask before you build.
- Do not queue builds or tests behind other sessions. Run a job alone only when a busy machine makes its result wrong, for example a speed measurement.
- Test the modules that a change touches, with `-m <module> -p jvm` for each. Run the full `./kotlin test -p jvm` when a change can move a rendered page, because the differential sweep lives in kitepdf-native-renderer.
- Compile a Kotlin/Native target only when the change has code for it: for example `src@apple`, `src@ios`, `src@macos` or `src@mingw`, cinterop, or Swift and Xcode files. For any other change, the JVM and common compile is enough. This rule wins over the "Build every target on a Mac" step of CONTRIBUTING.md.
- For a public API change in common code, edit the `.klib.api` dump by hand, in the form of the lines next to it. CI's `api` job checks every target. When a macOS klib of the module is already built, check the new line against it with `~/.konan/kotlin-native-prebuilt-macos-aarch64-2.5.0/bin/klib dump-abi build/tasks/_<module>_compileMacosArm64Debug/<module>.klib`.
- A declaration that only some targets have gets its own `// Targets:` block and alias in the dump, which a hand edit gets wrong. Build those targets and run `./kotlin do updateKlibAbi -m <module>` instead.
- Never boot an emulator or a simulator without the maintainer's yes in the current session. `-p iosSimulatorArm64` tests boot a simulator. macOS host tests (`-p macosArm64`) and Android host tests (`-p android`, on Robolectric) need no device. CI's `apple` job runs the iOS simulator tests.
- Never say a change works without command output. Check what you changed: build and test code, parse config files, and re-read docs.

## Gotchas

Things a previous change taught the hard way. One line each. Delete a line when it stops being true.

- A target that no gate compiles will silently rot. Non-exhaustive `when` blocks left three canvases uncompilable for weeks and nothing noticed.
- A Linux host cannot build Apple code, but Kotlin/Native's front end can type-check it: `kotlinc-native -target macos_arm64 -p library -Xmetadata-klib` with `-l` for each platform klib of the macOS distribution and a kitepdf-core klib whose manifest names that target. Only CI runs it (#589).
- The differential gate averages over synthetic pages, so a slow or blank real document can still pass (#46, #43).
- A test that returns early instead of calling an assumption reports PASS, not SKIPPED, so a whole feature can be untested and green (#44).
- `./kotlin test` on the JVM and Android runs only test classes whose names start with `Test` or end with `Test` or `Tests`. A class named `...Probe` never runs, and the run does not even report it as skipped.
- A mutation that does not compile leaves the last test results in place, and warnings fail the compile here. Check that the result file is newer than the mutation before you read it.
- The EPUB corpus cannot catch a block nested inside an inline element, because the HTML parser already splits the common case at parse time. The bug that found it came from an FB2 conversion, a shape the corpus does not cover.
- Hashing a recorded draw call is unstable across runs, because identity hash codes leak in through the image data type. Compare fields, not hashes.
- The opt-in compiler warning carries the message text, not the annotation name. Grep for the message.
- In zsh, `set -- $pair` does not word-split, so a rename loop written for bash silently does nothing.
- Sampling a crossfade mid-fade reads white, and asserting before pumping a pager animation reads the old page. Both are timing assumptions in the test, not product bugs.
- A wall-clock benchmark failure is often ambient machine load. Bisect before believing it: an older commit scoring worse under the same load proves it is the machine.
- Reading a filter chain without the lenient wrapper reintroduces a salvage hole, however local the call site looks.
- A page object built fresh on every lookup defeats every identity-keyed cache above it, and no test counted rasters, so each chapter landing re-rendered the visible pages for two releases (#221).
- The JVM suites run on a 3 GB heap and never measure retained memory, so a book that fills a 192 MB Android heap passes every gate (#218).
- The layout budget only counts what it lays out: a font declared in every chapter's own style block was parsed 41 times with 41 glyph caches, the budget said 23 MB while the heap held 340 MB, and only a heap class histogram showed it (#224).
- The differential oracle draws no push-button background: MuPDF's own `draw_push_button` prints `"0 0 %g %g re"` with four arguments, so its background rectangle is empty. The spec and Chrome fill it, so a form with `/MK /BG` scores worse against mutool and is still right.
- A fake clock that moves a millisecond per read ties the benchmark to the engine's own speed. The script runner's deadline check read it every 100,000 instructions, so a faster engine moved game time more slowly, the game ran fewer tics per frame, and the frame time never fell. Move the clock per frame, not per read.
- DoomPDF shows a still title screen for its first eleven seconds and writes almost nothing while it is up. A benchmark that measures the first frames measures an idle loop and reports a fine number for doing nothing. Run 15 seconds of game time first, and assert that half the measured frames drew something.
- Java2D gives every buffered image of one type the same device configuration, so `deviceConfiguration.bounds` says nothing about the surface a Graphics2D draws on. A soft mask sized from it became a 10-million-point layer at a tiny scale and erased the page (#255).
- A 3-band RGB raster has no alpha band, so a custom Composite that reads band 3 sees every pixel as transparent. That made every AWT blend mode paint as Normal on RGB surfaces (#272).
- `RedactionEngine` keeps its own copy of the renderer's text state machine. A text fix in `PageRenderer` that skips it lets a redaction keep text the page draws (#278).
- The EPUB sweep's blank-page check passes a cover page that paints only a background fill, so a cover image that fails to load goes unnoticed (#276).
- A `KiteCanvas` overload with a default body goes past every wrapper written with `by` delegation, so a decorator that overrides only the old overload stops seeing those paints with no compile error. The renderer calls the old overload for the old case (#290).
- `CGContextDrawImage` draws the first row of an image at the top of its rectangle, unlike the other canvases. An image test whose rows are equal cannot show a vertical flip (#289).
- CoreGraphics gives a bitmap context a device space that runs down while its base space runs up, so a raster read in device pixels comes out upside down. A test box in the middle of the context, or a backdrop of one colour, reads the same either way up (#308).
- Kotlin/Native checks a cast from an Objective-C object to a C pointer at run time, so `as CFDataRef` compiles and then throws. Create the Core Foundation object instead (#288).
- mutool repairs a broken xref, warns on stderr and still exits with 0, and `draw` loads only the objects its page uses. Check a file KitePDF wrote with `MutoolAcceptance`, and load every object with `mutool show <file> grep` (#295).
- `mutool draw -o /dev/null` exits with 1 for every file, because it cannot pick an output format from the name. A test that expects mutool to refuse a file must pass `-F` (#296).
- A glyph lookup that misses falls back to glyph 0 and draws nothing, with no error. So the CFF standard strings stopped at SID 149, every accented letter of an embedded Type1C font vanished, and no test noticed. Test a font path with a glyph beyond ASCII (#303).
- A synthetic font tests none of what it leaves empty. Every Type 1 fixture had `/Subrs 0 array`, so subroutines ran still encrypted in every LaTeX font and no test noticed. Compare a real font glyph by glyph with fontTools (#596).
- `ImageComposeScene` runs effects on `Dispatchers.Unconfined` by default, so code after a frame await runs inside the frame, before recomposition. An app runs it after recomposition, so a scene test can pass in an order no app uses. Make the scene with `QueuedEffects` and hand it to `SceneTestDriver` to get the app order (#328).
- Under that default dispatcher, an effect goes on running on the thread that ended its wait: the pool after `withContext`, the timer thread after `delay`. A snapshot or a scroll from there runs Compose's layout observers on that thread, and the test fails now and then with "multithreaded access to SnapshotStateObserver". Call `backOnComposeThread()` after such a wait (#443).
- An empty `withContext` hop can end before its caller suspends, and the caller then goes on on its own thread. A test whose premise is that thread change must hold the hop on a latch until the caller waits in it.
- A click in a scene test is also a tap on the page, which lands only after the double-tap timeout in wall-clock time, however many frames the test pumps. On a loaded runner it landed after the test gave a field the caret and took it away. Wait for the viewer's `onTap`, not for frames.
- `ImageComposeScene` and the desktop take `NoOpPlatformPrefetchScheduler` in Compose 1.12, so lazy-list prefetch and a `LazyLayoutCacheWindow` never run there. A prefetch that a scene test can see must be the viewer's own (#437).
- Homebrew's `mutool` is built without OpenSSL, so `mutool sign -v` cannot check a signature and `mutool sign -s` cannot make one. Poppler's `pdfsig` can check one, and `SignatureOracleTest` runs it (#203).
- Kotlin/JS prints a whole `Double` as `1`, while the JVM prints `1.0`. A golden text built with `toString()` on a `Double` passes on the JVM and fails on JS. Round to a `Long` first.
- mingw-w64's `sin` and `cos` are the x87 `fsin` and `fcos`, which reduce by a 66-bit pi, so on mingwX64 `cos(PI / 2)` is 6.1230318e-17, not 6.1232340e-17. A golden of trig results passes everywhere else and fails on Windows only.
- Kotlin/JS keeps a `Float` as a double, so `toFloat().toDouble()` rounds nothing there. Round to float32 with `Float.fromBits(x.toFloat().toBits())` (#609).
- A lone surrogate in a string literal becomes `?` on Kotlin/JS. Build it from `Char` values with `charArrayOf(...).concatToString()`.
- A debug build for Kotlin/Native takes about 10 KB of stack for each level of EPUB layout, three times a release build, and a secondary thread on Apple platforms has 512 KB. Measure a nesting limit there, not on the JVM (#450).
- The JVM runs a book's scripts on a 16 MB thread, so a host walk that recurses once per DOM level passes there and overflows Node's stack on JS and wasm. Walk a script's tree with a stack of its own (#955).
- The page text has a line break wherever a narrow box wraps, so two words that a test looks for can sit on two lines. Fold white space before the search, or wrapped text reads as lost text (#450).
- Git treats a PDF without NUL bytes as text, and `core.autocrlf=input` rewrote the line endings of a corpus PDF on commit, so its SHA-256 no longer matched. `.gitattributes` marks PDF and EPUB binary; keep it that way.
- JFR's default execution samples do not see native frames, so zlib inflate and Java2D drawing vanish from a profile. Add native-method samples or a stage timer before you trust the shares (#462).
- Thread CPU time moves with machine load too: the same scanned page measured 100 to 162 ms on different runs. Compare a change before and after in one JVM, with the runs alternating (#462).
- A KiteJS host function that returns Kotlin `null` gives the script `undefined`, not `null`, so a script-side check written `=== null` never matches. The EPUB DOM prelude compares host answers with `== null` (#41).
- A JVM class file holds no string constant over 64 KB, so a longer Kotlin literal fails the compile with "UTF8 string too large". The EPUB DOM prelude is two constants joined at run time for it.
- An element's `style` that answers every key as a CSS property hands a string to a script that probes for a method, so jQuery 1.7.1 called `style.removeAttribute` and threw. Answer CSS property names only.
- The W3C EPUB test suite and its reports key a test by its folder name, and three folders carry another `dc:identifier` (`lay-pp-svg-icb_multi`, `ocf-font_obfuscation_bis`, `pkg-unique-id_duplicate`). Key on the folder.
- A KitePlayer says Paused before it counts the render its device had started, so its position moves one period after the status changes. Let the position settle before a test holds it (#568).
- Kotlin/Wasm 2.4.20 wrote an invalid module when a suspend function of an outer class called an inline function of its inner class with a lambda, and the wasm tests failed to load with "CompileError: ... expected type". A plain method in the inner class works around it (#489).
- Node 24 has no WebAssembly stack switching, so a script never pauses there. CI runs the JS, wasmJs and wasmWasi tests on Node 26 (#489).
- A recorded glyph run's text-to-device y runs up the page, while an EPUB page's link and embed rectangles run down it. A check that mixes them looks for a superscript below its base.
- The EPUB layout places marks in typing order and reverses a right-to-left line afterwards, so a mark draws before its base and its offset must not count the base's advance. An oracle of glyph ids cannot see a mark in the wrong place. Compare positions with `hb-shape` (#622).
- A corpus page whose font is not embedded scores by the host's fonts. `public-pdfa-vertical-text` scored 0.0046 and later 0.0066 on a Mac and 0.017 on CI's Linux at one commit. Record CI's score in the differential baseline.
- A space paints nothing, and a right-to-left line of the Arabic Wikipedia corpus PDF sets the space after a dot leader 1.2 points from the space before the next word. A test for text drawn twice that lets spaces match joins the word to the leader (#642).
- `RedrawnText` returns at once for a page of one run, so a test of a rule inside it needs two runs on its page, or it passes with the rule removed.
- `extractText()` skips a string drawn again where an earlier string drew the same text, inside forms too, so a fixture that repeats a label or a form in one place reads it once. `TextExtractorScopesTest` repeated its form in place; move the repeat with `cm` when a test means two copies (#644).
- `map.entries.toList()` keeps entries of the live map. After the map changes, Kotlin/Native throws a ConcurrentModificationException for them, and the JVM does not. Copy the keys and values first (#1442).
- `toDoubleOrNull()` on Kotlin/Native throws and catches an exception with a stack trace for a text that is no number, so a reader that tries `5px` as a number first took a minute where the JVM took a second. Look at the last character first (#1464).
