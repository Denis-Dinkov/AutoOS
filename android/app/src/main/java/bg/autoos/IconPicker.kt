package bg.autoos

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** The box has no file picker, so DiPlay's "Car button in CarPlay → Choose image" asks us; we hand it the Audi icon. */
class IconPicker : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        setResult(RESULT_OK, Intent().setData(Uri.parse("android.resource://$packageName/${R.drawable.audi}")))
        finish()
    }
}
