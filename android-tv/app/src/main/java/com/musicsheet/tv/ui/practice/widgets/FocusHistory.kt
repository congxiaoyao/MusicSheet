package com.musicsheet.tv.ui.practice.widgets

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester

/**
 * 顶栏/面板控件的焦点历史:记录进入播放头焦点之前最后一个获得焦点的控件,
 * 退出播放头焦点(上键/返回)时把焦点还给那个控件。
 */
class FocusHistory {
    private var lastRequester: FocusRequester? = null

    fun record(requester: FocusRequester) {
        lastRequester = requester
    }

    fun restore(): Boolean {
        val r = lastRequester ?: return false
        return runCatching { r.requestFocus() }.isSuccess
    }

    /** 控件从组合树移除时清掉记录,避免恢复到已失效节点 */
    fun forget(requester: FocusRequester) {
        if (lastRequester === requester) lastRequester = null
    }

    fun clear() {
        lastRequester = null
    }
}

val LocalFocusHistory = staticCompositionLocalOf<FocusHistory?> { null }
