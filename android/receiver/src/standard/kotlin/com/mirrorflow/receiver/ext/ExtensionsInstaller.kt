package com.mirrorflow.receiver.ext

import com.mirrorflow.receiver.ReceiverApp

/** "standard" flavour: no optional receiver modes. MirrorFlow behaves exactly as the original build. */
object ExtensionsInstaller {
    fun install(app: ReceiverApp) = Unit
}
