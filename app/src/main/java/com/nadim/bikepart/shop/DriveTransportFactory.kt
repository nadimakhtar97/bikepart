package com.nadim.bikepart.shop

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

internal class DriveTransportFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun forBackup(token: String, fullMetadataAccess: Boolean): GoogleDriveTransport =
        GoogleDriveTransport(context, token, fullMetadataAccess)

    fun forAutomaticBackup(token: String, beforeRequest: suspend () -> Unit): GoogleDriveTransport =
        GoogleDriveTransport(context, token, beforeRequest = beforeRequest)

    fun forProductPhotos(token: String, datasetId: String, ownerUid: String, accountEmail: String?, beforeRequest: () -> Unit): GoogleDriveTransport =
        GoogleDriveTransport.forProductPhotos(context, token, datasetId, ownerUid, accountEmail, beforeRequest)
}
