package com.alphaassets.wfa.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import com.alphaassets.core.Failure
import com.alphaassets.core.Keep
import com.alphaassets.core.Kept
import com.alphaassets.core.OnPhone
import com.alphaassets.core.Waiting
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlinx.serialization.json.Json

/**
 * What the phone keeps: the last answers, the changes that wait, the sign-in and the full copy. All of it is sealed, the
 * names of the rows too: someone who reads the file sees random letters, sizes and times.
 */
class PhoneKeep(private val context: Context, private val vault: Vault = Vault(context)) : SQLiteOpenHelper(context, NAME, null, 1), Keep {
    private val file get() = File(context.filesDir, "copy")
    /** The database had to be made although this phone had one: Android throws a damaged one away. */
    private var remade = false

    init { setWriteAheadLoggingEnabled(true) }

    /** When the key or the database is gone, nothing here opens any more: start clean, the person signs in again. The database comes first, see [onCreate]. */
    private val ready by lazy {
        val db = writableDatabase
        vault.seal(ByteArray(0), "")
        if (vault.lost) for (table in listOf("answers", "waiting", "kept")) db.delete(table, null, null)
        if (vault.lost || remade) file.delete()
    }

    override val emptied get() = safely { ready; vault.lost || remade }

    override fun onCreate(db: SQLiteDatabase) {
        remade = vault.used
        db.execSQL("CREATE TABLE answers (id TEXT PRIMARY KEY, etag TEXT, at INTEGER NOT NULL, body BLOB NOT NULL)")
        db.execSQL("CREATE TABLE waiting (id TEXT PRIMARY KEY, made INTEGER NOT NULL, body BLOB NOT NULL)")
        db.execSQL("CREATE TABLE kept (id TEXT PRIMARY KEY, body BLOB NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    override fun answer(who: String, database: Int, path: String): Kept? = try {
        val name = "answer $who $database $path"
        row("SELECT body, etag, at FROM answers WHERE id = ?", vault.label(name)) { body, etag, at -> vault.open(body, name)?.let { Kept(unpack(it), etag, at) } }
    } catch (_: SQLiteException) { null } catch (_: IOException) { null }                   // can't be read: the server has it

    override fun save(who: String, database: Int, path: String, answer: Kept) {
        val name = "answer $who $database $path"
        try { put("answers", fields("id" to vault.label(name), "etag" to answer.etag, "at" to answer.at, "body" to vault.seal(pack(answer.text), name))) } catch (_: SQLiteException) { /* no room for a copy */ } catch (_: IOException) { }
    }

    override fun forgetAnswers() = safely { writableDatabase.delete("answers", null, null); Unit }

    override fun waiting(): List<Waiting> = safely {
        readableDatabase.rawQuery("SELECT id, body FROM waiting ORDER BY made", null).use { rows ->
            buildList {
                while (rows.moveToNext()) vault.open(rows.getBlob(1), "waiting ${rows.getString(0)}")?.let { runCatching { OnPhone.decodeFromString<Waiting>(it.decodeToString()) }.getOrNull() }?.let(::add)
            }
        }
    }

    override fun save(change: Waiting, instead: String) = safely {
        val row = fields("id" to change.key, "made" to change.made, "body" to vault.seal(Json.encodeToString(change).encodeToByteArray(), "waiting ${change.key}"))
        // One statement either way: SQLite does all of it or nothing.
        if (instead == change.key || writableDatabase.update("waiting", row, "id = ?", arrayOf(instead)) == 0) put("waiting", row)
    }

    override fun remove(key: String) = safely { writableDatabase.delete("waiting", "id = ?", arrayOf(key)); Unit }

    override fun read(name: String): String? = safely { ready; row("SELECT body, NULL, 0 FROM kept WHERE id = ?", vault.label("kept $name")) { body, _, _ -> vault.open(body, "kept $name")?.decodeToString() } }

    override fun write(name: String, value: String?) = safely {
        val id = vault.label("kept $name")
        if (value == null) { writableDatabase.delete("kept", "id = ?", arrayOf(id)); Unit } else put("kept", fields("id" to id, "body" to vault.seal(value.encodeToByteArray(), "kept $name")))
    }

    override fun copy(): ByteArray? = safely { file.takeIf(File::exists)?.readBytes()?.let { vault.open(it, "copy") } }

    /** Written next to the old copy first: a copy that breaks off never replaces a good one. */
    override fun saveCopy(file: ByteArray?) = safely {
        if (file == null) { this.file.delete(); return@safely }
        val fresh = File(context.filesDir, "copy.new")
        try {
            fresh.outputStream().use { it.write(vault.seal(file, "copy")); it.fd.sync() }
            if (!fresh.renameTo(this.file)) throw IOException("Can't put the copy in its place")
        } catch (e: IOException) { fresh.delete(); throw e }
    }

    /** A full or broken storage is a [Failure] like the others: the screens know how to say it. */
    private inline fun <T> safely(what: () -> T): T = try { what() } catch (e: SQLiteException) { throw Failure.NoRoom(e) } catch (e: IOException) { throw Failure.NoRoom(e) }

    /** Packed small before it is sealed: Android can't read back a row of more than 2 MB. */
    private fun pack(text: String): ByteArray = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(text.encodeToByteArray()) } }.toByteArray()
    private fun unpack(packed: ByteArray): String = InflaterInputStream(packed.inputStream()).use { it.readBytes() }.decodeToString()

    private fun fields(vararg all: Pair<String, Any?>) = ContentValues().apply {
        for ((name, value) in all) when (value) {
            null -> putNull(name)
            is ByteArray -> put(name, value)
            is Long -> put(name, value)
            else -> put(name, value.toString())
        }
    }

    private fun put(table: String, row: ContentValues) {
        if (writableDatabase.insertWithOnConflict(table, null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) throw SQLiteException("Not written")
    }

    private fun <T> row(sql: String, id: String, read: (ByteArray, String?, Long) -> T?): T? =
        readableDatabase.rawQuery(sql, arrayOf(id)).use { if (it.moveToFirst()) read(it.getBlob(0), it.getString(1), it.getLong(2)) else null }

    companion object { const val NAME = "wallet.db" }
}
