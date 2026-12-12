# Module kitepdf-hyphenation

The hyphenation patterns that KitePDF bundles: 71 language sets of the hyph-utf8 project, with their exception lists. EPUB layout and the PDF text writer use a set once the app registers it.

- Each set is a property of `HyphenationSets`, such as `HyphenationSets.EnUs` or `HyphenationSets.De1996`.
- Register the sets an app needs with `Hyphenator.register` of `kitepdf-epub`. A shrinker (R8, Kotlin/Native, Kotlin/JS, Wasm) then keeps only those sets.
- `HyphenationSets.all` names every set. An app that reads it keeps all of them, about 3 MB.
- The `kitepdf` artifact depends on this module and registers every set the first time `KiteDoc` or the text writer is used.

```kotlin
Hyphenator.register(HyphenationSets.EnUs, HyphenationSets.Fr)
```

Only sets whose licence lets an Apache-2.0 library carry them are bundled. For another language, implement `HyphenationSet` from `kitepdf-core` and register it the same way.
