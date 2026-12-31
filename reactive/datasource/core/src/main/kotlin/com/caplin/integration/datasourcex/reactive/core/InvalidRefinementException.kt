package com.caplin.integration.datasourcex.reactive.core

internal class InvalidRefinementException(cause: IllegalArgumentException) :
    RuntimeException(cause.message, cause)
