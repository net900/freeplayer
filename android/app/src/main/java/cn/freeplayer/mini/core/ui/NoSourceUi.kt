package cn.freeplayer.mini.core.ui

import android.content.Context
import cn.freeplayer.mini.R
import cn.freeplayer.mini.core.source.SourceRegistry
import cn.freeplayer.mini.core.source.SourceStatus
import cn.freeplayer.mini.core.ui.widget.FpStateView

/** True when startup finished and the user still has no installed/active source. */
internal fun SourceRegistry.awaitingSourceChoice(): Boolean =
    initialized.value &&
        active.value == null &&
        needsStartupChoice &&
        status.value !is SourceStatus.Loading

internal fun FpStateView.showNeedSource(context: Context) {
    showEmpty(
        context.getString(R.string.state_need_source),
        context.getString(R.string.state_need_source_hint),
        context.getString(R.string.state_need_source_action),
    ) { Router.openOfficialSources(context) }
}
