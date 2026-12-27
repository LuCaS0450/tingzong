package cn.musicpilgrimage.app.performance

import org.json.JSONObject

internal data class Target(val id:Int,val lane:Int,val onsetUs:Long,val durationUs:Long,val hold:Boolean,val flick:Boolean=false) {
    val endUs get()=onsetUs+durationUs
}
internal data class SongSection(val name:String,val startUs:Long,val endUs:Long,val scene:String,val bpm:Double)
internal data class SongPackage(val id:String,val version:Int,val title:String,val artist:String,val referenceEdition:String,
    val durationUs:Long,val easy:List<Target>,val standard:List<Target>,
    val sections:List<SongSection>,val placeIds:List<String>,val sources:JSONObject,val recording:RecordedMusic?=null,
    val background:String="background.webp") {
    fun targets(difficulty:Int)=if(difficulty==1)easy else standard
    companion object {
        fun from(json:JSONObject):SongPackage {
            require(json.getBoolean("releaseRhythmVerified")){"曲目仍在校对中"}
            val recording=RecordedMusic.from(requireNotNull(json.optJSONObject("recording")){"曲目缺少伴奏音频配置"})
            fun chart(name:String):List<Target> {
                val a=json.getJSONObject("charts").getJSONArray(name)
                val result=List(a.length()){i->a.getJSONObject(i).let {n->
                    require(!n.has("eventIds")){"录音互动谱不分配音符所有权"}
                    val isHold=n.getBoolean("hold")
                    val isFlick=n.optBoolean("flick",false)
                    require(!(isHold && isFlick)){"长按与轻滑不能同时启用"}
                    Target(i,n.getInt("lane"),n.getLong("onsetUs"),n.getLong("durationUs"),isHold,isFlick)
                }}
                require(result.isNotEmpty() && result.all{it.lane in 0..3 && it.onsetUs>=0 && it.durationUs>0 && it.endUs<=json.getLong("durationUs") && !(it.hold && it.flick)})
                require(result.zipWithNext().all{(a,b)->a.onsetUs<=b.onsetUs})
                // Allow simultaneous chords across distinct lanes; enforce strict non-overlap within each lane.
                require(result.groupBy{it.lane}.values.all{laneNotes->
                    laneNotes.zipWithNext().all{(a,b)->a.onsetUs<b.onsetUs && (!a.hold || a.endUs<=b.onsetUs)}
                })
                return result
            }
            val sections=json.getJSONArray("sections").let{a->List(a.length()){i->a.getJSONObject(i).let{SongSection(it.getString("name"),it.getLong("startUs"),it.getLong("endUs"),it.getString("scene"),it.getDouble("bpm"))}}}
            val duration=json.getLong("durationUs")
            require(duration>0 && sections.isNotEmpty() && sections.first().startUs==0L)
            require(sections.all{it.startUs>=0 && it.endUs>it.startUs && it.endUs<=duration && it.bpm>0})
            require(sections.zipWithNext().all{(a,b)->a.endUs==b.startUs} && sections.last().endUs==duration)
            val places=json.getJSONArray("placeIds").let{a->List(a.length()){a.getString(it)}}
            require(Regex("[a-z0-9-]+").matches(json.getString("id")) && json.getInt("version")>0)
            require(sections.all{Regex("[a-z0-9-]+").matches(it.scene)})
            val background=json.optString("background","background.webp")
            require(Regex("[a-z0-9-]+\\.webp").matches(background))
            val standard=chart("standard")
            // Old packages retain their historical chart for decoding saved checkpoints;
            // new releases contain only standard, which is the sole app entry option.
            val legacyEasy=if(json.getJSONObject("charts").has("easy"))chart("easy")else standard
            return SongPackage(json.getString("id"),json.getInt("version"),json.getString("title"),json.getString("artist"),
                json.getString("referenceEdition"),duration,legacyEasy,standard,sections,places,json.getJSONObject("sources"),recording,background)
        }
    }
}
