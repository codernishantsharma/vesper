package `in`.nishantapps.vesper.ui.components

import `in`.nishantapps.vesper.data.lossless.LosslessTag
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Marks a probable metadata match in Monochrome, not verified FLAC. Purely
 * additive: the row is still the YouTube Music result, and nothing from our
 * catalog is listed.
 */
@Composable
internal fun LosslessBadge(tag: LosslessTag, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(4.dp))
            .background(Accent.copy(alpha = .20f))
            .semantics { contentDescription = tag.detail }
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Text(tag.label, color = Accent, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
