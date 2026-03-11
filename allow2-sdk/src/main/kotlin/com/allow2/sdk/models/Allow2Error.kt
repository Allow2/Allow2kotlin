package com.allow2.sdk.models

sealed class Allow2Error : Exception() {

    data class Unpaired(
        override val message: String = "Device credentials revoked"
    ) : Allow2Error()

    data class ApiError(
        val statusCode: Int,
        val errorCode: String? = null,
        override val message: String
    ) : Allow2Error()

    data class NetworkError(
        override val message: String,
        override val cause: Throwable? = null
    ) : Allow2Error()

    data class ParseError(
        override val message: String = "Unexpected response format",
        override val cause: Throwable? = null
    ) : Allow2Error()

    data class InvalidState(
        override val message: String
    ) : Allow2Error()

    data class PinError(
        val attemptsRemaining: Int,
        val lockedOutSeconds: Int = 0,
        override val message: String = "PIN verification failed"
    ) : Allow2Error()
}
