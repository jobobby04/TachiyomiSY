package eu.kanade.tachiyomi.data.sync

/**
 * SY-specific file
 */
private const val SOURCE_CATEGORY_UID_PREFIX = "uid:"

internal const val ITEM_KIND_SOURCE_CATEGORY = "sy.source_category"

internal fun sourceCategoryItemKey(uid: Long): String = "$SOURCE_CATEGORY_UID_PREFIX$uid"

internal fun parseSourceCategoryItemKey(key: String): Long? =
    key.takeIf { it.startsWith(SOURCE_CATEGORY_UID_PREFIX) }
        ?.removePrefix(SOURCE_CATEGORY_UID_PREFIX)
        ?.toLongOrNull()
        ?.takeIf { it > 0 }

internal fun ItemId.isSourceCategoryItem(): Boolean =
    this == SOURCE_CATEGORY_ORDER_ID || (kind == ITEM_KIND_SOURCE_CATEGORY && parseSourceCategoryItemKey(key) != null)

internal fun sourceCategoryItemId(uid: Long) = ItemId(ITEM_KIND_SOURCE_CATEGORY, sourceCategoryItemKey(uid))
