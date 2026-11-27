package com.driveos.core.data

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.driveos.core.data.proto.AppSettingsProto
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

/** Proto DataStore serializer for [AppSettingsProto]. */
class AppSettingsSerializer @Inject constructor() : Serializer<AppSettingsProto> {
    override val defaultValue: AppSettingsProto = AppSettingsProto.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): AppSettingsProto = try {
        AppSettingsProto.parseFrom(input)
    } catch (e: InvalidProtocolBufferException) {
        throw CorruptionException("Cannot read app settings proto", e)
    }

    override suspend fun writeTo(t: AppSettingsProto, output: OutputStream) = t.writeTo(output)
}
