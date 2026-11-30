package cn.musicpilgrimage.app.design

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor

/** Neutral light surfaces shared by the music travel interface. */
internal object AppArt {
    val Red=Color(0xFFBD382B)
    val RedInk=Color(0xFF77352F)
    val Yellow=Color(0xFFDEE5ED)
    val Ink=Color(0xFF242B27)
    val Blue=Ink
    val Muted=Color(0xFF686E67)
    val WallMuted=Color(0xFF5C625C)
    val Base=Color(0xFFF5F4EF)
    val Paper=Color(0xFFFCFBF8)
    val Subtle=Color(0xFFEFECE5)
    val Line=Color(0xFFD8D6CE)
    val Edge=Color(0xFF9DABAB)
    val Green=Color(0xFF286257)
    val Sand=Color(0xFFE9E9DF)
    val PaleBlue=Color(0xFFE4E6DB)
}

/** Legacy callers retain semantic surface names; no photographic texture is loaded. */
@Composable internal fun materialBrush(name:String):Brush=SolidColor(when(name) {
    "walnut"->AppArt.Sand
    "aluminum"->AppArt.PaleBlue
    "rubber"->AppArt.Ink
    else->AppArt.Paper
})
