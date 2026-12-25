package com.example.firebase

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import org.json.JSONObject

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write")
}

fun handleFirestoreError(
    error: Throwable,
    operationType: OperationType,
    path: String?
) {
    val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull()
    val payload = runCatching {
        JSONObject().apply {
            put("error", error.message ?: error::class.java.simpleName)
            put("operationType", operationType.value)
            put("path", path ?: "")
            put("authInfo", JSONObject().apply {
                put("userId", currentUser?.uid ?: "")
                put("email", currentUser?.email ?: "")
                put("isAuthenticated", currentUser != null)
            })
        }.toString()
    }.getOrDefault("{\"error\":\"${error.message}\",\"operationType\":\"${operationType.value}\",\"path\":\"$path\"}")

    Log.e("FirestoreError", payload, error)
}
