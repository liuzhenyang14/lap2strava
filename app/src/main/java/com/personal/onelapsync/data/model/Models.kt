package com.personal.onelapsync.data.model

data class OnelapActivity(
    val id: String,
    val title: String,
    val startTimeEpochSec: Long,
    val distanceMeters: Double,
    val durationSec: Long,
    val fileKey: String,
    val fileUrl: String,
    val avgSpeedKmh: Double = 0.0,
    val avgHeartBpm: Int = 0,
    val avgPowerW: Int = 0
)

data class StravaUploadResult(
    val uploadId: Long,
    val status: String,
    val activityId: Long?,
    val error: String?
)

data class StravaActivitySummary(
    val id: Long,
    val name: String,
    val startLocalEpochSec: Long,
    val distanceMeters: Double
)

data class AppSettings(
    val onelapAccount: String = "",
    val onelapPassword: String = "",
    val onelapApiKey: String = DEFAULT_ONELAP_API_KEY,
    val stravaClientId: String = "",
    val stravaClientSecret: String = "",
    val stravaAccessToken: String = "",
    val stravaRefreshToken: String = "",
    val stravaExpiresAt: Long = 0L,
    val autoSyncEnabled: Boolean = false
) {
    val isStravaAuthorized: Boolean
        get() = stravaRefreshToken.isNotBlank()

    companion object {
        const val DEFAULT_ONELAP_API_KEY = "fe9f8382418fcdeb136461cac6acae7b"
    }
}
