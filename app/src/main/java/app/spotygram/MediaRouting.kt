package app.spotygram

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Routes each open by URI scheme: HTTP(S) streams use the network factory, everything else
 * (spotygram Track URIs) keeps the existing Telegram data source.
 */
@UnstableApi
internal class RoutingDataSourceFactory(
    private val telegramFactory: DataSource.Factory,
    private val httpFactory: DataSource.Factory,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = RoutingDataSource(telegramFactory, httpFactory)
}

@UnstableApi
private class RoutingDataSource(
    private val telegramFactory: DataSource.Factory,
    private val httpFactory: DataSource.Factory,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null
    private var uri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val source =
            when (dataSpec.uri.scheme?.lowercase()) {
                "http", "https" -> httpFactory.createDataSource()
                else -> telegramFactory.createDataSource()
            }
        listeners.forEach(source::addTransferListener)
        delegate = source
        uri = dataSpec.uri
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(delegate) { "RoutingDataSource is not open" }.read(buffer, offset, length)

    override fun getUri(): Uri? = delegate?.uri ?: uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        val source = delegate
        delegate = null
        uri = null
        source?.close()
    }
}
