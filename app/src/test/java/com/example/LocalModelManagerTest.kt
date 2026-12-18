package com.example

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.ai.ModelCatalog
import com.example.system.LocalModelManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalModelManagerTest {

    @Test
    fun `rejects non-litertlm and executable file imports`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = LocalModelManager(app)

        val tempDex = File(app.cacheDir, "evil.dex").apply { writeText("dex") }
        val dexResult = manager.importLocalModelFile(Uri.fromFile(tempDex))
        assertTrue(dexResult.isFailure)

        val tempTxt = File(app.cacheDir, "notes.txt").apply { writeText("text") }
        val txtResult = manager.importLocalModelFile(Uri.fromFile(tempTxt))
        assertTrue(txtResult.isFailure)
    }

    @Test
    fun `formatSize and installed lookup behave cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = LocalModelManager(app)
        val first = ModelCatalog.specs.first()

        assertNull(manager.getInstalledModelFile(first))
        assertEquals("920 MB", ModelCatalog.formatSize(first.sizeBytes))
    }
}
