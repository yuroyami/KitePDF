# Module kitepdf-core

The shared base of every format artifact. It holds the common document API (`KiteDocument` and `KitePage`), the geometry types, the `KiteCanvas` drawing interface, the image of a page of any format in plain Kotlin (`KitePage.toPng`), the search over any document (`KiteDocument.search`), the font code (TrueType, CFF and Type 1, with OpenType layout), the stream filters, color management, and what the writers of every format share: ZIP packages, an XML tree that keeps what it does not change, and fonts built from glyph outlines. The cryptography of signatures is here too: hashes, RSA and ECDSA checks, X.509 certificates, revocation data, Canonical XML and XML signatures.

You do not add this artifact yourself. Each format artifact brings it.
