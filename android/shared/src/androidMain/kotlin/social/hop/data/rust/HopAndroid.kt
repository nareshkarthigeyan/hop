package social.hop.data.rust

import android.content.Context
import android.util.Log

/**
 * Process-wide native setup. hop-core is used through JNA, but one call goes
 * through plain JNI: handing iroh the application context so it can read the
 * phone's own DNS servers instead of falling back to public resolvers.
 */
object HopAndroid {
    @Volatile private var done = false

    @JvmStatic private external fun installContext(context: Context)

    fun init(context: Context) {
        if (done) return
        synchronized(this) {
            if (done) return
            done = true
            try {
                System.loadLibrary("hop_core")
                installContext(context.applicationContext)
            } catch (e: Throwable) {
                // Not fatal: iroh falls back to public DNS resolvers.
                Log.w("hop", "native context setup failed", e)
            }
        }
    }
}
