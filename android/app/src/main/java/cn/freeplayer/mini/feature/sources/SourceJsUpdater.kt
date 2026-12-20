package cn.freeplayer.mini.feature.sources

import cn.freeplayer.mini.AppContainer
import cn.freeplayer.mini.core.model.SourceRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Downloads, validates and atomically replaces an installed local-JS gateway. */
internal object SourceJsUpdater {
    /** @return true when a new script was installed, false when already current. */
    suspend fun update(container: AppContainer, record: SourceRecord): Boolean =
        withContext(Dispatchers.IO) {
            container.sources.updateLocalJsSource(record)
        }
}
