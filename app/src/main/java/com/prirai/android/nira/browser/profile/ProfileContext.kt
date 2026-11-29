package com.prirai.android.nira.browser.profile

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** Unwraps [ProfileContext]s so shared, app-wide storage always uses the real app directories. */
fun Context.realContext(): Context {
    var c: Context = this
    while (c is ProfileContext) c = c.baseContext
    return c
}

/**
 * Gives one profile its own files, databases, caches and engine directory by redirecting the
 * storage locations of the context handed to Components (history, bookmarks, tabs/session,
 * thumbnails, Gecko config ...). The "Default" profile uses the plain app context so existing
 * data stays where it is.
 *
 * SharedPreferences are deliberately NOT redirected (they hold app-wide settings and the profile
 * list itself). getApplicationContext() is not overridden either: libraries that cast it to
 * Application would crash.
 */
class ProfileContext(base: Context, val profile: BrowserProfile) : ContextWrapper(base) {
    private val root = File(base.filesDir, "profiles/${profile.id}").apply { mkdirs() }
    private val filesRoot = File(root, "files").apply { mkdirs() }
    private val dbRoot = File(root, "databases").apply { mkdirs() }
    private val cacheRoot = File(root, "cache").apply { mkdirs() }

    /** Directory passed to Gecko as `-profile`. */
    fun geckoProfileDir(): File = File(root, "gecko").apply { mkdirs() }

    override fun getFilesDir(): File = filesRoot
    override fun getCacheDir(): File = cacheRoot
    override fun getNoBackupFilesDir(): File = filesRoot
    override fun getDatabasePath(name: String): File = File(dbRoot, name)
    override fun getDir(name: String, mode: Int): File = File(root, "app_$name").apply { mkdirs() }

    override fun openFileInput(name: String): FileInputStream = FileInputStream(File(filesRoot, name))
    override fun openFileOutput(name: String, mode: Int): FileOutputStream =
        FileOutputStream(File(filesRoot, name), mode and MODE_APPEND != 0)

    override fun deleteFile(name: String): Boolean = File(filesRoot, name).delete()
    override fun fileList(): Array<String> = filesRoot.list() ?: emptyArray()
    override fun databaseList(): Array<String> = dbRoot.list() ?: emptyArray()
    override fun deleteDatabase(name: String): Boolean = SQLiteDatabase.deleteDatabase(getDatabasePath(name))

    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
        errorHandler: DatabaseErrorHandler?,
    ): SQLiteDatabase = SQLiteDatabase.openDatabase(
        getDatabasePath(name).path,
        factory,
        SQLiteDatabase.CREATE_IF_NECESSARY,
        errorHandler,
    )
}
