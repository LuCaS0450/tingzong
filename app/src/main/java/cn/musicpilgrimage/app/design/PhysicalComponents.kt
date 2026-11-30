package cn.musicpilgrimage.app.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal val BauhausMediaInsetShape=RoundedCornerShape(0.dp)

/** Compatibility surfaces follow the same quiet room controls as the native pages. */
@Composable internal fun BauhausPanel(modifier:Modifier=Modifier,material:String="paper",face:Color=AppArt.Paper,
    pressed:Boolean=false,selected:Boolean=false,content:@Composable BoxScope.()->Unit) {
    val shape=RoundedCornerShape(0.dp)
    Surface(modifier,
        shape=shape,color=if(selected)AppArt.PaleBlue else face,
        border=BorderStroke(.5.dp,if(selected)AppArt.Blue else AppArt.Ink.copy(alpha=.12f)),shadowElevation=0.dp) {
        Box(Modifier.fillMaxWidth(),content=content)
    }
}

@Composable internal fun BauhausButton(label:String,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,primary:Boolean=false) {
    if(primary)Button(onClick,modifier,enabled=enabled,shape=RoundedCornerShape(0.dp)){Text(label)}
    else OutlinedButton(onClick,modifier,enabled=enabled,shape=RoundedCornerShape(0.dp)){Text(label)}
}
