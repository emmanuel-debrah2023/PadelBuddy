package com.emmanueldebrah.padelbuddy.sync

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest

/** Pass the project URL and publishable key only. Never ship a secret or service-role key. */
fun createPadelSupabaseClient(url: String, publishableKey: String): SupabaseClient =
    createSupabaseClient(supabaseUrl = url, supabaseKey = publishableKey) {
        install(Auth)
        install(Postgrest)
    }
