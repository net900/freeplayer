package cn.freeplayer.mini.feature.login

import android.app.Activity
import android.os.Bundle

/** Exported entry point: never forwards data/extras or creates a login session. */
class LoginReturnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val data = intent.data
            if (BrowserSmsLogin.isReturn(intent.action, data?.scheme, data?.encodedAuthority)) {
                LoginActivity.returnToActiveBrowserLogin(this)
            }
        } finally {
            finish()
        }
    }
}
