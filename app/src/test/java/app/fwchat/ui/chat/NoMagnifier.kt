package app.fwchat.ui.chat

import android.widget.Magnifier
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** Robolectric n'a pas de surface pour la vraie loupe: sans ceci, tout appui long sur du texte plante le test. */
@Implements(Magnifier::class)
class NoMagnifier {
    @Implementation fun show(x: Float, y: Float) = Unit
    @Implementation fun show(x: Float, y: Float, magnifierX: Float, magnifierY: Float) = Unit
    @Implementation fun dismiss() = Unit
    @Implementation fun update() = Unit
}
