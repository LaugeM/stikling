package app.stikling.receiving

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import app.stikling.MainActivity

/**
 * Takes a tapped link and hands it to the app that is already open, so the page it leads to can ask about unsaved
 * changes first. The flags are those a notification and a share use. A launch mode on MainActivity would instead
 * close a sign-in or the camera when the person comes back through the app's icon.
 */
class ReceiveActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.dataString?.let {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_LINK, it.take(512)),
            )
        }
        finish()
    }

    companion object {
        /** Set on the intent that opens the app on a received link, also one that can't be read. */
        const val EXTRA_LINK = "app.stikling.RECEIVED_LINK"
    }
}
