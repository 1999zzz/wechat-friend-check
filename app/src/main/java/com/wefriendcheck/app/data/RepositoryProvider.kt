package com.wefriendcheck.app.data

import android.content.Context
import java.io.File

/**
 * Process-wide singleton provider so MainActivity and WeChatCheckAccessibilityService
 * share the exact same in-memory StateFlows and file lock.
 */
object RepositoryProvider {
    @Volatile
    private var instance: CheckResultRepository? = null

    fun get(context: Context): CheckResultRepository {
        return instance ?: synchronized(this) {
            instance ?: CheckResultRepository(
                File(context.applicationContext.filesDir, CheckResultRepository.STATE_FILE_NAME),
            ).also { instance = it }
        }
    }
}
