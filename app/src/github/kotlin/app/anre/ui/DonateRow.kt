package app.anre.ui

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import app.anre.R

private const val DONATE_URL = "https://boosty.to/pilangard/donate"

/** Строка «Поблагодарить автора» в самом низу «Опций». */
@Composable
fun DonateRow() {
    val context = LocalContext.current
    ActionRow(stringResource(R.string.donate), stringResource(R.string.donate_hint)) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, DONATE_URL.toUri())) }
    }
}
