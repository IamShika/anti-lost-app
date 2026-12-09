package app.antilost

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

// Milestone 0: a plain screen that proves the build-and-install loop works.
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        setContentView(TextView(this).apply {
            text = "Anti-Lost is installed.\nVersion $version"
            textSize = 22f
            setPadding(48, 96, 48, 48)
        })
    }
}
