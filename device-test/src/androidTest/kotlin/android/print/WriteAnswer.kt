package android.print

/** The answer of a print adapter to a write: the constructor of the framework's callback is visible inside this package only. */
internal class WriteAnswer(private val answer: (String) -> Unit) : PrintDocumentAdapter.WriteResultCallback() {
    override fun onWriteFinished(pages: Array<out PageRange>?) = answer("finished")
    override fun onWriteFailed(error: CharSequence?) = answer("failed $error")
    override fun onWriteCancelled() = answer("cancelled")
}

/** The answer of a print adapter to a layout, as [WriteAnswer] has it to a write. */
internal class LayoutAnswer(private val answer: (String) -> Unit) : PrintDocumentAdapter.LayoutResultCallback() {
    override fun onLayoutFinished(info: PrintDocumentInfo?, changed: Boolean) = answer("finished")
    override fun onLayoutFailed(error: CharSequence?) = answer("failed $error")
    override fun onLayoutCancelled() = answer("cancelled")
}
