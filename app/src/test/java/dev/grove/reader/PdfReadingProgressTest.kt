package dev.grove.reader

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.grove.reader.ui.PdfPreview
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.nio.file.Files

// Robolectric 4.14 does not implement Android 35's native PDF file-descriptor API.
// Keep this test focused on restoring and reporting real Compose page navigation.
@Implements(PdfRenderer::class)
class ProgressPdfRendererShadow {
    @Implementation fun __constructor__(descriptor:ParcelFileDescriptor) = Unit
    @Implementation fun getPageCount()=3
    @Implementation fun openPage(index:Int):PdfRenderer.Page=Shadow.newInstanceOf(PdfRenderer.Page::class.java)
    @Implementation fun close()=Unit
}
@Implements(PdfRenderer.Page::class)
class ProgressPdfPageShadow {
    @Implementation fun getWidth()=600
    @Implementation fun getHeight()=800
    @Implementation fun render(bitmap:Bitmap,clip:Rect?,transform:Matrix?,mode:Int)=Unit
    @Implementation fun close()=Unit
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w393dp-h851dp-mdpi",shadows=[ProgressPdfRendererShadow::class,ProgressPdfPageShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfReadingProgressTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    @Test fun restoresTheSavedPageAndReportsPageChanges() {
        val file=Files.createTempFile("grove-pdf-progress",".pdf").toFile()
        try {
            PdfFixture.write(file)
            var progress=-1f
            compose.setContent{PdfPreview(file,Modifier.fillMaxSize(),initialProgress=.5f,onProgress={progress=it})}
            compose.waitUntil(10_000){compose.onAllNodesWithText("2 / 3").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithContentDescription("下一页").performClick()
            compose.onNodeWithText("3 / 3").assertIsDisplayed()
            compose.runOnIdle{assertEquals(1f,progress,.001f)}
            compose.onNodeWithContentDescription("上一页").performClick()
            compose.runOnIdle{assertEquals(.5f,progress,.001f)}
        }finally{file.delete()}
    }
}
