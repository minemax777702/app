package com.mok.buylist

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mok.buylist.data.AppDatabase
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Реальная SQLite-база v24 и штатная проверка итоговой схемы Room. */
@RunWith(AndroidJUnit4::class)
class RoomMigrationTest {
    @Test fun v24PreservesCatalogPricesAndArchive() = checkUpgrade(false)
    @Test fun simulatedV25PreservesWeightedFlag() = checkUpgrade(true)

    private fun checkUpgrade(from25: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = if (from25) "migration-test-25.db" else "migration-test-24.db"
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            val schema = instrumentation.context.assets
                .open("com.mok.buylist.data.AppDatabase/24.json").bufferedReader().use {
                    JSONObject(it.readText()).getJSONObject("database")
                }
            assertEquals(24, schema.getInt("version"))
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    val placeholder = "\$" + "{TABLE_NAME}"
                    db.execSQL(entity.getString("createSql").replace(placeholder, table))
                    // Room omits the indices property for tables without secondary indices.
                    val indices = entity.optJSONArray("indices")
                    if (indices != null) {
                        for (j in 0 until indices.length()) {
                            db.execSQL(indices.getJSONObject(j).getString("createSql").replace(placeholder, table))
                        }
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                db.execSQL("INSERT INTO items (id,name,nameKey,createdAt) VALUES ('item-fixture','Молоко','молоко',100)")
                db.execSQL("INSERT INTO custom_products (id,name,barcode,updatedAt,deleted,estimatedPriceKopecks,isWeighted) VALUES ('custom-fixture','Молоко','4607078115610',100,0,12999,0)")
                db.execSQL("INSERT INTO stores (id,name,nameKey,updatedAt,deleted) VALUES ('store-fixture','Магазин','магазин',100,0)")
                db.execSQL("INSERT INTO store_products (storeId,productKey,priceKopecks,updatedAt,deleted) VALUES ('store-fixture','custom:custom-fixture',12999,100,0)")
                db.execSQL("INSERT INTO custom_product_barcodes (productId,code,updatedAt,deleted) VALUES ('custom-fixture','4607078115627',101,0)")
                db.execSQL("INSERT INTO lenta_products (id,name,image,pack,priceKopecks,priceType,ean,address,storeId,channel,fetchedAt,updatedAt) VALUES (10,'Яблоки','','1 кг',9999,'card','','',50,'locc',100,101)")
                db.execSQL("INSERT INTO archived_lists (id,completedAt,itemCount,items,uid) VALUES (1,100,1,'Молоко','archive-fixture')")
                if (from25) {
                    // v25 has one nullable column more than v24; no committed v25 export exists.
                    db.execSQL("ALTER TABLE lenta_products ADD COLUMN isWeighted INTEGER")
                    db.execSQL("UPDATE lenta_products SET isWeighted=1 WHERE id=10")
                }
                db.version = if (from25) 25 else 24
            }
            val migrated = AppDatabase.create(context, name)
            try {
                val db = migrated.openHelper.writableDatabase
                assertEquals(27, db.version)
                db.query("SELECT plannedStoreId,plannedStoreAt FROM items WHERE id='item-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals("", it.getString(0)); assertEquals(0L, it.getLong(1))
                }
                db.query("SELECT name,estimatedPriceKopecks FROM custom_products WHERE id='custom-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals("Молоко", it.getString(0)); assertEquals(12999L, it.getLong(1))
                }
                db.query("SELECT priceKopecks FROM store_products WHERE storeId='store-fixture' AND productKey='custom:custom-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals(12999L, it.getLong(0))
                }
                db.query("SELECT code FROM custom_product_barcodes WHERE productId='custom-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals("4607078115627", it.getString(0))
                }
                db.query("SELECT isWeighted FROM lenta_products WHERE id=10").use {
                    assertTrue(it.moveToFirst())
                    if (from25) assertEquals(1, it.getInt(0)) else assertTrue(it.isNull(0))
                }
                db.query("SELECT items FROM archived_lists WHERE uid='archive-fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals("Молоко", it.getString(0))
                }
                for (table in listOf("archive_receipts", "receipt_links")) {
                    db.query("SELECT count(*) FROM " + table).use {
                        assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
                    }
                }
                db.query("PRAGMA integrity_check").use {
                    assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0))
                }
            } finally { migrated.close() }
        } finally { context.deleteDatabase(name) }
    }
}
