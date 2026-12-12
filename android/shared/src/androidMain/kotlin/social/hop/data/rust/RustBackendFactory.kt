package social.hop.data.rust

import android.content.Context
import java.io.File
import social.hop.data.HopBackend

/** Real factory, compiled only when the uniffi bindings are present (see app/build.gradle.kts). */
object RustBackendFactory {
    const val AVAILABLE = true

    fun create(context: Context): HopBackend {
        HopAndroid.init(context)
        return RustBackend(File(context.filesDir, "hop"))
    }
}
