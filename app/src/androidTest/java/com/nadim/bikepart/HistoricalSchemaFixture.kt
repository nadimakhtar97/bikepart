package com.nadim.bikepart

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.nadim.bikepart.shop.LocalBackup
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Test-only reconstruction: historical DDL, indices, columns and identity, never a version relabel. */
internal object HistoricalSchemaFixture {
    fun reconstruct(context: Context, sourceName: String, version: Int, targetName: String = sourceName) {
        val trusted = schema(context, version)
        val staging = File(context.cacheDir, "historical-${UUID.randomUUID()}.db")
        try {
            SQLiteDatabase.openDatabase(context.getDatabasePath(sourceName).path, null, SQLiteDatabase.OPEN_READONLY).use { source ->
                SQLiteDatabase.openOrCreateDatabase(staging, null).use { target ->
                    target.beginTransaction()
                    try {
                        val entities = trusted.getJSONArray("entities")
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            target.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                            val indices = entity.optJSONArray("indices") ?: JSONArray()
                            for (j in 0 until indices.length()) target.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                            val fields = entity.getJSONArray("fields")
                            val columns = (0 until fields.length()).map { fields.getJSONObject(it).getString("columnName") }
                            val exists = source.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name = ?", arrayOf(table)).use { it.moveToFirst() }
                            if (exists) {
                                // Every old column must really exist; missing source data is a broken fixture.
                                source.rawQuery("SELECT ${columns.joinToString(", ") { "`$it`" }} FROM `$table`", null).use { rows ->
                                    while (rows.moveToNext()) {
                                        val values = ContentValues()
                                        columns.forEachIndexed { index, column ->
                                            when (rows.getType(index)) {
                                                Cursor.FIELD_TYPE_NULL -> values.putNull(column)
                                                Cursor.FIELD_TYPE_INTEGER -> values.put(column, rows.getLong(index))
                                                Cursor.FIELD_TYPE_STRING -> values.put(column, rows.getString(index))
                                                else -> error("Unsupported historical fixture value: $table.$column")
                                            }
                                        }
                                        target.insertOrThrow(table, null, values)
                                    }
                                }
                            }
                        }
                        val setup = trusted.getJSONArray("setupQueries")
                        for (i in 0 until setup.length()) target.execSQL(setup.getString(i))
                        target.rawQuery("PRAGMA foreign_key_check", null).use { check(!it.moveToFirst()) }
                        target.rawQuery("PRAGMA integrity_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok") }
                        target.version = version
                        target.setTransactionSuccessful()
                    } finally { target.endTransaction() }
                }
            }
            // Source Room connections must be closed when replacing the same test database.
            context.deleteDatabase(targetName)
            staging.copyTo(context.getDatabasePath(targetName), overwrite = false)
        } finally { staging.delete(); File(staging.path + "-journal").delete() }
    }

    /** Export actual historical SQLite metadata and rows into the unchanged portable format 1. */
    fun capture(context: Context, name: String, target: File, blobs: Map<String, ByteArray>): File {
        val entries = linkedMapOf<String, ByteArray>()
        val metadata = JSONArray()
        val manifest: JSONObject
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val trusted = schema(context, db.version)
            val entities = trusted.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val table = entities.getJSONObject(i).getString("tableName")
                if (table in LocalBackup.deviceTables) continue
                val columns = JSONArray()
                db.rawQuery("PRAGMA table_info(`$table`)", null).use { cursor -> while (cursor.moveToNext()) {
                    columns.put(JSONObject().put("name", cursor.getString(1)).put("type", cursor.getString(2))
                        .put("notNull", cursor.getInt(3)).put("default", cursor.getString(4) ?: JSONObject.NULL).put("primaryKey", cursor.getInt(5)))
                } }
                val keys = JSONArray()
                db.rawQuery("PRAGMA foreign_key_list(`$table`)", null).use { cursor -> while (cursor.moveToNext()) {
                    keys.put(JSONObject().put("table", cursor.getString(2)).put("from", cursor.getString(3)).put("to", cursor.getString(4)))
                } }
                val rows = db.rawQuery("SELECT * FROM `$table`", null).use { cursor -> buildList {
                    add(cursor.columnNames.toList())
                    while (cursor.moveToNext()) add(cursor.columnNames.indices.map { if (cursor.isNull(it)) null else cursor.getString(it) })
                } }
                entries["tables/$table.csv"] = LocalBackup.csv(rows)
                metadata.put(JSONObject().put("name", table).put("columns", columns).put("foreignKeys", keys).put("rowCount", rows.size - 1))
            }
            val ddl = JSONArray()
            db.rawQuery("SELECT sql FROM sqlite_master WHERE type IN ('table','index') AND sql IS NOT NULL AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata','room_master_table') ORDER BY type DESC,name", null).use { cursor ->
                while (cursor.moveToNext()) ddl.put(cursor.getString(0))
            }
            entries["schema.json"] = JSONObject().put("roomVersion", db.version).put("roomIdentity", trusted.getString("identityHash"))
                .put("tables", metadata).put("sqliteSchema", ddl).toString().toByteArray(Charsets.UTF_8)
            manifest = db.rawQuery("SELECT datasetId,revision FROM shop_state WHERE id=1", null).use { state ->
                check(state.moveToFirst())
                JSONObject().put("exportVersion", LocalBackup.FORMAT_VERSION).put("roomVersion", db.version)
                    .put("datasetId", state.getString(0)).put("revision", state.getLong(1).toString())
            }
        }
        val dependencies = JSONArray()
        blobs.forEach { (hash, bytes) ->
            check(LocalBackup.hash(bytes) == hash)
            entries["blobs/$hash"] = bytes
            dependencies.put(JSONObject().put("sha256", hash).put("size", bytes.size))
        }
        val files = JSONArray()
        entries.forEach { (path, bytes) -> files.put(JSONObject().put("path", path).put("size", bytes.size).put("sha256", LocalBackup.hash(bytes))) }
        manifest.put("captureId", UUID.randomUUID().toString()).put("capturedAt", "1").put("complete", true)
            .put("encoding", "UTF-8").put("tables", metadata).put("files", files).put("dependencies", dependencies)
        entries["manifest.json"] = manifest.toString().toByteArray(Charsets.UTF_8)
        ZipOutputStream(target.outputStream()).use { zip -> entries.forEach { (path, bytes) ->
            zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
        } }
        return target
    }

    private fun schema(context: Context, version: Int): JSONObject = context.assets
        .open("com.nadim.bikepart.shop.ShopDatabase/$version.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
}
