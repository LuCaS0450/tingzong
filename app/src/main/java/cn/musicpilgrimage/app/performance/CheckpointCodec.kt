package cn.musicpilgrimage.app.performance

import org.json.JSONArray
import org.json.JSONObject

internal object CheckpointCodec {
    fun encode(judge: RhythmJudge, musicUs: Long) = capture(judge, musicUs).invoke()

    // Freeze the music-time state on the input thread. JSON construction belongs
    // to the ordered database writer and must never inspect the live judge there.
    fun capture(judge: RhythmJudge, musicUs: Long): () -> String {
        val combo = judge.combo
        val best = judge.bestCombo
        val wrong = judge.wrongInputs
        val rows = judge.progress.mapIndexed { i, row ->
            val active = row.holdingFromUs?.let { (minOf(musicUs, judge.targets[i].endUs) - it).coerceAtLeast(0) } ?: 0L
            row.copy(heldUs = row.heldUs + active, holdingFromUs = null)
        }
        return {
            val progress = JSONArray()
            for (row in rows) {
                progress.put(JSONObject().put("state",row.judgment.name).put("startedUs",row.startedUs)
                    .put("heldUs",row.heldUs).put("attack",row.attack.name))
            }
            JSONObject().put("combo",combo).put("bestCombo",best).put("wrongInputs",wrong)
                .put("progress",progress).toString()
        }
    }
    fun decode(targets:List<Target>,value:String,speed:Double=1.0):RhythmJudge {
        val json=JSONObject(value);val array=json.getJSONArray("progress");require(array.length()==targets.size)
        val rows=List(array.length()){i->array.getJSONObject(i).let{r->
            TargetProgress(Judgment.valueOf(r.getString("state")),r.getLong("startedUs"),r.getLong("heldUs"),null,Judgment.valueOf(r.getString("attack")))
        }}
        require(rows.all{it.startedUs>=0 && it.heldUs>=0})
        return RhythmJudge(targets,rows,speed).apply {
            combo=json.getInt("combo");bestCombo=json.getInt("bestCombo");wrongInputs=json.getInt("wrongInputs")
            require(combo>=0 && bestCombo>=combo && wrongInputs>=0)
        }
    }
}
