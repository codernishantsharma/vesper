package `in`.nishantapps.vesper.data.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Visible foreground verification with an explicit retry or dismiss action. */
@Composable
fun SessionChallengeLayer(modifier: Modifier = Modifier) {
    val stage by VesperSession.stage.collectAsState()
    val preview by VesperSession.preview.collectAsState()
    if (stage == VesperSession.Stage.Idle) return
    val verifying = stage == VesperSession.Stage.Running || stage == VesperSession.Stage.Interactive
    val failed = stage == VesperSession.Stage.Failed
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier.navigationBarsPadding().padding(horizontal=12.dp,vertical=8.dp).widthIn(max=380.dp).fillMaxWidth()
                .clip(RoundedCornerShape(16.dp)).background(Color(0xF51B1B1D)).animateContentSize().padding(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                if(stage == VesperSession.Stage.Exchanging) {
                    CircularProgressIndicator(Modifier.size(16.dp),color=Color.White,strokeWidth=2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    when {
                        failed -> "Session verification failed"
                        stage == VesperSession.Stage.Exchanging -> "Creating session…"
                        preview -> "Verification preview"
                        else -> "Quick check before playback"
                    },
                    modifier=Modifier.weight(1f),
                    style=MaterialTheme.typography.titleSmall,color=Color.White
                )
                TextButton(onClick={
                    if(failed) VesperSession.dismissFailure() else VesperSession.cancelChallenge()
                },contentPadding=PaddingValues(horizontal=8.dp,vertical=0.dp)) {
                    Text(if(failed) "Dismiss" else "Cancel",color=Color.White)
                }
            }
            if(verifying) {
                Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
                    if (preview) {
                        Row(Modifier.widthIn(max=300.dp).fillMaxWidth().height(65.dp)
                            .clip(RoundedCornerShape(4.dp)).background(Color(0xFFF4F4F4)).padding(horizontal=8.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Text("Local UI preview",Modifier.weight(1f),color=Color.Black)
                            TextButton(onClick={ VesperSession.completePreview() }) {
                                Text("Complete demo",color=Color(0xFF174EA6))
                            }
                        }
                    } else {
                        SessionChallengeHost(Modifier.widthIn(max=300.dp).fillMaxWidth().height(65.dp))
                    }
                }
                if(preview) Text("Demo only · no verification request or session",
                    style=MaterialTheme.typography.bodySmall,color=Color.White.copy(alpha=.72f))
            }
            if(failed) {
                Text("The verification page or session server did not complete. Retry or continue with regular playback.",
                    style=MaterialTheme.typography.bodySmall,color=Color.White)
                TextButton(onClick={ VesperSession.warm(force=true) }) { Text("Retry",color=Color.White) }
            }
        }
    }
}
