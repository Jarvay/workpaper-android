package jarvay.workpaper.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.getLongOrNull
import androidx.core.database.getStringOrNull
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.gson.Gson

val Migration_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.beginTransaction()
        try {
            db.execSQL(
                """
                CREATE TABLE `wallpapers` (`id` INTEGER NOT NULL, `albumId` INTEGER NOT NULL, `contentUri` TEXT NOT NULL,
                PRIMARY KEY(`id`))
            """.trimIndent()
            )

            val gson = Gson()
            db.query("SELECT * FROM albums").use { cursor ->
                val idIndex = cursor.getColumnIndex("id")
                val urisIndex = cursor.getColumnIndex("wallpaperUris")
                while (cursor.moveToNext()) {
                    val albumId = if (idIndex >= 0) cursor.getLongOrNull(idIndex) else null
                    val wallpaperUrisString =
                        if (urisIndex >= 0) cursor.getStringOrNull(urisIndex) else null
                    if (albumId == null || wallpaperUrisString.isNullOrBlank()) continue

                    val wallpaperUris = try {
                        gson.fromJson(wallpaperUrisString, Array<String>::class.java)?.toList()
                    } catch (_: Exception) {
                        null
                    } ?: continue

                    wallpaperUris.forEach { uri ->
                        db.insert(
                            "wallpapers",
                            SQLiteDatabase.CONFLICT_NONE,
                            ContentValues().apply {
                                put("albumId", albumId)
                                put("contentUri", uri)
                            }
                        )
                    }
                }
            }

            db.execSQL("ALTER TABLE albums DROP COLUMN wallpaperUris")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

val Migration_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_rule_album_relations_ruleId` ON `rule_album_relations` (ruleId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_rule_album_relations_albumId` ON `rule_album_relations` (albumId)")
    }
}

val Migration_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE albums ADD COLUMN hideCover INTEGER NOT NULL DEFAULT 0")
    }
}

val Migration_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE rules ADD COLUMN wallpaperSource TEXT NOT NULL DEFAULT 'ALBUM'")
        db.execSQL("ALTER TABLE rules ADD COLUMN webWallpaperApi TEXT NOT NULL DEFAULT 'BING'")
    }
}