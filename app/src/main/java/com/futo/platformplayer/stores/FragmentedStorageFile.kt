package com.futo.platformplayer.stores

import com.futo.platformplayer.logging.Logger
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.io.File


@Serializable
open class FragmentedStorageFile() {
    @kotlinx.serialization.Transient
    private val _lock = Object();

    private val TAG = "FragmentedStorageFile";

    @Transient
    private var _file: File? = null;

    @Transient
    private var _bakFile: File? = null;


    fun getUnderlyingFile(): File? {
        return _file;
    }

    fun withFile(file: File, bakFile: File?): FragmentedStorageFile {
        _file = file;
        _bakFile = bakFile;
        return this;
    }

    //fork: store-scope - written by StorageWriter (a thread of its own for the life of the process), no longer in the
    //coroutine scope StateApp had when this file was loaded: a background worker's or an ended activity's scope
    //silently dropped every save after it (settings, enabled sources, Watch Later's order, sync data, ...).
    /** Writes this file in the background, with what it holds when the write runs (the latest state wins). */
    fun save() {
        StorageWriter.save(this);
    }
    fun saveBlocking() {
        synchronized(_lock) {
            val file = _file;
            if (file == null) {
                Logger.w(TAG, "Failed to flush settings because file was null.")
                return;
            }

            if (file.exists()) {
                val bakFile = _bakFile;
                if (bakFile != null) {
                    file.copyTo(bakFile, true);
                }
            }

            val json = encode();
            file.writeText(json);
        }
    }

    fun delete() {
        if(_file?.exists() ?: false)
            _file?.delete();
        if(_bakFile?.exists() ?: false)
            _bakFile?.delete();
    }

    open fun encode(): String {
        return "{}";
    }
}