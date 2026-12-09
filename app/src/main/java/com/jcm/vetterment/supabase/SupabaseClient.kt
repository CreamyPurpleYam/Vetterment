package com.jcm.vetterment.supabase

import android.app.Application
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.functions.Functions

object SupabaseClient {
    @Volatile
    private var _client: io.github.jan.supabase.SupabaseClient? = null

    val client: io.github.jan.supabase.SupabaseClient
        get() {
            if (_client == null) {
                throw IllegalStateException("SupabaseClient not initialized. Call initialize(Application) first.")
            }
            return _client!!
        }

    private lateinit var application: Application

    suspend fun signOut() {
        try {
            client.auth.signOut()
        } finally {
            withContext(NonCancellable) {
                ModelFileCache.clear(application.cacheDir)
                // Medicine reminders belong to the signed-out owner.
                com.jcm.vetterment.reminders.PrescriptionReminders.clearAll(application)
                com.jcm.vetterment.reminders.AppointmentReminders.clearAll(application)
            }
        }
    }

    fun initialize(application: Application) {
        if (_client == null) {
            synchronized(this) {
                if (_client == null) {
                    this.application = application
                    _client = createSupabaseClient(
                        supabaseUrl = "https://igbecdbdlkkhldwwbcvs.supabase.co",
                        supabaseKey = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImlnYmVjZGJkbGtraGxkd3diY3ZzIiwicm9sZSI6ImFub24iLCJpYXQiOjE3ODAyMTIyNzYsImV4cCI6MjA5NTc4ODI3Nn0.mX-ihNnibaYTlnCy1DEUfBpVF0YFdRHS9yIvDjtYVEw"
                    ) {
                        install(Auth)
                        install(Postgrest)
                        install(Functions)
                    }
                }
            }
        }
    }
}