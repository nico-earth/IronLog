package app.ironlog.data.food

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** "Try lookup later" (N3.4): barcodes scanned without a connection, retried once when the Food tab opens. */
@Singleton
class PendingBarcodes @Inject constructor(
    @ApplicationContext context: Context,
    private val foods: FoodRepository,
) {
    private val prefs = context.getSharedPreferences("food_pending", Context.MODE_PRIVATE)

    fun add(barcode: String) = prefs.edit { putStringSet(KEY, all() + barcode) }

    private fun all(): Set<String> = prefs.getStringSet(KEY, emptySet()).orEmpty().toSet()

    /** Messages to show in the app. A code that still can't be reached stays for next time; the first failure stops. */
    suspend fun retry(): List<String> {
        val messages = mutableListOf<String>()
        for (code in all()) {
            val message = when (val r = foods.lookup(code)) {
                is ScanResult.Found -> "Found ${foods.detail(r.foodId)?.food?.name ?: code}, scanned earlier. It's in search now."
                is ScanResult.Unavailable -> return messages
                else -> "$code isn't complete in Open Food Facts. Scan it again to create it."
            }
            messages += message
            prefs.edit { putStringSet(KEY, all() - code) }
        }
        return messages
    }

    private companion object {
        const val KEY = "codes"
    }
}
