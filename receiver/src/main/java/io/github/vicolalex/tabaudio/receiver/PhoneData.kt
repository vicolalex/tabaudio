package io.github.vicolalex.tabaudio.receiver

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone as P
import android.telecom.TelecomManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Istoricul apelurilor și agenda telefonului, trimise tabletei la cerere,
 * plus apelarea unui număr ales pe tabletă (prin aplicația Telefon a telefonului).
 */
object PhoneData {

    private fun has(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** {"t":"calllog","ok":bool,"items":[{name,number,type,date,dur}]} – ultimele 150 de apeluri */
    fun callLog(c: Context): String {
        val out = JSONObject().put("t", "calllog")
        if (!has(c, Manifest.permission.READ_CALL_LOG)) return out.put("ok", false).put("err", "no call log permission on the phone").toString()
        val items = JSONArray()
        try {
            c.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                null, null, "${CallLog.Calls.DATE} DESC"
            )?.use { cur ->
                while (cur.moveToNext() && items.length() < 150) {
                    items.put(JSONObject()
                        .put("name", cur.getString(0) ?: "")
                        .put("number", cur.getString(1) ?: "")
                        .put("type", cur.getInt(2))
                        .put("date", cur.getLong(3))
                        .put("dur", cur.getLong(4)))
                }
            }
        } catch (e: Exception) { Log.w(ReceiverService.TAG, "calllog", e) }
        return out.put("ok", true).put("items", items).toString()
    }

    /** {"t":"contacts","ok":bool,"items":[{name,starred,numbers:[{n,l}]}]} */
    fun contacts(c: Context): String {
        val out = JSONObject().put("t", "contacts")
        if (!has(c, Manifest.permission.READ_CONTACTS)) return out.put("ok", false).put("err", "no contacts permission on the phone").toString()
        val byId = LinkedHashMap<Long, JSONObject>()
        try {
            c.contentResolver.query(
                P.CONTENT_URI,
                arrayOf(P.CONTACT_ID, P.DISPLAY_NAME_PRIMARY, P.NUMBER, P.TYPE, P.LABEL, P.STARRED),
                null, null, "${P.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC"
            )?.use { cur ->
                while (cur.moveToNext() && byId.size < 5000) {
                    val id = cur.getLong(0)
                    val num = cur.getString(2) ?: continue
                    val label = P.getTypeLabel(c.resources, cur.getInt(3), cur.getString(4)).toString()
                    val o = byId.getOrPut(id) {
                        JSONObject().put("name", cur.getString(1) ?: num).put("starred", cur.getInt(5) == 1).put("numbers", JSONArray())
                    }
                    val nums = o.getJSONArray("numbers")
                    val norm = num.filter { it.isDigit() || it == '+' }
                    // același număr scris diferit apare o singură dată
                    val dup = (0 until nums.length()).any { nums.getJSONObject(it).getString("n").filter { ch -> ch.isDigit() || ch == '+' } == norm }
                    if (!dup) nums.put(JSONObject().put("n", num).put("l", label))
                }
            }
        } catch (e: Exception) { Log.w(ReceiverService.TAG, "contacts", e) }
        return out.put("ok", true).put("items", JSONArray(byId.values)).toString()
    }

    /** Sună numărul prin aplicația Telefon (merge și din fundal, cu permisiunea CALL_PHONE). */
    fun dial(c: Context, number: String): Boolean {
        if (number.isBlank() || !has(c, Manifest.permission.CALL_PHONE)) return false
        return try {
            c.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), null)
            true
        } catch (e: Exception) { Log.w(ReceiverService.TAG, "dial", e); false }
    }
}
