package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.Item

/** Host-owned local shelves the V2 catalog cannot read from JavaScript. */
class V2LocalLibrary(
    internal val followItems: suspend (String) -> List<Item>,
    internal val reservationItems: suspend (String) -> List<Item>,
)
