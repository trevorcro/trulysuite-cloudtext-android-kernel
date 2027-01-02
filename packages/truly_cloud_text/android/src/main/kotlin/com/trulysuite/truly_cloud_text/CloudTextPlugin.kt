package com.trulysuite.truly_cloud_text

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.unifiedhub.truly_telephony.SmsStore

/**
 * Cloud Text Messaging by Truly's phone side (2026-12-21): the texts your
 * other devices ask this phone to send or read (truly_cloud_text's
 * CloudText, a Find Your Device answerer). On the application context, so
 * it answers in a push's background isolate with the app closed.
 *
 * Not truly_telephony's SMS channel: that one needs an activity and, by
 * Google Play's policy for a default SMS handler, answers only while its
 * app is the default SMS app. This app never is: it holds READ_SMS and
 * SEND_SMS under Play's cross-device exception. The reading itself is
 * truly_telephony's (SmsStore.recent), and so is each SIM's SmsManager
 * (SmsStore.smsManager): one copy of each.
 *
 * Channel trulysuite/cloud_text:
 *   permissions -> {read, send, contacts}: READ_SMS, SEND_SMS, READ_CONTACTS
 *   recent {before, beforeId, threadId, limit} -> [text, ...] newest first,
 *     as SmsStore.recent gives them; null when READ_SMS is not allowed
 *   send {to: [number], body} -> {sent: [number], failed: {number: why}};
 *     "denied" when SEND_SMS is not allowed. Handed to the radio, as All In
 *     One's Command Center did: Android files a text sent by an app that is
 *     not the default SMS app in the phone's Sent box itself.
 */
class CloudTextPlugin : FlutterPlugin {
    private var channel: MethodChannel? = null
    private lateinit var context: Context
    private val main = Handler(Looper.getMainLooper())

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, CHANNEL).apply {
            setMethodCallHandler(::handle)
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "permissions" -> result.success(
                mapOf(
                    "read" to granted(Manifest.permission.READ_SMS),
                    "send" to granted(Manifest.permission.SEND_SMS),
                    "contacts" to granted(Manifest.permission.READ_CONTACTS),
                ),
            )
            "recent" -> {
                if (!granted(Manifest.permission.READ_SMS)) {
                    result.success(null)
                    return
                }
                val before = call.argument<Number>("before")?.toLong()
                val beforeId = call.argument<Number>("beforeId")?.toLong()
                val threadId = call.argument<Number>("threadId")?.toLong()
                val limit = call.argument<Number>("limit")?.toInt() ?: 100
                // Off the main thread: a query of the whole SMS store.
                Thread {
                    try {
                        val texts = SmsStore.recent(context, before, beforeId, threadId, limit)
                        main.post { result.success(texts) }
                    } catch (e: Exception) {
                        main.post { result.error("recent", e.message, null) }
                    }
                }.start()
            }
            "send" -> {
                if (!granted(Manifest.permission.SEND_SMS)) {
                    result.success("denied")
                    return
                }
                val to = call.argument<List<String>>("to").orEmpty()
                    .map { it.trim() }.filter { it.isNotEmpty() }
                val body = call.argument<String>("body") ?: ""
                val sent = mutableListOf<String>()
                val failed = mutableMapOf<String, String>()
                for (number in to) {
                    try {
                        val manager = SmsStore.smsManager(context, null)
                        val parts = manager.divideMessage(body)
                        if (parts.size > 1) {
                            manager.sendMultipartTextMessage(number, null, parts, null, null)
                        } else {
                            manager.sendTextMessage(number, null, body, null, null)
                        }
                        sent.add(number)
                    } catch (e: Exception) {
                        failed[number] = e.message ?: e.javaClass.simpleName
                    }
                }
                result.success(mapOf("sent" to sent, "failed" to failed))
            }
            else -> result.notImplemented()
        }
    }

    companion object {
        const val CHANNEL = "trulysuite/cloud_text"
    }
}
