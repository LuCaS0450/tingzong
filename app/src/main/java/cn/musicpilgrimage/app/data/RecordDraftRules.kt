package cn.musicpilgrimage.app.data

import org.json.JSONObject

internal const val RECORD_BODY_LIMIT = 1000

/** Only editable content participates in dirty checking. Certification dates are never edited. */
internal object RecordDraftRules {
    fun requiresLocation(kind:String,editing:Boolean,localPhoto:Boolean)=
        (!editing&&kind in listOf("visit","recreation"))||(editing&&kind=="recreation"&&localPhoto)
    fun publiclyVisible(item:ContentItem)=item.visibility=="public"&&!item.hidden&&
        (item.kind!="visit"||(item.raw.stringOrNull("verified_at")!=null&&(item.body.isNotBlank()||item.mediaId!=null)))
    fun hasPhoto(fields:JSONObject,existingMedia:String?) = fields.stringOrNull("local_photo")!=null ||
        (existingMedia!=null&&!fields.optBoolean("clear_media"))
    fun normalize(kind:String,fields:JSONObject,existingMedia:String?):JSONObject = JSONObject(fields.toString()).apply {
        if(kind=="visit"&&optString("body").isBlank()&&!hasPhoto(this,existingMedia))put("visibility","private")
    }
    fun signature(kind:String,fields:JSONObject,existingMedia:String?):String {
        val normalized=normalize(kind,fields,existingMedia)
        val isSubmission=kind in listOf("new_location","correction")
        return JSONObject().put("body",normalized.optString("body"))
            .put("song",if(kind=="message")normalized.optString("song")else "")
            .put("artist",if(kind=="message"||isSubmission)normalized.optString("artist")else "")
            .put("place_name",if(isSubmission)normalized.optString("place_name")else "")
            .put("title",if(isSubmission)normalized.optString("title")else "")
            .put("association_type",if(isSubmission)normalized.optString("association_type")else "")
            .put("source_url",if(isSubmission)normalized.optString("source_url")else "")
            .put("association_excerpt",if(isSubmission)normalized.optString("association_excerpt")else "")
            .put("canonical_work_url",if(isSubmission)normalized.optString("canonical_work_url")else "")
            .put("visibility",if(kind in listOf("visit","recreation"))normalized.optString("visibility","private")else "public")
            .put("photo",normalized.stringOrNull("local_photo") ?: if(hasPhoto(normalized,existingMedia))existingMedia else "")
            .toString()
    }
    fun importedPhoto(fields:JSONObject,path:String,thumbnail:String):JSONObject = JSONObject(fields.toString()).apply {
        put("local_photo",path);put("thumbnail",thumbnail);remove("clear_media")
    }
}
