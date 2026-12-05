package eu.kanade.tachiyomi.source.online

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import exh.metadata.metadata.RaisedSearchMetadata
import exh.metadata.metadata.raiseMetadata
import exh.metadata.metadata.syMetadata
import exh.metadata.metadata.toMemo
import kotlin.reflect.KClass

/**
 * SY-specific file
 *
 * LEWD!
 */
interface MetadataSource<M : RaisedSearchMetadata, I> : Source {
    /**
     * The class of the metadata used by this source
     */
    val metaClass: KClass<M>

    /**
     * Parse the supplied input into the supplied metadata object
     */
    suspend fun parseIntoMetadata(metadata: M, input: I)

    /**
     * Use reflection to create a new instance of metadata
     */
    fun newMetaInstance(): M

    /**
     * Parses metadata from the input and then copies it into the manga
     *
     * The metadata is stored in the manga's memo
     */
    suspend fun parseToManga(manga: SManga, input: I): SManga {
        val metadata = manga.memo.syMetadata()?.raiseMetadata(metaClass) ?: newMetaInstance()
        parseIntoMetadata(metadata, input)
        manga.memo = metadata.toMemo()
        return metadata.createMangaInfo(manga)
    }

    /**
     * Try to first get the metadata from the manga's memo. If the metadata is not there, calls the
     * input producer and parses the metadata from the input
     *
     * If the metadata needs to be parsed from the input producer, the resulting parsed metadata will
     * also be stored in the manga's memo
     */
    suspend fun fetchOrLoadMetadata(manga: SManga, inputProducer: suspend () -> I): M {
        val meta = manga.memo.syMetadata()?.raiseMetadata(metaClass)

        return meta ?: inputProducer().let { input ->
            val newMeta = newMetaInstance()
            parseIntoMetadata(newMeta, input)
            manga.memo = newMeta.toMemo()
            newMeta
        }
    }
}
