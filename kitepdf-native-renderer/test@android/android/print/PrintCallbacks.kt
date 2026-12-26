package android.print

/**
 * The answers of a print adapter, for a test: the constructors of the framework's callbacks are visible
 * inside this package only.
 */
internal class RecordingWrite(private val answer: (String) -> Unit) : PrintDocumentAdapter.WriteResultCallback() {
    override fun onWriteFinished(pages: Array<out PageRange>?) = answer("finished ${pages?.toList()}")
    override fun onWriteFailed(error: CharSequence?) = answer("failed $error")
    override fun onWriteCancelled() = answer("cancelled")
}

/** The answers to a layout, as [RecordingWrite] has those to a write. */
internal class RecordingLayout(private val answer: (String) -> Unit) : PrintDocumentAdapter.LayoutResultCallback() {
    override fun onLayoutFinished(info: PrintDocumentInfo?, changed: Boolean) = answer("finished ${info?.pageCount}")
    override fun onLayoutFailed(error: CharSequence?) = answer("failed $error")
    override fun onLayoutCancelled() = answer("cancelled")
}
