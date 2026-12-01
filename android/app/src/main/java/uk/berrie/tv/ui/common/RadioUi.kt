package uk.berrie.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import uk.berrie.tv.data.Radio
import uk.berrie.tv.data.RadioStation

/**
 * A station's logo on a light tile (most logos are made for a white page), or its initials on
 * the red-to-blue gradient when it has no logo or the logo does not load.
 */
@Composable
fun StationLogo(st: RadioStation, size: Dp, modifier: Modifier = Modifier, corner: Dp = size / 6) {
    var failed by remember(st.logo) { mutableStateOf(false) }
    val shape = RoundedCornerShape(corner)
    if (st.logo.isNotBlank() && !failed) {
        Box(modifier.size(size).clip(shape).background(Color.White.copy(alpha = .92f)), contentAlignment = Alignment.Center) {
            AsyncImage(st.logo, st.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(size / 10),
                onState = { if (it is AsyncImagePainter.State.Error) failed = true })
        }
    } else {
        Box(modifier.size(size).clip(shape).background(Brush.linearGradient(listOf(Brand.red, Brand.blue))), contentAlignment = Alignment.Center) {
            Text(Radio.initials(st.name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.34f).sp)
        }
    }
}
