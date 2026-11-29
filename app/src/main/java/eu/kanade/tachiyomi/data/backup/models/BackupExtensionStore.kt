package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import mihon.domain.extension.model.ExtensionStore

@Serializable
class BackupExtensionStore(
    // SY -->
    @EncodeDefault
    @ProtoNumber(1) var indexUrl: String = "",
    @EncodeDefault
    @ProtoNumber(2) var name: String = "",
    @ProtoNumber(3) var badgeLabel: String? = null,
    @EncodeDefault
    @ProtoNumber(5) var signingKey: String = "",
    @EncodeDefault
    @ProtoNumber(4) var contactWebsite: String = "",
    @ProtoNumber(6) var contactDiscord: String? = null,
    @ProtoNumber(7) var isLegacy: Boolean? = null,
    @ProtoNumber(8) var extensionListUrl: String? = null,
    @ProtoNumber(9) var iconUrl: String? = null,
    // SY <--
)

val backupExtensionStoreMapper = { store: ExtensionStore ->
    BackupExtensionStore(
        indexUrl = store.indexUrl,
        name = store.name,
        badgeLabel = store.badgeLabel,
        signingKey = store.signingKey,
        contactWebsite = store.contact.website,
        contactDiscord = store.contact.discord,
        isLegacy = store.isLegacy,
        extensionListUrl = store.extensionListUrl,
        iconUrl = store.iconUrl,
    )
}
