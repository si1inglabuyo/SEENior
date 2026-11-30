package com.pup.seenior.ui.routine

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pup.seenior.ui.theme.SeniorColors

/** "Why is night different?": the night block's working, same look as [SeniorAskSheet]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeniorNightSheet(n: SeniorAsk.NightWorking, fil: Boolean, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(SeniorAsk.nightSheetTitle(fil), color = SeniorColors.TextPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(SeniorAsk.nightSheetIntro(fil), color = SeniorColors.TextPrimary, fontSize = 16.sp, lineHeight = 22.sp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SeniorColors.GreenLightBg)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                val lines = SeniorAsk.nightSheetLines(n, fil)
                lines.forEachIndexed { i, (label, value) ->
                    val last = i == lines.lastIndex
                    if (last) HorizontalDivider(color = SeniorColors.GreenBorder)
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(
                            label, color = SeniorColors.TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f),
                            fontWeight = if (last) FontWeight.Bold else FontWeight.Normal
                        )
                        Text(
                            value, color = SeniorColors.TextPrimary, fontSize = 15.sp, textAlign = TextAlign.End, softWrap = false,
                            fontWeight = if (last) FontWeight.Bold else FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
            }
            Text(SeniorAsk.nightSheetNote(fil), color = SeniorColors.TextSecondary, fontSize = 15.sp, lineHeight = 21.sp)
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5FA25A), contentColor = Color.White)
            ) {
                Text(SeniorAsk.sheetButton(fil), fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * "Why 2 hr 19 min?": the working behind one part of the day's limit, as a bottom sheet. Shared by
 * the Home card and My routine so both always explain it the same way.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeniorAskSheet(block: String, w: SeniorAsk.Working, livesAlone: Boolean, fil: Boolean, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(SeniorAsk.sheetTitle(w, fil), color = SeniorColors.TextPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(SeniorAsk.sheetIntro(block, fil), color = SeniorColors.TextPrimary, fontSize = 16.sp, lineHeight = 22.sp)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SeniorColors.GreenLightBg)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                val lines = SeniorAsk.sheetLines(block, w, fil)
                lines.forEachIndexed { i, (label, value) ->
                    val last = i == lines.lastIndex
                    if (last) HorizontalDivider(color = SeniorColors.GreenBorder)
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(
                            label, color = SeniorColors.TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f),
                            fontWeight = if (last) FontWeight.Bold else FontWeight.Normal
                        )
                        Text(
                            value, color = SeniorColors.TextPrimary, fontSize = 15.sp, textAlign = TextAlign.End, softWrap = false,
                            fontWeight = if (last) FontWeight.Bold else FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
            }

            if (w.raised) Text(SeniorAsk.sheetRaisedNote(fil), color = SeniorColors.TextPrimary, fontSize = 15.sp, lineHeight = 21.sp)
            Text(SeniorAsk.sheetHowItAsks(livesAlone, fil), color = SeniorColors.TextPrimary, fontSize = 16.sp, lineHeight = 22.sp)
            Text(SeniorAsk.sheetPhoneNote(fil), color = SeniorColors.TextSecondary, fontSize = 15.sp, lineHeight = 21.sp)

            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5FA25A), contentColor = Color.White)
            ) {
                Text(SeniorAsk.sheetButton(fil), fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
