package ch.ilyas.iptvtv

import android.app.Application
import ch.ilyas.iptvtv.core.Images
import ch.ilyas.iptvtv.core.Repo

class NoaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ch.ilyas.iptvtv.core.Prefs.get(this).persistBuiltInCredentials()
        Repo.init(this)
        Images.init(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // La box manque de mémoire : on libère les images en cache (elles restent sur disque).
        if (level >= TRIM_MEMORY_RUNNING_LOW) Images.clearMemory()
    }
}
