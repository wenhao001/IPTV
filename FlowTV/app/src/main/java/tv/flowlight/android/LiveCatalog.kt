package tv.flowlight.android

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.*
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

internal class LiveCatalog(context: Context, private val vault: Vault) :
    SQLiteOpenHelper(context, "live.db", null, 1) {
    data class Snapshot(val items: List<Entry>, val time: Long) {
        val expired get() = System.currentTimeMillis() - time !in 0L until 6 * 3600000L
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE live(owner TEXT, part INTEGER, stamp INTEGER, data BLOB, PRIMARY KEY(owner,part))")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit
    // Accessed only on the serial catalog executor. Keep one recently browsed directory.
    private var recent: Pair<String, Snapshot>? = null
    fun remove(owner: String) {
        if (recent?.first == owner) recent = null
        writableDatabase.delete("live","owner=?",arrayOf(owner))
    }

    fun read(src: Source): Snapshot? = runCatching {
        recent?.let { if (it.first == src.key) return it.second }
        val bytes = ByteArrayOutputStream()
        var stamp = 0L
        readableDatabase.rawQuery("SELECT stamp,data FROM live WHERE owner=? ORDER BY part", arrayOf(src.key)).use {
            while (it.moveToNext()) {
                stamp = it.getLong(0)
                bytes.write(it.getBlob(1))
            }
        }
        if (stamp == 0L) return null
        val data = bytes.toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, vault.key, GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(src.key.toByteArray())
        val plain = cipher.doFinal(data,12,data.size-12)
        DataInputStream(GZIPInputStream(plain.inputStream()).buffered()).use { input ->
            val header = input.readInt()
            val size = if (header == -2 || header == -3) input.readInt() else header
            Snapshot(List(size) { Entry(input.readUTF(), input.readUTF(), input.readUTF(), true,
                guideId = if (header == -2 || header == -3) input.readUTF() else "",poster=if(header == -3) input.readUTF() else "") }, if (header == -3) stamp else 0L)
        }
    }.getOrNull()?.also { recent = src.key to it }

    fun refresh(src: Source): Snapshot {
        val items = src.catalog(0)
        check(items.isNotEmpty())
        val snap = Snapshot(items, System.currentTimeMillis())
        // Cache failure must not prevent browsing a successfully downloaded catalog.
        runCatching {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(GZIPOutputStream(bytes).buffered()).use { out ->
                out.writeInt(-3)
                out.writeInt(items.size)
                items.forEach { out.writeUTF(it.title); out.writeUTF(it.url); out.writeUTF(it.group); out.writeUTF(it.guideId); out.writeUTF(it.poster.take(8192)) }
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, vault.key)
            cipher.updateAAD(src.key.toByteArray())
            val encrypted = cipher.iv + cipher.doFinal(bytes.toByteArray())
            if (Thread.currentThread().isInterrupted) return snap
            val db = writableDatabase
            db.beginTransaction()
            try {
                remove(src.key)
                for (i in encrypted.indices step 262144) {
                    db.execSQL("INSERT INTO live VALUES(?,?,?,?)", arrayOf(src.key, i, snap.time,
                        encrypted.copyOfRange(i, minOf(i+262144, encrypted.size))))
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }.onFailure { android.util.Log.w("FlowTV","Live cache write failed") }
        recent = src.key to snap
        return snap
    }
}
