package app.seaofproblems

import android.app.Activity
import android.os.Bundle
import androidx.media3.ui.PlayerView

class PantallaTanda : Activity() {
    lateinit var visor: PlayerView
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        visor = PlayerView(this).apply {
            useController = false
            keepScreenOn = true
            setKeepContentOnPlayerReset(true)
        }
        setContentView(visor)
    }
}
