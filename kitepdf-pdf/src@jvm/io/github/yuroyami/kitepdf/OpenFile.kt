package io.github.yuroyami.kitepdf

import java.io.File

/**
 * Opens the PDF at [path], loading the WHOLE file into memory first (thin
 * sugar over [PdfDocument.open]; a `KiteFileSource` reads
 * a large file in parts).
 *
 * @throws java.io.IOException when the file can't be read.
 * @throws KiteWrongPasswordException when the document is encrypted and
 *   [password] doesn't authenticate.
 */
public fun PdfDocument.Companion.openFile(
    path: String,
    password: ByteArray = byteArrayOf(),
): PdfDocument = open(File(path).readBytes(), password)
