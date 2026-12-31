package com.wefriendcheck.app.data

import com.wefriendcheck.app.model.DiagnosticSnapshot
import com.wefriendcheck.app.model.FriendCheckRecord
import com.wefriendcheck.app.model.PersistedState
import com.wefriendcheck.app.model.ScanConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Thread-safe local persistence repository storing check records, config, and the latest
 * diagnostic snapshot in a single JSON file written atomically via temp-file rename.
 */
class CheckResultRepository(
    private val stateFile: File,
) {
    private val lock = Any()
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var currentState: PersistedState = loadFromDisk()

    private val _records = MutableStateFlow(currentState.records)
    val records: StateFlow<List<FriendCheckRecord>> = _records.asStateFlow()

    private val _config = MutableStateFlow(currentState.config)
    val config: StateFlow<ScanConfig> = _config.asStateFlow()

    private val _lastDiagnostic = MutableStateFlow(currentState.lastDiagnostic)
    val lastDiagnostic: StateFlow<DiagnosticSnapshot?> = _lastDiagnostic.asStateFlow()

    fun getRecordsSnapshot(): List<FriendCheckRecord> = synchronized(lock) {
        currentState.records.toList()
    }

    fun getConfigSnapshot(): ScanConfig = synchronized(lock) {
        currentState.config
    }

    fun upsertRecord(record: FriendCheckRecord) {
        synchronized(lock) {
            val updated = currentState.records.toMutableList()
            val idx = updated.indexOfFirst { it.key == record.key }
            if (idx >= 0) {
                updated[idx] = record
            } else {
                // If an earlier record only had a display-name fallback key and we now have a
                // real wechatId for the same unique name, upgrade it in place only if safe.
                val fallbackKey = computeRecordKey(record.displayName, "")
                val fallbackIdx = if (record.wechatId.isNotBlank()) {
                    val matches = updated.withIndex().filter {
                        it.value.key == fallbackKey && it.value.wechatId.isBlank()
                    }
                    if (matches.size == 1) matches.first().index else -1
                } else {
                    -1
                }
                if (fallbackIdx >= 0) {
                    updated[fallbackIdx] = record
                } else {
                    updated.add(record)
                }
            }
            // Keep latest checked entries first for quick reading in UI.
            val sorted = updated.sortedByDescending { it.checkedAtMs }
            currentState = currentState.copy(records = sorted)
            persistLocked(currentState)
            _records.value = currentState.records
        }
    }

    fun updateConfig(config: ScanConfig) {
        synchronized(lock) {
            currentState = currentState.copy(config = config)
            persistLocked(currentState)
            _config.value = config
        }
    }

    fun saveDiagnostic(snapshot: DiagnosticSnapshot) {
        synchronized(lock) {
            currentState = currentState.copy(lastDiagnostic = snapshot)
            persistLocked(currentState)
            _lastDiagnostic.value = snapshot
        }
    }

    fun clearAllRecords() {
        synchronized(lock) {
            currentState = currentState.copy(records = emptyList())
            persistLocked(currentState)
            _records.value = emptyList()
        }
    }

    fun findByKey(key: String): FriendCheckRecord? = synchronized(lock) {
        currentState.records.firstOrNull { it.key == key }
    }

    fun findByDisplayName(name: String): List<FriendCheckRecord> = synchronized(lock) {
        val target = name.trim()
        currentState.records.filter { it.displayName.trim() == target }
    }

    fun hasDuplicateDisplayName(name: String): Boolean = findByDisplayName(name).size > 1

    private fun loadFromDisk(): PersistedState {
        if (!stateFile.exists()) return PersistedState()
        return runCatching {
            val raw = stateFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) PersistedState() else json.decodeFromString<PersistedState>(raw)
        }.getOrElse {
            PersistedState()
        }
    }

    private fun persistLocked(state: PersistedState) {
        stateFile.parentFile?.mkdirs()
        val tmpFile = File(stateFile.parentFile, "${stateFile.name}.tmp")
        val content = json.encodeToString(state)
        tmpFile.writeText(content, Charsets.UTF_8)
        if (!tmpFile.renameTo(stateFile)) {
            stateFile.writeText(content, Charsets.UTF_8)
            tmpFile.delete()
        }
    }

    companion object {
        const val STATE_FILE_NAME = "check_state.json"

        fun computeRecordKey(displayName: String, wechatId: String): String {
            val normalizedId = wechatId.trim()
            if (normalizedId.isNotEmpty()) {
                return "wxid::$normalizedId"
            }
            return "name::${displayName.trim()}"
        }
    }
}
